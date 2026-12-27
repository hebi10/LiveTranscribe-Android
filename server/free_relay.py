"""Single-process anonymous relay for caption streams and comic OCR text."""
import asyncio
from collections import deque
from contextlib import suppress
from hashlib import sha256
import logging
import os
import re
import secrets
from time import monotonic, time

import aiohttp
from aiohttp import web

import billing_gateway as integrity
from comic_protocol import ComicPage, comic_details
from free_protocol import (
    AudioInput, Capture, RelayError, UUID4, configuration, installation_id,
    parse, provider_event, ticket_details,
)

TICKET = "/v1/free/ticket"
STREAM = "/v1/free/stream"
COMIC = "/v1/free/comic"
PUBLIC_TICKET = "/v1/public/ticket"
PUBLIC_STREAM = "/v1/public/stream"
PUBLIC_FORBIDDEN_HEADERS = ("X-Play-Integrity", "Proxy-Authorization", "X-Api-Key", "OpenAI-Api-Key", "Cookie")
TICKET_TTL = 30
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


def recovery_action(verdict, digest):
    """Choose a safe hint only AFTER valid_verdict has rejected a request. Never grants access."""
    if not isinstance(verdict, dict):
        return "refresh"
    details = verdict.get("requestDetails")
    if not isinstance(details, dict):
        return "refresh"
    if details.get("requestPackageName") != integrity.PACKAGE or details.get("requestHash") != digest:
        return "request"
    app = verdict.get("appIntegrity")
    if not isinstance(app, dict):
        return "refresh"
    if app.get("appRecognitionVerdict") == "UNRECOGNIZED_VERSION":
        return "app"
    if app.get("appRecognitionVerdict") != "PLAY_RECOGNIZED":
        return "refresh"
    if app.get("packageName") != integrity.PACKAGE:
        return "app"
    account = verdict.get("accountDetails")
    if not isinstance(account, dict):
        return "refresh"
    if account.get("appLicensingVerdict") == "UNLICENSED":
        return "account"
    if account.get("appLicensingVerdict") != "LICENSED":
        return "refresh"
    device = verdict.get("deviceIntegrity")
    if isinstance(device, dict):
        labels = device.get("deviceRecognitionVerdict", [])
        if isinstance(labels, list) and "MEETS_DEVICE_INTEGRITY" not in labels:
            return "device"
    # A stale or incomplete result can be checked once using an entirely fresh proof.
    return "refresh"


def reject_proof(path, action="request"):
    response = reply(403, "auth")
    if path == TICKET:
        # Fixed categories only. No requests, IDs, SDK payloads, timestamps or provider errors.
        action = action if action in ("account", "app", "device", "refresh") else "request"
        response.headers["X-Relay-Recovery"] = action
        with suppress(OSError):
            print("ticket_denied " + action, flush=True)
    return response


def single(request, name):
    values = request.headers.getall(name, [])
    return values[0] if len(values) == 1 else ""


def operator_key():
    key = os.getenv("OPENAI_API_KEY", "")
    return key if re.fullmatch(r"[!-~]{1,512}", key) else None


def decode(proof):
    # Cancellation of an asyncio task cannot stop an in-flight blocking request.
    if not integrity.SLOTS.acquire(blocking=False):
        raise integrity.RateLimited
    try:
        return integrity.decode_token(proof)
    finally:
        integrity.SLOTS.release()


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


async def pump(client, provider, capture):
    audio = AudioInput(capture.task)
    ready = False

    async def upload():
        while True:
            async with asyncio.timeout(IDLE_SECONDS):
                event = await read_event(client, "config")
            if not ready:
                raise RelayError("config")
            await send(provider, audio.accept(event))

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


async def bridge(client, capture, key):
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
            await pump(client, provider, capture)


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


class TicketRegistry:
    """Separate replay and issuance state for each trust boundary."""
    def __init__(self):
        self.attempts = deque()
        self.nonces: dict[str, float] = {}
        self.tickets: dict[bytes, tuple[float, Capture]] = {}

    def prune(self, now):
        while self.attempts and self.attempts[0] <= now - 60:
            self.attempts.popleft()
        self.nonces = {k: t for k, t in self.nonces.items() if t > now}
        self.tickets = {k: v for k, v in self.tickets.items() if v[0] > now}

    def issue(self, capture, now):
        ticket = secrets.token_urlsafe(32)
        self.tickets[sha256(ticket.encode("ascii")).digest()] = (now + TICKET_TTL, capture)
        return web.json_response({"ticket": ticket}, headers={"Cache-Control": "no-store"})


class Relay:
    """All checks and mutations of these bounded registries run on one event loop."""

    def __init__(self):
        self.protected = TicketRegistry()
        self.public = TicketRegistry()
        self.proofs: dict[bytes, float] = {}
        self.pending: set[str] = set()
        self.pending_pages: set[str] = set()
        self.active: dict[str, asyncio.Task] = {}

    async def post(self, request):
        path = request.raw_path
        if path in (TICKET, PUBLIC_TICKET):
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
        public = path == PUBLIC_TICKET
        if public:
            if "Authorization" in request.headers or any(h in request.headers for h in PUBLIC_FORBIDDEN_HEADERS):
                return reply(403, "auth")
        else:
            proof = single(request, "X-Play-Integrity")
            if not integrity.ATTESTATION.fullmatch(proof):
                return reject_proof(path)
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
        registry = self.public if public else self.protected
        registry.prune(now)
        if nonce in registry.nonces:
            return reject_proof(path)
        if not public:
            self.proofs = {k: t for k, t in self.proofs.items() if t > now}
            fingerprint = sha256(proof.encode("ascii")).digest()
            if fingerprint in self.proofs:
                return reject_proof(path)
        # Bound outstanding tickets and replay state without limiting live audio duration.
        if len(registry.attempts) >= integrity.REQUESTS_PER_MINUTE:
            # Temporary shared capacity must not terminate a public session on renewal.
            return reply(503, "server") if public else reply(429, "quota")
        registry.attempts.append(now)
        if public:
            registry.nonces[nonce] = now + integrity.REPLAY_SECONDS
            return registry.issue(capture, now)

        # Both protected endpoints share the same Play proof checks.
        self.proofs[fingerprint] = now + integrity.REPLAY_SECONDS
        digest = sha256(f"livetranscribe-free-v1\nPOST\n{path}\n".encode("ascii") + body).hexdigest()
        try:
            async with asyncio.timeout(12):
                verdict = await asyncio.to_thread(decode, proof)
            if not integrity.valid_verdict(verdict, digest, int(time() * 1000)):
                return reject_proof(path, recovery_action(verdict, digest))
        except integrity.Denied:
            return reject_proof(path, "refresh")
        except integrity.RateLimited:
            return reply(429, "quota")
        except Exception:
            # Third-party exceptions may contain credentials or response bodies.
            return reply(503, "server")
        # Two valid proofs for the same nonce may have raced during decoding.
        if nonce in registry.nonces:
            return reject_proof(path)
        now = monotonic()
        registry.nonces[nonce] = now + integrity.REPLAY_SECONDS
        if isinstance(capture, ComicPage):
            return await self.comic(capture, key)
        return registry.issue(capture, now)

    async def comic(self, page, key):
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
        public = request.raw_path == PUBLIC_STREAM
        if public and any(h in request.headers for h in PUBLIC_FORBIDDEN_HEADERS):
            return reply(403, "auth")
        if request.raw_path not in (STREAM, PUBLIC_STREAM) or not auth or not UUID4.fullmatch(installation):
            return reply(403, "auth")
        # 9,600 PCM bytes -> 12,800 base64 characters, up to 2x for JSON slash escaping.
        client = web.WebSocketResponse(compress=False, max_msg_size=26 * 1024, heartbeat=20, timeout=1)
        if not client.can_prepare(request).ok:
            return reply(400, "config")
        digest = sha256(auth[1].encode("ascii")).digest()
        # Pop before the first await. The issued handle is never restored on failure.
        registry = self.public if public else self.protected
        ticket = registry.tickets.pop(digest, None)
        if not ticket or ticket[0] <= monotonic() or ticket[1].safety_id != installation_id(installation):
            return reply(403, "auth")
        capture = ticket[1]
        # Share global capacity, but never let an unverified ID supersede a protected stream.
        owner = "public:" + capture.safety_id if public else capture.safety_id
        if owner in self.pending:
            # A previous setup or request may still be releasing this owner's slot.
            # Use the client's temporary-error backoff; every retry still needs its own ticket.
            return reply(503, "server")
        if owner not in self.active and len(self.pending | self.active.keys()) >= MAX_STREAMS:
            return reply(503, "server") if public else reply(429, "quota")
        key = operator_key()
        if not key:
            return reply(424, "config")
        self.pending.add(owner)
        connection = code = None
        close_code = 1000
        try:
            await client.prepare(request)
            expected = configuration(capture)
            async with asyncio.timeout(5):
                if await read_event(client, "config") != expected:
                    raise RelayError("config")
            # A network change can leave the old socket half-open. Authenticate
            # the replacement first, then finish both old pumps before dialing.
            previous = self.active.get(owner)
            if previous is not None:
                if not previous.cancelling():
                    previous.cancel()
                await asyncio.shield(asyncio.gather(previous, return_exceptions=True))
            connection = asyncio.create_task(bridge(client, capture, key))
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
    if os.getenv("PUBLIC_CAPTIONS_ENABLED") == "1":
        app.router.add_post(PUBLIC_TICKET, relay.post)
        app.router.add_get(PUBLIC_STREAM, relay.stream, allow_head=False)
    return app


if __name__ == "__main__":
    # In this dedicated process, suppress even framework exception / malformed header logs.
    logging.disable(logging.CRITICAL)
    web.run_app(create_app(), host=os.getenv("RELAY_BIND", "127.0.0.1"), port=int(os.getenv("PORT", "8080")),
                access_log=None, handler_cancellation=True, print=None)
