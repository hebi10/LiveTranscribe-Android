"""Single-process anonymous relay for caption streams and comic OCR text."""
import asyncio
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
from free_protocol import (
    AudioInput, Capture, PCM_RATE, RelayError, UUID4, configuration, installation_id,
    parse, provider_event, ticket_details,
)

TICKET = "/v1/free/ticket"
STREAM = "/v1/free/stream"
COMIC = "/v1/free/comic"
TICKET_TTL = 30
REPLAY_SECONDS = 150
REQUESTS_PER_MINUTE = 60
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


async def pump(client, provider, capture, audio_quota):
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
                await send(client, event)
                if event["type"] == "session.closed":
                    return

    # A disconnect or cancellation in either direction immediately stops the other.
    tasks = [asyncio.create_task(upload()), asyncio.create_task(download())]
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


async def bridge(client, capture, key, audio_quota):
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
                await pump(client, provider, capture, audio_quota)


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
        self.attempts = deque()
        self.audio_quota = DailyQuota(limit("RELAY_DAILY_AUDIO_MINUTES", 600) * 60)
        self.comic_quota = DailyQuota(limit("RELAY_DAILY_COMIC_REQUESTS", 1000))
        self.nonces: dict[str, float] = {}
        self.tickets: dict[bytes, tuple[float, Capture]] = {}
        self.pending: set[str] = set()
        self.pending_pages: set[str] = set()
        self.active: dict[str, asyncio.Task] = {}

    def prune(self, now):
        while self.attempts and self.attempts[0] <= now - 60:
            self.attempts.popleft()
        self.nonces = {k: t for k, t in self.nonces.items() if t > now}
        self.tickets = {k: v for k, v in self.tickets.items() if v[0] > now}

    async def post(self, request):
        # Both endpoints share the same nonce registry and request limit.
        path = request.raw_path
        if path == TICKET:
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
            capture, nonce = details(body)
        except (TimeoutError, ValueError, RecursionError, web.HTTPRequestEntityTooLarge):
            return reply(400, "config")
        key = operator_key()
        if not key:
            return reply(424, "config")
        now = monotonic()
        self.prune(now)
        if nonce in self.nonces:
            return reply(403, "auth")
        if len(self.attempts) >= REQUESTS_PER_MINUTE:
            return reply(429, "quota")
        self.attempts.append(now)
        self.nonces[nonce] = now + REPLAY_SECONDS
        if isinstance(capture, ComicPage):
            return await self.comic(capture, key)
        if not self.audio_quota.available():
            return reply(429, "quota")
        ticket = secrets.token_urlsafe(32)
        self.tickets[sha256(ticket.encode("ascii")).digest()] = (now + TICKET_TTL, capture)
        return web.json_response({"ticket": ticket}, headers={"Cache-Control": "no-store"})

    async def comic(self, page, key):
        owner = page.safety_id
        if owner in self.pending_pages:
            response = reply(429, "quota")
            response.headers["X-Relay-Recovery"] = "page_busy"
            return response
        if (owner in self.pending or owner in self.active
                or len(self.pending | self.active.keys()) >= MAX_STREAMS):
            return reply(429, "quota")
        # Count even failed or cancelled upstream calls, which may already cost money.
        if not self.comic_quota.take():
            return reply(429, "quota")
        self.pending.add(owner)
        self.pending_pages.add(owner)
        try:
            translations = await translate_page(page, key)
            return web.json_response({"translations": translations}, headers={"Cache-Control": "no-store"})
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
        with suppress(Exception):
            if code and not client.closed:
                await send(client, error(code))
            await client.close(code=close_code)
        return client


def create_app():
    app = web.Application(
        client_max_size=max(MAX_BODY, MAX_COMIC_BODY),
        handler_args={"auto_decompress": False, "max_field_size": 16_512},
    )
    relay = Relay()
    app.router.add_post(TICKET, relay.post)
    app.router.add_post(COMIC, relay.post)
    app.router.add_get(STREAM, relay.stream, allow_head=False)
    return app


if __name__ == "__main__":
    # In this dedicated process, suppress even framework exception / malformed header logs.
    logging.disable(logging.CRITICAL)
    web.run_app(create_app(), host=os.getenv("RELAY_BIND", "127.0.0.1"), port=int(os.getenv("PORT", "8080")),
                access_log=None, handler_cancellation=True, print=None)
