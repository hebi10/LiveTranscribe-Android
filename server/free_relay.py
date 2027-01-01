"""Single-process caption and comic relay, with optional server-side metering."""
import asyncio
from base64 import b64decode, b64encode
from collections import deque
from contextlib import suppress
from hashlib import sha256
import logging
import os
import re
import secrets
from time import monotonic

import aiohttp
from aiohttp import web

from comic_protocol import ComicPage, comic_details
from time_backend import wallet_from_environment
from time_wallet import LEASE_MS, WalletError
from free_protocol import (
    AudioInput, Capture, PCM_RATE, RelayError, UUID4, configuration, installation_id,
    parse, provider_event, ticket_details,
)

ACCOUNT = "/v1/account/"
TICKET = "/v1/free/ticket"
STREAM = "/v1/free/stream"
COMIC = "/v1/free/comic"
TICKET_TTL = 30
REPLAY_SECONDS = 150
REQUESTS_PER_MINUTE = 60
ACCOUNT_REQUESTS_PER_MINUTE = 1200
RENEW_SECONDS = 4
FIRST_CAPTION_SECONDS = 12
FINAL_CAPTION_GRACE = 2
MAX_STREAM_SECONDS = 32 * 60  # The Android client normally renews after 30 minutes.
MAX_BODY = 1024
MAX_COMIC_BODY = 8 * 1024
MAX_COMIC_RESPONSE = 64 * 1024
COMIC_TIMEOUT = 12
MAX_STREAMS = 32
IDLE_SECONDS = 30
UPSTREAM = {
    "transcribe": "wss://api.openai.com/v1/realtime?intent=transcription",
    "translate": "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate",
}


def error(code):
    return {"type": "error", "error": {"code": "relay_" + code}}


def reply(status, code):
    return web.json_response(error(code), status=status, headers={"Cache-Control": "no-store"})


def limit(name, default):
    value = os.getenv(name, str(default))
    # Invalid or zero settings disable that route instead of allowing unlimited usage.
    return int(value) if re.fullmatch(r"[0-9]{1,8}", value) else 0


class DailyQuota:
    """One process-wide rolling limit. Store only counts, never installation IDs."""

    def __init__(self, maximum):
        self.maximum = maximum
        self.used = 0
        self.minutes = deque()

    def available(self):
        now = int(monotonic() // 60)
        # Keep a partial minute until its last possible request is 24 hours old.
        while self.minutes and self.minutes[0][0] < now - 24 * 60:
            self.used -= self.minutes.popleft()[1]
        return self.used < self.maximum

    def take(self):
        # No await between the check and the charge, even with concurrent streams.
        if not self.available():
            return False
        now = int(monotonic() // 60)
        if not self.minutes or self.minutes[-1][0] != now:
            self.minutes.append([now, 0])
        self.minutes[-1][1] += 1
        self.used += 1
        return True


def single(request, name):
    values = request.headers.getall(name, [])
    return values[0] if len(values) == 1 else ""


def bearer(request):
    auth = re.fullmatch(r"Bearer ([!-~]{1,16384})", single(request, "Authorization"))
    if not auth:
        raise WalletError(401)
    return auth[1]


async def wallet_call(operation, *args, **kwargs):
    # The Google SDKs are synchronous. Keep blocking calls off both relay pumps.
    try:
        return await asyncio.to_thread(operation, *args, **kwargs)
    except WalletError:
        raise
    except Exception:
        raise WalletError(503) from None


@web.middleware
async def handle_wallet_errors(request, handler):
    try:
        return await handler(request)
    except WalletError as exc:
        if exc.code == "audio_wait":
            result = reply(429, "quota")
            result.headers["X-Relay-Recovery"] = "audio_wait"
            result.headers["Retry-After"] = str(exc.retry_after)
            return result
        if exc.code == "image_limit":
            result = reply(429, "quota")
            result.headers["X-Relay-Recovery"] = "image_limit"
            return result
        return reply(exc.status, exc.code)


def operator_key():
    key = os.getenv("OPENAI_API_KEY", "")
    return key if re.fullmatch(r"[!-~]{1,512}", key) else None


async def read_event(socket, malformed):
    message = await socket.receive()
    if message.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSING, aiohttp.WSMsgType.CLOSED):
        raise RelayError("connection")
    if message.type == aiohttp.WSMsgType.ERROR and isinstance(
        message.data, (aiohttp.ClientConnectionError, OSError)
    ):
        raise RelayError("connection")
    if message.type != aiohttp.WSMsgType.TEXT:
        raise RelayError(malformed)
    try:
        return parse(message.data)
    except (ValueError, RecursionError):
        raise RelayError(malformed) from None


async def send(socket, data):
    async with asyncio.timeout(5):
        await socket.send_json(data)


class AudioMeter:
    """One short, exclusive reservation per connection, settled in PCM bytes."""

    def __init__(self, wallet, account):
        self.wallet = wallet
        self.owner = account
        self.identifier = secrets.token_hex(16)
        self.lock = asyncio.Lock()
        self.seq = self.pending = self.reserved = 0
        self.deadline = 0
        self.confirmed = False
        self.first_timeout = None

    async def start(self):
        self.deadline = monotonic() + LEASE_MS / 1000
        self.reserved = await wallet_call(self.wallet.audio_start, self.owner, self.identifier)

    async def settle(self, *, end=False):
        if not self.reserved:
            return
        deadline = monotonic() + LEASE_MS / 1000
        available = await wallet_call(self.wallet.audio_settle, self.owner, self.identifier,
                                      self.seq + 1, self.pending if self.confirmed else 0, end=end,
                                      unanswered=end and not self.confirmed and self.pending >= 2 * PCM_RATE)
        self.deadline = deadline
        self.seq += 1
        if self.confirmed or end:
            self.pending = 0
        self.reserved = available
        if not end and (not available or self.pending > available):
            raise RelayError("quota")

    def limit_wait(self, event_type):
        # The first non-silent frame starts one deadline. A lease renewal must
        # neither extend it nor grant another window of provisional audio.
        timer = self.first_timeout
        if timer is None or timer.expired():
            return
        now = asyncio.get_running_loop().time()
        if timer.when() is None:
            timer.reschedule(now + FIRST_CAPTION_SECONDS)
        # Transcription answers only after Android commits its turn (up to 5s).
        # A short balance may run out before that control frame. Translation
        # streams results without a commit. Both keep the original hard stop.
        if self.pending == self.reserved and event_type in (
            "session.input_audio_buffer.append", "input_audio_buffer.commit"
        ):
            timer.reschedule(min(timer.when(), now + FINAL_CAPTION_GRACE))

    async def deliver_first(self, client, event):
        async with self.lock:
            await send(client, event)
            timer = self.first_timeout
            if not self.pending or (timer is not None and timer.expired()):
                return
            if timer is not None:
                timer.reschedule(None)
            self.confirmed = True
            await self.settle()

    async def renew(self):
        # Do not let quiet periods lose the last successfully delivered frame.
        while True:
            await asyncio.sleep(RENEW_SECONDS)
            async with self.lock:
                await self.settle()

    async def upload(self, provider, frame):
        # AudioInput already validated base64, size and rate. Ignore control
        # events and exact silence without changing the provider's timing.
        audio = b64decode(frame["audio"]) if "audio" in frame else b""
        async with self.lock:
            remaining = self.deadline - monotonic()
            if remaining <= 0 or not self.reserved:
                raise RelayError("server")
            if audio and self.pending == self.reserved:
                # Only final controls (commit/close) can still pass.
                return
            async with asyncio.timeout(remaining):
                if not audio.strip(b"\x00"):
                    await send(provider, frame)
                    if not self.confirmed and self.pending and frame["type"] == "input_audio_buffer.commit":
                        self.limit_wait(frame["type"])
                    return
                available = self.reserved - self.pending
                if len(audio) > available:
                    audio = audio[:available]
                    frame = {**frame, "audio": b64encode(audio).decode("ascii")}
                await send(provider, frame)
            self.pending += len(audio)
            if not self.confirmed:
                self.limit_wait(frame["type"])
            elif self.pending >= min(self.reserved, PCM_RATE * 5):
                await self.settle()


async def pump(client, provider, capture, audio_quota, meter=None):
    audio = AudioInput(capture.task)
    ready = False

    async def upload():
        reserved = PCM_RATE  # First second reserved before connecting to the provider.
        while True:
            async with asyncio.timeout(IDLE_SECONDS):
                event = await read_event(client, "config")
            if not ready:
                raise RelayError("config")
            frame = audio.accept(event)
            while audio.total_bytes > reserved:
                if not audio_quota.take():
                    raise RelayError("quota")
                reserved += PCM_RATE
            if meter:
                await meter.upload(provider, frame)
            else:
                await send(provider, frame)

    async def download():
        nonlocal ready
        async with asyncio.timeout(8) as startup:
            while True:
                event = provider_event(capture.task, await read_event(provider, "upstream"))
                if event is None:
                    continue
                if event["type"] == "session.updated":
                    if ready:
                        continue
                    ready = True
                    startup.reschedule(None)
                if not ready:
                    raise RelayError("upstream")
                if meter and not meter.confirmed and (event.get("delta") or event.get("transcript") or "").strip():
                    await meter.deliver_first(client, event)
                else:
                    await send(client, event)
                if event["type"] == "session.closed":
                    return

    await run_together(upload(), download())


async def run_together(*coroutines):
    """A disconnect, cancellation or expired reservation stops the whole session."""
    tasks = [asyncio.create_task(operation) for operation in coroutines]
    try:
        done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for task in done:
            task.result()
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)


async def deny_redirect(*_):
    raise RelayError("upstream")


async def bridge(client, capture, key, audio_quota, meter=None):
    # Only server-built settings and fixed destinations may use the operator's key.
    headers = {"Authorization": "Bearer " + key, "OpenAI-Safety-Identifier": capture.safety_id}
    trace = aiohttp.TraceConfig()
    trace.on_request_redirect.append(deny_redirect)
    async with aiohttp.ClientSession(
        timeout=aiohttp.ClientTimeout(total=8, connect=5), trust_env=False,
        trace_configs=[trace], cookie_jar=aiohttp.DummyCookieJar(),
    ) as http:
        async with http.ws_connect(
            UPSTREAM[capture.task], headers=headers, max_msg_size=128 * 1024, heartbeat=20,
            timeout=aiohttp.ClientWSTimeout(ws_close=1), compress=0,
        ) as provider:
            await send(provider, configuration(capture, upstream=True))
            async with asyncio.timeout(MAX_STREAM_SECONDS):
                await pump(client, provider, capture, audio_quota, meter)


async def metered_bridge(client, capture, key, audio_quota, meter):
    try:
        await meter.start()
        try:
            # Start renewing before the provider handshake, which may itself
            # take most of a reservation interval.
            async with asyncio.timeout(None) as timer:
                meter.first_timeout = timer
                await run_together(meter.renew(), bridge(client, capture, key, audio_quota, meter))
        except TimeoutError:
            if timer.expired() and not meter.confirmed:
                raise RelayError("no_caption") from None
            raise
        finally:
            meter.first_timeout = None
            await meter.settle(end=True)
    except WalletError as exc:
        if exc.code == "audio_wait":
            raise RelayError("audio_wait") from None
        raise RelayError("quota" if exc.status == 402 else "server") from None


def handshake_error(status, headers):
    if status in (401, 403, 404):
        return "config"
    if status in (402, 429):
        return "quota"
    if 500 <= status <= 599:
        return "quota" if headers and "Retry-After" in headers else "server"
    return "upstream"


async def translate_page(page, key):
    headers = {"Authorization": "Bearer " + key, "Accept-Encoding": "identity"}
    async with aiohttp.ClientSession(
        timeout=aiohttp.ClientTimeout(total=COMIC_TIMEOUT, connect=4),
        trust_env=False, cookie_jar=aiohttp.DummyCookieJar(), auto_decompress=False,
    ) as http:
        async with http.post(
            "https://api.openai.com/v1/responses", headers=headers,
            json=page.payload(), allow_redirects=False,
        ) as response:
            if response.status != 200:
                raise RelayError(handshake_error(response.status, response.headers))
            if (response.content_type != "application/json"
                    or response.headers.get("Content-Encoding", "identity") != "identity"
                    or (response.content_length or 0) > MAX_COMIC_RESPONSE):
                raise RelayError("upstream")
            raw = bytearray()
            async for chunk in response.content.iter_chunked(8192):
                raw.extend(chunk)
                if len(raw) > MAX_COMIC_RESPONSE:
                    raise RelayError("upstream")
            return page.translations(raw)


class Relay:
    """All checks and mutations of these bounded registries run on one event loop."""

    def __init__(self):
        self.wallet = wallet_from_environment()
        self.account_attempts = deque()
        self.attempts = deque()
        self.audio_quota = DailyQuota(limit("RELAY_DAILY_AUDIO_MINUTES", 600) * 60)
        self.comic_quota = DailyQuota(limit("RELAY_DAILY_COMIC_REQUESTS", 1000))
        self.nonces: dict[str, float] = {}
        self.tickets: dict[bytes, tuple[float, Capture, str | None]] = {}
        self.pending: set[str] = set()
        self.pending_pages: set[str] = set()
        self.active: dict[str, asyncio.Task] = {}
        self.sessions: dict[str, str] = {}

    def prune(self, now):
        while self.attempts and self.attempts[0] <= now - 60:
            self.attempts.popleft()
        self.nonces = {k: t for k, t in self.nonces.items() if t > now}
        self.tickets = {k: v for k, v in self.tickets.items() if v[0] > now}

    async def post(self, request):
        path = request.raw_path
        account_op = self.wallet is not None and path.startswith(ACCOUNT) and "?" not in path
        credential = bearer(request) if self.wallet else None
        if account_op:
            maximum = 2048
        elif path == TICKET:
            maximum, details = MAX_BODY, ticket_details
        elif path == COMIC:
            maximum, details = MAX_COMIC_BODY, comic_details
        else:
            return reply(400, "config")
        if ("Transfer-Encoding" in request.headers
                or "Content-Encoding" in request.headers
                or not 0 < (request.content_length or 0) <= maximum
                or single(request, "Content-Type").split(";")[0].strip().lower() != "application/json"):
            return reply(400, "config")
        try:
            async with asyncio.timeout(4):
                body = await request.read()
            if account_op:
                payload = parse(body.decode("utf-8"))
            else:
                capture, nonce = details(body)
        except (TimeoutError, ValueError, RecursionError, web.HTTPRequestEntityTooLarge):
            return reply(400, "config")
        now = monotonic()
        if account_op:
            while self.account_attempts and self.account_attempts[0] <= now - 60:
                self.account_attempts.popleft()
            if len(self.account_attempts) >= ACCOUNT_REQUESTS_PER_MINUTE:
                return reply(503, "server")
            self.account_attempts.append(now)
            result = await wallet_call(self.wallet.request, credential, path[len(ACCOUNT):], payload)
            return web.json_response(result, headers={"Cache-Control": "no-store"})
        key = operator_key()
        if not key:
            return reply(424, "config")
        self.prune(now)
        if nonce in self.nonces:
            return reply(403, "auth")
        if len(self.attempts) >= REQUESTS_PER_MINUTE:
            return reply(429, "quota")
        self.attempts.append(now)
        self.nonces[nonce] = now + REPLAY_SECONDS
        account = None
        if self.wallet:
            account, _ = await wallet_call(self.wallet.authenticate, credential)
        if isinstance(capture, ComicPage):
            return await self.comic(capture, key, account, single(request, "X-Usage-Kind"),
                                    single(request, "X-Usage-Id"))
        if account:
            await wallet_call(self.wallet.audio_check, account, self.sessions.get(capture.safety_id))
        if not self.audio_quota.available():
            return reply(429, "quota")
        ticket = secrets.token_urlsafe(32)
        self.tickets[sha256(ticket.encode("ascii")).digest()] = (monotonic() + TICKET_TTL, capture, account)
        return web.json_response({"ticket": ticket}, headers={"Cache-Control": "no-store"})

    async def comic(self, page, key, account, kind, identifier):
        owner = page.safety_id
        if owner in self.pending_pages:
            response = reply(429, "quota")
            response.headers["X-Relay-Recovery"] = "page_busy"
            return response
        if (owner in self.pending or owner in self.active
                or len(self.pending | self.active.keys()) >= MAX_STREAMS):
            return reply(429, "quota")
        self.pending.add(owner)
        self.pending_pages.add(owner)
        reserved = None
        try:
            if account:
                reserved = await wallet_call(self.wallet.page_start, account, kind, identifier)
            # Retain the operator's independent safety limit on all provider calls.
            if not self.comic_quota.take():
                return reply(429, "quota")
            translations = await translate_page(page, key)
            if reserved:
                attempt, reserved = reserved, None
                await wallet_call(self.wallet.page_result, account, kind, identifier, attempt, True)
            return web.json_response({"translations": translations}, headers={"Cache-Control": "no-store"})
        except WalletError:
            raise
        except RelayError as exc:
            status = {"config": 424, "quota": 429, "server": 503}.get(exc.code, 502)
            return reply(status, exc.code)
        except (aiohttp.ClientError, OSError):
            return reply(504, "connection")
        except Exception:
            # Never expose provider payloads, credentials or untrusted OCR text.
            return reply(502, "upstream")
        finally:
            self.pending_pages.discard(owner)
            self.pending.discard(owner)
            if reserved:
                with suppress(WalletError):
                    await wallet_call(self.wallet.page_result, account, kind, identifier, reserved, False)

    async def stream(self, request):
        auth = re.fullmatch(r"Bearer ([A-Za-z0-9_-]{43})", single(request, "Authorization"))
        installation = single(request, "X-Installation-Id")
        if request.raw_path != STREAM or not auth or not UUID4.fullmatch(installation):
            return reply(403, "auth")
        # 9,600 PCM bytes -> 12,800 base64 characters, up to 2x for JSON slash escaping.
        client = web.WebSocketResponse(compress=False, max_msg_size=26 * 1024, heartbeat=20, timeout=1)
        if not client.can_prepare(request).ok:
            return reply(400, "config")
        digest = sha256(auth[1].encode("ascii")).digest()
        # Pop before the first await. The issued handle is never restored on failure.
        ticket = self.tickets.pop(digest, None)
        if not ticket or ticket[0] <= monotonic() or ticket[1].safety_id != installation_id(installation):
            return reply(403, "auth")
        capture = ticket[1]
        owner = capture.safety_id
        if owner in self.pending:
            # A previous setup or request may still be releasing this owner's slot.
            # Use the client's temporary-error backoff; every retry still needs its own ticket.
            return reply(503, "server")
        if owner not in self.active and len(self.pending | self.active.keys()) >= MAX_STREAMS:
            return reply(429, "quota")
        key = operator_key()
        if not key:
            return reply(424, "config")
        if not self.audio_quota.available():
            return reply(429, "quota")
        self.pending.add(owner)
        connection = code = None
        close_code = 1000
        try:
            await client.prepare(request)
            expected = configuration(capture)
            async with asyncio.timeout(5):
                if await read_event(client, "config") != expected:
                    raise RelayError("config")
            # A pre-issued ticket cannot reserve quota or defeat another stream's charges.
            if not self.audio_quota.take():
                raise RelayError("quota")
            # A network change can leave the old socket half-open. Validate
            # the replacement first, then finish both old pumps before dialing.
            previous = self.active.get(owner)
            if previous is not None:
                if not previous.cancelling():
                    previous.cancel()
                await asyncio.shield(asyncio.gather(previous, return_exceptions=True))
            if ticket[2]:
                meter = AudioMeter(self.wallet, ticket[2])
                self.sessions[owner] = meter.identifier
                connection = asyncio.create_task(metered_bridge(client, capture, key, self.audio_quota, meter))
            else:
                connection = asyncio.create_task(bridge(client, capture, key, self.audio_quota))
            self.active[owner] = connection
            self.pending.remove(owner)
            await connection
        except asyncio.CancelledError:
            if asyncio.current_task().cancelling():
                raise
            close_code = 1008  # Superseded. The old Android session must not retry.
        except RelayError as exc:
            code = exc.code
        except aiohttp.WSServerHandshakeError as exc:
            code = handshake_error(exc.status, exc.headers)
        except (aiohttp.ClientError, OSError):
            code = "connection"
        except Exception:
            code = "upstream"
        finally:
            if connection is None:
                self.pending.discard(owner)
            elif self.active.get(owner) is connection:
                self.active.pop(owner)
                self.sessions.pop(owner, None)
        with suppress(Exception):
            if code and not client.closed:
                await send(client, error(code))
            await client.close(code=close_code)
        return client


def create_app():
    app = web.Application(
        middlewares=[handle_wallet_errors],
        client_max_size=max(MAX_BODY, MAX_COMIC_BODY),
        handler_args={"auto_decompress": False, "max_field_size": 16_512},
    )
    relay = Relay()
    if relay.wallet:
        for op in ("balance", "purchase", "delete", "comic/pulse", "comic/end", "image/finish"):
            app.router.add_post(ACCOUNT + op, relay.post)
    app.router.add_post(TICKET, relay.post)
    app.router.add_post(COMIC, relay.post)
    app.router.add_get(STREAM, relay.stream, allow_head=False)
    return app


if __name__ == "__main__":
    # In this dedicated process, suppress even framework exception / malformed header logs.
    logging.disable(logging.CRITICAL)
    web.run_app(create_app(), host=os.getenv("RELAY_BIND", "127.0.0.1"), port=int(os.getenv("PORT", "8080")),
                access_log=None, handler_cancellation=True, print=None)
