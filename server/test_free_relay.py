"""Loopback only. Keep real Integrity verdict checks, replace remote I/O."""
import asyncio
from base64 import b64encode
from hashlib import sha256
import json
import time
import unittest
from unittest.mock import AsyncMock, patch
from uuid import uuid4

from aiohttp import (
    ClientSession, ServerDisconnectedError, WebSocketError, WSServerHandshakeError,
    WSMessage, WSMsgType, web,
)
from aiohttp.test_utils import TestClient, TestServer

import billing_gateway as integrity
import free_protocol as protocol
import free_relay as relay

INSTALL = "12345678-1234-4123-8abc-0123456789ab"
NONCE = "87654321-4321-4321-bcde-9876543210ab"
BODY = (b'{"task":"transcribe","language":"en","installation":"12345678-1234-4123-8abc-0123456789ab",'
        b'"nonce":"87654321-4321-4321-bcde-9876543210ab"}')
DIGEST = "3148b162a7842c25b848392c30fbebe406130a65d327db16d11b81244d45dce1"
TICKET = "/v1/free/ticket"
STREAM = "/v1/free/stream"
PUBLIC_TICKET = "/v1/public/ticket"
PUBLIC_STREAM = "/v1/public/stream"
PROOF = "test-standard-proof-" + "x" * 32


def verdict(digest=DIGEST):
    return {
        "requestDetails": {
            "requestPackageName": "com.hebi.livetranslate",
            "requestHash": digest,
            "timestampMillis": str(int(time.time() * 1000)),
        },
        "appIntegrity": {
            "appRecognitionVerdict": "PLAY_RECOGNIZED",
            "packageName": "com.hebi.livetranslate",
        },
        "accountDetails": {"appLicensingVerdict": "LICENSED"},
        "deviceIntegrity": {"deviceRecognitionVerdict": ["MEETS_DEVICE_INTEGRITY"]},
    }


def error(code):
    return {"type": "error", "error": {"code": "relay_" + code}}


class RelayCase(unittest.IsolatedAsyncioTestCase):
    public_enabled = False

    async def asyncSetUp(self):
        environment = {"OPENAI_API_KEY": "only-a-local-fixture"}
        if self.public_enabled:
            environment["PUBLIC_CAPTIONS_ENABLED"] = "1"
        self.enterContext(patch("os.environ", environment))
        self.decode = self.enterContext(patch.object(integrity, "decode_token", return_value=verdict()))
        self.client = TestClient(TestServer(relay.create_app()))
        await self.client.start_server()
        self.addAsyncCleanup(self.client.close)

    async def post(self, body=BODY, proof=PROOF, path=TICKET, **kwargs):
        headers = {"Content-Type": "application/json; charset=utf-8", "X-Play-Integrity": proof}
        headers.update(kwargs)
        return await self.client.post(path, data=body, headers=headers)

    async def issue(self, *, public=False, **options):
        data = {**json.loads(BODY), **options}
        raw = json.dumps(data, separators=(",", ":")).encode()
        if public:
            response = await self.client.post(PUBLIC_TICKET, json=data)
        else:
            digest = sha256(b"livetranscribe-free-v1\nPOST\n/v1/free/ticket\n" + raw).hexdigest()
            self.decode.return_value = verdict(digest)
            response = await self.post(raw, str(uuid4()))
        self.assertEqual(200, response.status)
        self.assertEqual("no-store", response.headers["Cache-Control"])
        payload = await response.json()
        self.assertEqual({"ticket"}, payload.keys())
        ticket = payload["ticket"]
        self.assertRegex(ticket, r"^[a-zA-Z0-9_-]{43}$")
        return {"Authorization": "Bearer " + ticket, "X-Installation-Id": data["installation"]}

    async def denied(self, headers, path=STREAM, status=403):
        with self.assertRaises(WSServerHandshakeError) as caught:
            await self.client.ws_connect(path, headers=headers)
        self.assertEqual(status, caught.exception.status)


class WebSocketReadTest(unittest.IsolatedAsyncioTestCase):
    async def test_transport_errors_trigger_recovery_in_both_directions(self):
        for error in (ConnectionResetError(), TimeoutError(), ServerDisconnectedError()):
            for malformed in ("config", "upstream"):
                socket = AsyncMock()
                socket.receive.return_value = WSMessage(WSMsgType.ERROR, error, None)
                with self.subTest(error=type(error).__name__, direction=malformed):
                    with self.assertRaises(protocol.RelayError) as raised:
                        await relay.read_event(socket, malformed)
                    self.assertEqual("connection", raised.exception.code)

    async def test_invalid_websocket_frames_keep_the_protocol_failure(self):
        socket = AsyncMock()
        socket.receive.return_value = WSMessage(WSMsgType.ERROR, WebSocketError(1002, "fixture"), None)
        for malformed in ("config", "upstream"):
            with self.assertRaises(protocol.RelayError) as raised:
                await relay.read_event(socket, malformed)
            self.assertEqual(malformed, raised.exception.code)


class TicketTest(RelayCase):
    async def test_public_routes_are_absent_by_default(self):
        self.assertEqual(404, (await self.client.post(PUBLIC_TICKET, json=json.loads(BODY))).status)
        await self.denied({}, PUBLIC_STREAM, status=404)

    async def test_ticket_denial_only_returns_fixed_recovery_codes_and_no_raw_proof(self):
        for section, field, value, action in [
            ("requestDetails", "requestHash", "a" * 64, "request"),
            ("requestDetails", "timestampMillis", "1", "refresh"),
            ("appIntegrity", "appRecognitionVerdict", "UNRECOGNIZED_VERSION", "app"),
            ("appIntegrity", "appRecognitionVerdict", "UNEVALUATED", "refresh"),
            ("accountDetails", "appLicensingVerdict", "UNLICENSED", "account"),
            ("accountDetails", "appLicensingVerdict", "UNEVALUATED", "refresh"),
            ("deviceIntegrity", "deviceRecognitionVerdict", [], "device"),
            ("deviceIntegrity", "deviceRecognitionVerdict", ["MEETS_BASIC_INTEGRITY"], "device"),
        ]:
            with self.subTest(section=section, action=action):
                payload = verdict()
                payload[section][field] = value
                self.decode.return_value = payload
                with patch("builtins.print") as record:
                    response = await self.post(proof=str(uuid4()))
                    self.assertEqual(403, response.status)
                    self.assertEqual(error("auth"), await response.json())
                    self.assertEqual("no-store", response.headers["Cache-Control"])
                    self.assertEqual(action, response.headers.get("X-Relay-Recovery"))
                    record.assert_called_once_with("ticket_denied " + action, flush=True)

    async def test_unevaluated_then_new_proof_and_nonce_can_recover_but_no_replays(self):
        denied = verdict()
        denied["appIntegrity"]["appRecognitionVerdict"] = "UNEVALUATED"
        self.decode.return_value = denied
        first = await self.post()
        self.assertEqual(403, first.status)
        self.assertEqual("refresh", first.headers.get("X-Relay-Recovery"))
        self.decode.return_value = verdict()
        repeated = await self.post()
        self.assertEqual(403, repeated.status)
        self.assertEqual("request", repeated.headers.get("X-Relay-Recovery"))
        headers = await self.issue(task="translate", language="auto", nonce=str(uuid4()))
        self.assertIn("Authorization", headers)
        self.assertEqual(2, self.decode.call_count)

    async def test_ticket_binds_original_bytes_and_discloses_only_one_opaque_handle(self):
        response = await self.post()
        self.assertEqual(200, response.status)
        self.assertEqual("no-store", response.headers["Cache-Control"])
        result = await response.json()
        self.assertEqual({"ticket"}, result.keys())
        self.assertRegex(result["ticket"], r"^[a-zA-Z0-9_-]{43}$")
        self.decode.assert_called_once_with(PROOF)

    async def test_altered_bytes_or_unrecognized_app_device_or_stale_verdict_fail_closed(self):
        for section, name, wrong in [
            ("requestDetails", "requestPackageName", "other.app"),
            ("requestDetails", "timestampMillis", "1"),
            ("appIntegrity", "packageName", "other.app"),
            ("appIntegrity", "appRecognitionVerdict", "UNEVALUATED"),
            ("accountDetails", "appLicensingVerdict", "UNLICENSED"),
            ("deviceIntegrity", "deviceRecognitionVerdict", ["MEETS_BASIC_INTEGRITY"]),
            ("requestDetails", "requestHash", "f" * 64),
        ]:
            with self.subTest(field=name):
                invalid = verdict()
                invalid[section][name] = wrong
                self.decode.return_value = invalid
                response = await self.post(proof=str(uuid4()))
                self.assertEqual(403, response.status)
                self.assertEqual(error("auth"), await response.json())
        self.decode.return_value = verdict()
        self.assertEqual(403, (await self.post(BODY + b" ")).status)

    async def test_invalid_request_rejected_before_integrity_service(self):
        for raw in [
            b"", b"[]", b"{}", b" " * 2049, b"\xff", BODY[:-1] + b',"task":"transcribe"}',
            BODY.replace(b"transcribe", b"custom"), BODY.replace(b'"en"', b'"fr"'),
            BODY.replace(INSTALL.encode(), INSTALL.upper().encode()),
            BODY.replace(b"-4123-", b"-5123-"), BODY.replace(b"-bcde-", b"-1cde-"),
            BODY.replace(NONCE.encode(), b""), BODY[:-1] + b',"model":"extra"}',
        ]:
            with self.subTest(length=len(raw)):
                response = await self.post(raw)
                self.assertEqual(400, response.status)
                self.assertEqual(error("config"), await response.json())
        for headers in [{"Content-Type": "text/plain"}, {"Content-Encoding": "gzip"}]:
            self.assertEqual(400, (await self.post(**headers)).status)
        self.assertEqual(400, (await self.post(path=TICKET + "?anything")).status)
        self.assertEqual(403, (await self.post(proof="short")).status)
        headers = [("Content-Type", "application/json"), ("X-Play-Integrity", PROOF)]
        for repeated in [[], [("X-Play-Integrity", PROOF)] * 2]:
            result = await self.client.post(TICKET, data=BODY, headers=headers[:1] + repeated)
            self.assertEqual(403, result.status)
        self.decode.assert_not_called()

    async def test_proof_and_successful_nonce_cannot_issue_again(self):
        self.assertEqual(200, (await self.post()).status)
        self.assertEqual(403, (await self.post(proof=str(uuid4()))).status)
        self.assertEqual(403, (await self.post(BODY.replace(NONCE.encode(), str(uuid4()).encode()))).status)
        self.assertEqual(1, self.decode.call_count)

    async def test_parallel_redemptions_of_nonce_issue_once(self):
        replies = await asyncio.gather(self.post(), self.post(proof=str(uuid4())))
        self.assertEqual([200, 403], sorted(response.status for response in replies))

    async def test_missing_key_and_integrity_failure_are_sanitized(self):
        with patch.dict("os.environ", {}, clear=True):
            reply = await self.post()
        self.assertEqual(424, reply.status)
        self.assertEqual(error("config"), await reply.json())
        self.decode.assert_not_called()
        for exc, status, code in [
            (integrity.RateLimited(), 429, "quota"),
            (integrity.Unavailable("private details"), 503, "server"),
            (integrity.Denied(), 403, "auth"),
            (OSError("private details"), 503, "server"),
        ]:
            with self.subTest(status=status):
                self.decode.side_effect = exc
                reply = await self.post(proof=str(uuid4()))
                self.assertEqual(status, reply.status)
                self.assertEqual(error(code), await reply.json())

    async def test_decode_budget_recovers_after_window(self):
        with patch.object(integrity, "REQUESTS_PER_MINUTE", 1):
            await self.issue()
            self.assertEqual(429, (await self.post(proof=str(uuid4()), body=BODY.replace(
                NONCE.encode(), str(uuid4()).encode()))).status)
            with patch.object(relay, "monotonic", return_value=time.monotonic() + 61):
                await self.issue(nonce=str(uuid4()))
        self.assertEqual(2, self.decode.call_count)


class PublicCaptionTest(RelayCase):
    public_enabled = True

    async def test_public_ticket_never_accepts_client_credentials_or_custom_payloads(self):
        data = json.loads(BODY)
        for name in ("Authorization", "X-Play-Integrity", "X-Api-Key", "Proxy-Authorization"):
            response = await self.client.post(PUBLIC_TICKET, json=data, headers={name: "private"})
            self.assertEqual(403, response.status)
            self.assertEqual(error("auth"), await response.json())
            self.assertNotIn("X-Relay-Recovery", response.headers)
        for raw in (BODY.ljust(1025), BODY[:-1] + b',"task":"translate"}',
                    BODY.replace(b"transcribe", b"comic"), BODY.replace(b'"en"', b'"fr"'),
                    BODY.replace(INSTALL.encode(), b"bad"), BODY.replace(NONCE.encode(), b"bad"),
                    BODY[:-1] + b',"key":"private"}', BODY[:-1] + b',"model":"other"}'):
            response = await self.client.post(PUBLIC_TICKET, data=raw, headers={"Content-Type": "application/json"})
            self.assertEqual(400, response.status)
            self.assertEqual(error("config"), await response.json())
        self.assertEqual(400, (await self.client.post(PUBLIC_TICKET + "?extra", json=data)).status)
        self.assertEqual(400, (await self.client.post(PUBLIC_TICKET, data=BODY)).status)
        with patch.dict("os.environ", {}, clear=True):
            response = await self.client.post(PUBLIC_TICKET, json=data)
        self.assertEqual(424, response.status)
        self.assertEqual(error("config"), await response.json())
        self.decode.assert_not_called()

    async def test_public_access_does_not_enable_unverified_free_or_comic_requests(self):
        for path in (TICKET, "/v1/free/comic"):
            response = await self.client.post(path, json=json.loads(BODY))
            self.assertEqual(403, response.status)
        self.assertEqual(404, (await self.client.post("/v1/public/comic", json=json.loads(BODY))).status)
        self.decode.assert_not_called()

    async def test_nonce_and_issuance_budget_are_independent_of_integrity(self):
        with patch.object(integrity, "REQUESTS_PER_MINUTE", 1):
            results = await asyncio.gather(*(self.client.post(PUBLIC_TICKET, json=json.loads(BODY)) for _ in range(2)))
            self.assertEqual([200, 403], sorted(response.status for response in results))
            self.decode.assert_not_called()
            data = {**json.loads(BODY), "nonce": str(uuid4())}
            busy = await self.client.post(PUBLIC_TICKET, json=data)
            self.assertEqual(503, busy.status)
            self.assertEqual(error("server"), await busy.json())
            self.assertNotIn("Retry-After", busy.headers)
            await self.issue()
            with patch.object(relay, "monotonic", return_value=time.monotonic() + 61):
                await self.issue(public=True, **data)
        self.assertEqual(1, self.decode.call_count)

    async def test_ticket_is_single_use_and_cannot_cross_routes_or_installations(self):
        public = await self.issue(public=True)
        protected = await self.issue()
        await self.denied(public, STREAM)
        await self.denied(protected, PUBLIC_STREAM)
        await self.denied({}, PUBLIC_STREAM)
        await self.denied(public, PUBLIC_STREAM + "?extra")
        await self.denied({**public, "X-Play-Integrity": PROOF}, PUBLIC_STREAM)
        await self.denied(list(public.items()) + [("Authorization", public["Authorization"])], PUBLIC_STREAM)
        async with self.client.ws_connect(PUBLIC_STREAM, headers=public):
            await self.denied(public, PUBLIC_STREAM)
        async with self.client.ws_connect(STREAM, headers=protected):
            await self.denied(protected, STREAM)
        wrong = await self.issue(public=True, nonce=str(uuid4()))
        await self.denied({**wrong, "X-Installation-Id": str(uuid4())}, PUBLIC_STREAM)
        await self.denied(wrong, PUBLIC_STREAM)
        with patch.object(relay, "TICKET_TTL", 0):
            expired = await self.issue(public=True, nonce=str(uuid4()))
        await self.denied(expired, PUBLIC_STREAM)

    async def test_pending_public_stream_uses_global_capacity_and_temporary_backoff(self):
        with patch.object(relay, "MAX_STREAMS", 1):
            async with self.client.ws_connect(PUBLIC_STREAM, headers=await self.issue(public=True)):
                retry = await self.issue(public=True, nonce=str(uuid4()))
                await self.denied(retry, PUBLIC_STREAM, status=503)
                await self.denied(retry, PUBLIC_STREAM)
                await self.denied(await self.issue(installation=str(uuid4())), status=429)


class StreamAuthTest(RelayCase):

    async def test_only_correct_installation_and_one_upgrade_per_ticket(self):
        headers = await self.issue()
        await self.denied({})
        await self.denied(headers, STREAM + "?task=translate")
        await self.denied(list(headers.items()) + [("Authorization", headers["Authorization"])])
        await self.denied({**headers, "X-Installation-Id": str(uuid4())})
        fresh = await self.issue(nonce=str(uuid4()))
        async with self.client.ws_connect(STREAM, headers=fresh):
            await self.denied(fresh)
        await self.denied(fresh)

    async def test_expired_handle_does_not_start_a_session(self):
        with patch.object(relay, "TICKET_TTL", 0):
            headers = await self.issue()
        await self.denied(headers)

    async def test_pending_handshakes_are_bounded_per_installation_and_globally(self):
        async with self.client.ws_connect(STREAM, headers=await self.issue()):
            await self.denied(await self.issue(nonce=str(uuid4())), status=503)
            with patch.object(relay, "MAX_STREAMS", 1):
                other = await self.issue(nonce=str(uuid4()), installation=str(uuid4()))
                await self.denied(other, status=429)


ASR = {
    "type": "session.update",
    "session": {"type": "transcription", "audio": {"input": {
        "format": {"type": "audio/pcm", "rate": 24000},
        "transcription": {"model": "gpt-live-transcribe", "language": "en"},
        "turn_detection": None,
    }}},
}
TRANSLATE = {"type": "session.update", "session": {"audio": {"output": {"language": "ko"}}}}
PCM = b64encode(b"\x00\x01" * 4800).decode()
APPEND = {"type": "input_audio_buffer.append", "audio": PCM}
TRANSCRIPT = "conversation.item.input_audio_transcription."


class ProtocolTest(unittest.TestCase):
    def test_language_cannot_override_approved_model_or_format(self):
        for language in ("auto", "en", "ja"):
            expected = json.loads(json.dumps(ASR))
            speech = expected["session"]["audio"]["input"]["transcription"]
            if language == "auto":
                speech.pop("language")
            else:
                speech["language"] = language
            capture = protocol.Capture("transcribe", language, "id")
            self.assertEqual(expected, protocol.configuration(capture))

    def test_rejects_invalid_pcm_and_cross_task_controls(self):
        for audio in (None, "", "%%%", "AA==", "AQI=\n", b64encode(bytes(9602)).decode()):
            with self.assertRaises(protocol.RelayError):
                protocol.AudioInput("transcribe").accept({**APPEND, "audio": audio})
        for event in ({"type": "input_audio_buffer.commit"}, {"type": "input_audio_buffer.clear"}, APPEND):
            with self.assertRaises(protocol.RelayError):
                protocol.AudioInput("translate").accept(event)

    def test_pacing_refills_for_continuous_sessions_without_accumulating_idle_credit(self):
        clock = self.enterContext(patch.object(protocol, "monotonic", return_value=0))
        stream = protocol.AudioInput("translate")
        audio = {**APPEND, "type": "session.input_audio_buffer.append"}
        for tick in range(10_000):
            clock.return_value = tick / 5
            self.assertEqual(audio, stream.accept(audio))
        clock.return_value += 3600
        for _ in range(10):
            stream.accept(audio)
        with self.assertRaises(protocol.RelayError):
            stream.accept(audio)

    def test_tiny_frames_cannot_flood_the_provider(self):
        with patch.object(protocol, "monotonic", return_value=1):
            stream = protocol.AudioInput("transcribe")
            with self.assertRaises(protocol.RelayError):
                for _ in range(1000):
                    stream.accept({**APPEND, "audio": "AQI="})


class RelayEndToEndTest(RelayCase):
    public_enabled = True

    async def asyncSetUp(self):
        # Keep real HTTP, WebSocket framing and both relay pumps. Only the two fixed
        # upstream URLs may be translated to loopback. No real key or external call.
        self.requests = []
        self.frames = asyncio.Queue()
        self.upstream = None
        self.disconnected = asyncio.Event()
        self.status = 101
        self.retry_after = False
        self.open_providers = 0
        self.max_open_providers = 0
        service = web.Application()
        service.router.add_get("/{path}", self.provider)
        fake = TestServer(service)
        await fake.start_server()
        self.addAsyncCleanup(fake.close)
        await super().asyncSetUp()
        connect = ClientSession.ws_connect
        upstream = {
            "wss://api.openai.com/v1/realtime?intent=transcription": "/asr",
            "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate": "/translation",
        }

        def loopback(session, url, **kwargs):
            if str(url) in upstream:
                url = fake.make_url(upstream[str(url)])
            elif getattr(url, "host", None) != "127.0.0.1":
                raise AssertionError("Unexpected destination")
            return connect(session, url, **kwargs)

        self.enterContext(patch.object(ClientSession, "ws_connect", loopback))

    async def provider(self, request):
        self.requests.append((request.path, request.headers))
        if self.status != 101:
            headers = {"Location": "/unexpected"}
            if self.retry_after:
                headers["Retry-After"] = "30"
            return web.Response(status=self.status, headers=headers)
        self.open_providers += 1
        self.max_open_providers = max(self.max_open_providers, self.open_providers)
        socket = self.upstream = web.WebSocketResponse()
        await socket.prepare(request)
        try:
            async for message in socket:
                await self.frames.put(message.json())
        finally:
            self.open_providers -= 1
            self.disconnected.set()
        return socket

    async def next_frame(self):
        return await asyncio.wait_for(self.frames.get(), timeout=2)

    async def start(self, config=ASR, task="transcribe", language="en", installation=None, *, public=False):
        headers = await self.issue(public=public, task=task, language=language, nonce=str(uuid4()),
                                   installation=installation or str(uuid4()))
        path = PUBLIC_STREAM if public else STREAM
        socket = await self.client.ws_connect(path, headers={**headers, "X-Private": "client"})
        await socket.send_json(config)
        upstream = json.loads(json.dumps(config))
        if task == "transcribe" and language != "auto":
            upstream["session"]["audio"]["input"]["transcription"] = {
                "model": "gpt-live-transcribe", "languages": [language],
            }
        self.assertEqual(upstream, await self.next_frame())
        _, sent = self.requests[-1]
        self.assertEqual("Bearer only-a-local-fixture", sent["Authorization"])
        self.assertRegex(sent["OpenAI-Safety-Identifier"], r"^[a-f0-9]{64}$")
        self.assertNotIn("X-Private", sent)
        self.assertNotIn("X-Installation-Id", sent)
        self.assertNotIn("X-Play-Integrity", sent)
        await self.upstream.send_json({"type": "session.created"})
        await self.upstream.send_json({"type": "session.updated", "session": {"metadata": "private"}})
        self.assertEqual({"type": "session.updated"}, await socket.receive_json(timeout=2))
        return socket

    async def test_public_korean_caption_and_reconnect_need_no_play_proof(self):
        headers = await self.issue(public=True, task="translate")
        async with self.client.ws_connect(PUBLIC_STREAM, headers=headers) as bad:
            await bad.send_json({"type": "session.update", "session": {"audio": {"output": {"language": "en"}}}})
            self.assertEqual(error("config"), await bad.receive_json(timeout=2))
        self.assertFalse(self.requests)
        with patch.object(relay, "MAX_STREAMS", 1):
            async with await self.start(installation=INSTALL, public=True) as old:
                self.assertEqual("/asr", self.requests[0][0])
                async with await self.start(TRANSLATE, "translate", "ja", INSTALL, public=True) as socket:
                    self.assertEqual(1008, (await old.receive(timeout=2)).data)
                    self.assertEqual(1, self.max_open_providers)
                    self.assertEqual("/translation", self.requests[-1][0])
                    audio = {**APPEND, "type": "session.input_audio_buffer.append"}
                    await socket.send_json(audio)
                    self.assertEqual(audio, await self.next_frame())
                    caption = {"type": "session.output_transcript.delta", "delta": "안녕하세요"}
                    await self.upstream.send_json({**caption, "audio": PCM, "metadata": "private"})
                    self.assertEqual(caption, await socket.receive_json(timeout=2))
        self.decode.assert_not_called()

    async def test_public_installation_cannot_replace_authenticated_stream(self):
        with patch.object(relay, "MAX_STREAMS", 1):
            async with await self.start(installation=INSTALL) as protected:
                await self.denied(await self.issue(public=True), PUBLIC_STREAM, status=503)
                await protected.send_json(APPEND)
                self.assertEqual(APPEND, await self.next_frame())

    async def test_transcription_round_trip_sends_only_audio_and_caption_fields(self):
        socket = await self.start()
        self.assertEqual("/asr", self.requests[0][0])
        for event in (APPEND, {"type": "input_audio_buffer.clear"}, APPEND, {"type": "input_audio_buffer.commit"}):
            await socket.send_json(event)
            self.assertEqual(event, await self.next_frame())
        await self.upstream.send_json({"type": "session.output_transcript.delta", "delta": "wrong task"})
        for event in (
            {"type": "input_audio_buffer.committed", "item_id": "it_1"},
            {"type": TRANSCRIPT + "delta", "item_id": "it_1", "delta": "Hel"},
            {"type": TRANSCRIPT + "completed", "item_id": "it_1", "transcript": "Hello"},
        ):
            await self.upstream.send_json({**event, "usage": {"cost": 1}, "audio": PCM, "message": "private"})
            self.assertEqual(event, await socket.receive_json(timeout=2))
        await socket.close()
        await asyncio.wait_for(self.disconnected.wait(), timeout=2)

    async def test_translation_returns_only_korean_text_and_close(self):
        socket = await self.start(TRANSLATE, "translate", "ja")
        self.assertEqual("/translation", self.requests[0][0])
        audio = {**APPEND, "type": "session.input_audio_buffer.append"}
        await socket.send_json(audio)
        self.assertEqual(audio, await self.next_frame())
        await self.upstream.send_json({"type": "session.output_audio.delta", "delta": PCM})
        await self.upstream.send_json({"type": TRANSCRIPT + "delta", "delta": "wrong task"})
        caption = {"type": "session.output_transcript.delta", "delta": "안녕하세요"}
        await self.upstream.send_json({**caption, "audio": PCM})
        self.assertEqual(caption, await socket.receive_json(timeout=2))
        await socket.send_json({"type": "session.close"})
        self.assertEqual({"type": "session.close"}, await self.next_frame())
        await self.upstream.send_json({"type": "session.closed", "usage": {}})
        self.assertEqual({"type": "session.closed"}, await socket.receive_json(timeout=2))
        self.assertEqual(WSMsgType.CLOSE, (await socket.receive(timeout=2)).type)

    async def test_japanese_hint_and_auto_detection_use_provider_format(self):
        for language in ("ja", "auto"):
            config = json.loads(json.dumps(ASR))
            hint = config["session"]["audio"]["input"]["transcription"]
            if language == "ja":
                hint["language"] = language
            else:
                hint.pop("language")
            socket = await self.start(config, language=language)
            await socket.close()

    async def test_max_pcm_with_android_json_slash_escaping(self):
        socket = await self.start(TRANSLATE, "translate")
        event = {"type": "session.input_audio_buffer.append", "audio": b64encode(b"\xff" * 9600).decode()}
        await socket.send_str(json.dumps(event).replace("/", r"\/"))
        self.assertEqual(event, await self.next_frame())
        await socket.close()

    async def test_invalid_configuration_never_connects_to_provider(self):
        for config in (
            {**ASR, "url": "wss://other.example"}, TRANSLATE, APPEND,
            {**ASR, "session": {**ASR["session"], "instructions": "override"}},
        ):
            headers = await self.issue(nonce=str(uuid4()), installation=str(uuid4()))
            async with self.client.ws_connect(STREAM, headers=headers) as socket:
                await socket.send_json(config)
                self.assertEqual(error("config"), await socket.receive_json(timeout=2))
        self.assertFalse(self.requests)

    async def test_no_duplicate_configuration_or_non_audio_events(self):
        for payload in (ASR, {"type": "response.create"}, {**APPEND, "model": "extra"},
                        {"type": "session.close"}, {"type": "input_audio_buffer.commit"}):
            socket = await self.start()
            await socket.send_json(payload)
            self.assertEqual(error("config"), await socket.receive_json(timeout=2))
            await socket.close()
        self.assertTrue(self.frames.empty())

    async def test_reject_binary_and_duplicate_json_audio_fields(self):
        socket = await self.start()
        await socket.send_bytes(b"not PCM text")
        self.assertEqual(error("config"), await socket.receive_json(timeout=2))
        await socket.close()
        socket = await self.start()
        await socket.send_str('{"type":"input_audio_buffer.append","audio":"AQI=","audio":"AQI="}')
        self.assertEqual(error("config"), await socket.receive_json(timeout=2))
        self.assertTrue(self.frames.empty())

    async def test_sanitizes_provider_errors_and_oversized_captions(self):
        for event, code in [
            ({"type": "error", "error": {"code": "invalid_api_key"}}, "config"),
            ({"type": "error", "error": {"code": "insufficient_quota"}}, "quota"),
            ({"type": "error", "error": {"type": "server_error", "message": "private"}}, "server"),
            ({"type": "error", "error": {"code": "server_error"}}, "server"),
            ({"type": "error", "error": {"type": "server_error", "code": "rate_limit_exceeded"}}, "quota"),
            ({"type": "error", "error": {"code": "unknown", "message": "private"}}, "upstream"),
            ({"type": TRANSCRIPT + "failed"}, "upstream"),
            ({"type": TRANSCRIPT + "delta", "item_id": "id", "delta": "x" * 8193}, "upstream"),
        ]:
            socket = await self.start()
            await self.upstream.send_json({**event, "message": "private"})
            self.assertEqual(error(code), await socket.receive_json(timeout=2))
            await socket.close()

    async def test_provider_handshake_cannot_redirect_credentials(self):
        for status, code in [(302, "upstream"), (401, "config"), (429, "quota"), (503, "server")]:
            self.status = status
            headers = await self.issue(nonce=str(uuid4()), installation=str(uuid4()))
            async with self.client.ws_connect(STREAM, headers=headers) as socket:
                await socket.send_json(ASR)
                self.assertEqual(error(code), await socket.receive_json(timeout=2))
        self.assertEqual(["/asr"] * 4, [path for path, _ in self.requests])

    async def test_no_frame_timeout_closes_both_sides(self):
        with patch.object(relay, "IDLE_SECONDS", 0.25):
            socket = await self.start()
            self.assertEqual(error("connection"), await socket.receive_json(timeout=2))
            await socket.close()
        await asyncio.wait_for(self.disconnected.wait(), timeout=2)

    async def test_pending_same_owner_reconnect_is_temporary_and_quota_still_applies(self):
        with patch.object(relay, "MAX_STREAMS", 1):
            initial = await self.issue(task="translate")
            async with self.client.ws_connect(STREAM, headers=initial) as pending:
                next_ticket = await self.issue(task="translate", nonce=str(uuid4()))
                with self.assertRaises(WSServerHandshakeError) as retry:
                    await self.client.ws_connect(STREAM, headers=next_ticket)
                self.assertEqual(503, retry.exception.status)
                self.assertNotIn("Retry-After", retry.exception.headers)
                with self.assertRaises(WSServerHandshakeError) as reused:
                    await self.client.ws_connect(STREAM, headers=next_ticket)
                self.assertEqual(403, reused.exception.status)
                other = await self.issue(nonce=str(uuid4()), installation=str(uuid4()))
                with self.assertRaises(WSServerHandshakeError) as denied:
                    await self.client.ws_connect(STREAM, headers=other)
                self.assertEqual(429, denied.exception.status)
                self.assertFalse(self.requests)
                await pending.send_json(TRANSLATE)
                self.assertEqual(TRANSLATE, await self.next_frame())
                await self.upstream.send_json({"type": "session.updated"})
                self.assertEqual({"type": "session.updated"}, await pending.receive_json(timeout=2))
                replacement = await self.start(TRANSLATE, task="translate", installation=INSTALL)
                async with replacement:
                    audio = {**APPEND, "type": "session.input_audio_buffer.append"}
                    await replacement.send_json(audio)
                    self.assertEqual(audio, await self.next_frame())
                    caption = {"type": "session.output_transcript.delta", "delta": "안녕하세요"}
                    await self.upstream.send_json(caption)
                    self.assertEqual(caption, await replacement.receive_json(timeout=2))
                    self.assertEqual(1, self.max_open_providers)

    async def test_reconnect_waits_for_prior_provider_and_preserves_new_ownership(self):
        with patch.object(relay, "MAX_STREAMS", 1):
            old = await self.start(installation=INSTALL)
            # Invalid replacement settings must not interrupt the live stream.
            headers = await self.issue(nonce=str(uuid4()))
            async with self.client.ws_connect(STREAM, headers=headers) as bad:
                await bad.send_json(TRANSLATE)
                self.assertEqual(error("config"), await bad.receive_json(timeout=2))
            await old.send_json(APPEND)
            self.assertEqual(APPEND, await self.next_frame())
            for _ in range(2):
                previous_provider = self.upstream
                new = await self.start(installation=INSTALL)
                self.assertTrue(previous_provider.closed)
                self.assertEqual(1, self.max_open_providers)
                closed = await old.receive(timeout=2)
                self.assertEqual((WSMsgType.CLOSE, 1008), (closed.type, closed.data))
                await old.close()
                # Late cleanup of the old client must not free the new owner's slot.
                other = await self.issue(nonce=str(uuid4()), installation=str(uuid4()))
                with self.assertRaises(WSServerHandshakeError) as denied:
                    await self.client.ws_connect(STREAM, headers=other)
                self.assertEqual(429, denied.exception.status)
                await new.send_json(APPEND)
                self.assertEqual(APPEND, await self.next_frame())
                old = new
            await old.close()

    async def test_provider_retry_after_disables_automatic_retry(self):
        self.status = 503
        self.retry_after = True
        async with self.client.ws_connect(STREAM, headers=await self.issue()) as socket:
            await socket.send_json(ASR)
            self.assertEqual(error("quota"), await socket.receive_json(timeout=2))
