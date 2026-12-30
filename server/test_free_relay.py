"""Run real relay routes against a loopback provider without platform services."""
import asyncio
from base64 import b64encode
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

import free_protocol as protocol
import free_relay as relay

INSTALL = "12345678-1234-4123-8abc-0123456789ab"
NONCE = "87654321-4321-4321-bcde-9876543210ab"
BODY = (b'{"task":"transcribe","language":"en","installation":"12345678-1234-4123-8abc-0123456789ab",'
        b'"nonce":"87654321-4321-4321-bcde-9876543210ab"}')
TICKET = "/v1/free/ticket"
STREAM = "/v1/free/stream"


def error(code):
    return {"type": "error", "error": {"code": "relay_" + code}}


class RelayCase(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.enterContext(patch("os.environ", {"OPENAI_API_KEY": "only-a-local-fixture"}))
        await self.start_relay()

    async def start_relay(self, **settings):
        with patch.dict("os.environ", settings):
            self.client = TestClient(TestServer(relay.create_app()))
        await self.client.start_server()
        self.addAsyncCleanup(self.client.close)

    async def post(self, body=BODY, path=TICKET, **kwargs):
        headers = {"Content-Type": "application/json; charset=utf-8"}
        headers.update(kwargs)
        return await self.client.post(path, data=body, headers=headers)

    async def issue(self, **options):
        data = {**json.loads(BODY), **options}
        raw = json.dumps(data, separators=(",", ":")).encode()
        response = await self.post(raw)
        self.assertEqual(200, response.status)
        ticket = (await response.json())["ticket"]
        return {"Authorization": "Bearer " + ticket, "X-Installation-Id": data["installation"]}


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
    async def test_no_store_ticket_available_without_play_or_personal_credentials(self):
        response = await self.post()
        self.assertEqual(200, response.status)
        self.assertEqual("no-store", response.headers["Cache-Control"])
        result = await response.json()
        self.assertEqual({"ticket"}, result.keys())
        self.assertRegex(result["ticket"], r"^[a-zA-Z0-9_-]{43}$")

    async def test_legacy_headers_cannot_change_ticket_permissions_or_allow_replay(self):
        headers = {"X-Play-Integrity": "legacy-client", "Authorization": "unexpected"}
        response = await self.post(**headers)
        self.assertEqual(200, response.status)
        self.assertEqual({"ticket"}, (await response.json()).keys())
        self.assertEqual(403, (await self.post(**headers)).status)
        self.assertEqual(403, (await self.post()).status)

    async def test_invalid_request_rejected_before_ticket_creation(self):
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
        response = await self.client.post(
            TICKET, data=BODY, headers=[("Content-Type", "application/json")] * 2,
        )
        self.assertEqual(400, response.status)

    async def test_nonce_replay_is_blocked_even_for_another_installation_or_task(self):
        await self.issue()
        for replacement in (BODY.replace(INSTALL.encode(), str(uuid4()).encode()),
                            BODY.replace(b"transcribe", b"translate")):
            response = await self.post(replacement)
            self.assertEqual(403, response.status)
            self.assertEqual(error("auth"), await response.json())
            self.assertNotIn("X-Relay-Recovery", response.headers)
        await self.issue(nonce=str(uuid4()))

    async def test_parallel_redemptions_of_nonce_issue_once(self):
        replies = await asyncio.gather(self.post(), self.post())
        self.assertEqual([200, 403], sorted(response.status for response in replies))

    async def test_client_cannot_supply_a_missing_operator_key(self):
        with patch.dict("os.environ", {}, clear=True):
            reply = await self.post(Authorization="Bearer unexpected")
        self.assertEqual(424, reply.status)
        self.assertEqual(error("config"), await reply.json())

    async def test_request_budget_recovers_after_window(self):
        with patch.object(relay, "REQUESTS_PER_MINUTE", 1):
            await self.issue()
            later = BODY.replace(NONCE.encode(), str(uuid4()).encode())
            self.assertEqual(429, (await self.post(later)).status)
            with patch.object(relay, "monotonic", return_value=time.monotonic() + 61):
                self.assertEqual(200, (await self.post(later)).status)

    async def test_disabled_or_invalid_audio_budget_cannot_issue_tickets(self):
        for value in ("0", "-1", "", "unlimited"):
            await self.start_relay(RELAY_DAILY_AUDIO_MINUTES=value)
            response = await self.post()
            self.assertEqual(429, response.status)
            self.assertEqual(error("quota"), await response.json())


class StreamAuthTest(RelayCase):
    async def denied(self, headers, path=STREAM, status=403):
        with self.assertRaises(WSServerHandshakeError) as caught:
            await self.client.ws_connect(path, headers=headers)
        self.assertEqual(status, caught.exception.status)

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

    async def start(self, config=ASR, task="transcribe", language="en", installation=None):
        headers = await self.issue(task=task, language=language, nonce=str(uuid4()),
                                   installation=installation or str(uuid4()))
        socket = await self.client.ws_connect(STREAM, headers={**headers, "X-Private": "client"})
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
        await self.upstream.send_json({"type": "session.created"})
        await self.upstream.send_json({"type": "session.updated", "session": {"metadata": "private"}})
        self.assertEqual({"type": "session.updated"}, await socket.receive_json(timeout=2))
        return socket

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

    async def test_audio_budget_crosses_tasks_reinstalls_and_preissued_tickets(self):
        await self.start_relay(RELAY_DAILY_AUDIO_MINUTES="1")
        with patch.object(protocol, "monotonic", return_value=0) as clock:
            first = await self.start(TRANSLATE, "translate")
            frame = {**APPEND, "type": "session.input_audio_buffer.append"}
            # 295 frames of 200 ms each consume 59 seconds.
            for _ in range(295):
                clock.return_value += 0.2
                await first.send_json(frame)
                self.assertEqual(frame, await self.next_frame())
            await first.close()
            queued = await self.issue()
            second = await self.start()
            for _ in range(5):
                await second.send_json(APPEND)
                self.assertEqual(APPEND, await self.next_frame())
            clear = {"type": "input_audio_buffer.clear"}
            await second.send_json(clear)
            self.assertEqual(clear, await self.next_frame())
            await second.send_json(APPEND)
            self.assertEqual(error("quota"), await second.receive_json(timeout=2))
            await second.close()
        self.assertTrue(self.frames.empty())
        with self.assertRaises(WSServerHandshakeError) as denied:
            await self.client.ws_connect(STREAM, headers=queued)
        self.assertEqual(429, denied.exception.status)
        self.assertEqual(429, (await self.post(BODY.replace(NONCE.encode(), str(uuid4()).encode()))).status)
        self.assertEqual(2, len(self.requests))

    async def test_stream_lifetime_limits_active_connections(self):
        with patch.object(relay, "MAX_STREAM_SECONDS", 0.5):
            socket = await self.start()
            self.assertEqual(error("connection"), await socket.receive_json(timeout=2))
            await socket.close()
        await asyncio.wait_for(self.disconnected.wait(), timeout=2)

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
