"""Loopback-only QA service tests. Firebase and Play never receive requests."""
import asyncio
from hashlib import sha256
import json
from uuid import uuid4
import unittest
from unittest.mock import patch

from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from test_free_relay import APPEND, BODY, INSTALL, TRANSLATE
from test_comic_relay import PAGE

import free_relay
from qa_wallet import create_app
from test_time_wallet import MemoryStore, Play
from time_wallet import Wallet


class QaWalletTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.options = {
            "TIME_METERING_ENABLED": "true", "TIME_TEST_PURCHASES": "true",
            "TIME_QA_EMAIL_SHA256": sha256(b"qa@example.invalid").hexdigest(),
        }
        self.sales = False
        self.now = 1_800_000_000_000
        self.store = MemoryStore()
        self.store.claimed = False
        self.play = Play()
        self.enterContext(patch.object(free_relay, "wallet_from_environment", self.wallet))

    def wallet(self):
        self.service = Wallet(self.store, self.play, self.verify, self.fail, self.fail, trial_key=b"x" * 32,
                              test=True, sales=self.sales, clock=lambda: self.now)
        return self.service

    def verify(self, token):
        if token == "error":
            raise ValueError("sensitive fixture text")
        return {"uid": token, "email": "wrong@example.invalid" if token == "other" else " QA@Example.Invalid ",
                "email_verified": {"unverified": False, "string": "true"}.get(token, True),
                "firebase": {"sign_in_provider": "password" if token == "password" else "google.com",
                             "identities": {"google.com": ["fixture-google"]}}}

    async def start(self, sales=False):
        self.sales = sales
        with patch("os.environ", {**self.options, "TIME_SALES_ENABLED": str(sales).lower()}):
            self.client = TestClient(TestServer(create_app()))
        await self.client.start_server()
        self.addAsyncCleanup(self.client.close)

    async def post(self, path="balance", token="tester", payload=None):
        headers = {"Authorization": "Bearer " + token} if token else {}
        return await self.client.post("/v1/account/" + path, headers=headers, json=payload or {})

    def test_unsafe_config_never_starts(self):
        self.sales = False
        for override in ({"TIME_METERING_ENABLED": "false"}, {"TIME_TEST_PURCHASES": "false"},
                         {"OPENAI_API_KEY": "fixture"}, {"OPENAI_API_KEY": ""},
                         {"TIME_QA_EMAIL_SHA256": ""}, {"TIME_QA_EMAIL_SHA256": "x" * 64}):
            with patch("os.environ", {**self.options, **override}), self.assertRaises(RuntimeError):
                create_app()

    async def test_unknown_routes_and_methods_never_touch_accounts(self):
        await self.start()
        for path in ("account/delete", "account/image/finish", "account/comic/pulse", "account/comic/end",
                     "free/comic", "free/ticket", "free/stream", "account/balance?x=1"):
            self.assertEqual(404, (await self.client.post("/v1/" + path, json={})).status)
        self.assertEqual(404, (await self.client.get("/v1/account/balance")).status)
        self.assertEqual({}, self.store.docs)

    async def test_verified_google_email_is_required_before_registration_or_purchase(self):
        await self.start(sales=True)
        for op in ("balance", "purchase"):
            for token in ("other", "unverified", "string", "password"):
                self.assertEqual(403, (await self.post(op, token)).status)
        self.assertEqual(401, (await self.post(token=None)).status)
        failure = await self.post(token="error")
        self.assertEqual(503, failure.status)
        self.assertNotIn("sensitive fixture text", await failure.text())
        self.assertEqual({}, self.store.docs)
        self.assertEqual([], self.play.calls)

    async def test_normalized_email_and_disabled_sales(self):
        await self.start()
        snapshot = await (await self.post()).json()
        self.assertEqual(600, snapshot["seconds"])
        self.assertFalse(snapshot["salesEnabled"])
        proof = self.play.add(snapshot["accountId"])
        self.assertEqual(409, (await self.post("purchase", payload=proof)).status)
        self.assertEqual([], self.play.calls)

    async def test_test_cards_only_and_no_double_grant(self):
        await self.start(sales=True)
        owner = (await (await self.post()).json())["accountId"]
        proof = self.play.add(owner)
        self.assertEqual(403, (await self.post("purchase", payload=proof)).status)
        self.play.purchases[proof["purchaseToken"]]["testPurchaseContext"] = {"fopType": "TEST"}
        for _ in range(2):
            response = await self.post("purchase", payload=proof)
            self.assertEqual(200, response.status)
            self.assertEqual(2400, (await response.json())["seconds"])
        self.assertEqual(1, len(self.play.calls))

    def test_translation_qa_fails_closed_without_explicit_configuration(self):
        for flag in ("true", "1", "mistyped"):
            with patch("os.environ", {**self.options, "TIME_QA_TRANSLATION_ENABLED": flag}), self.assertRaises(RuntimeError):
                create_app()

    def test_online_window_required_and_at_most_one_hour(self):
        for invalid in ("", "1.5", "1800000000", "1800003601"):
            with patch("os.environ", {**self.options, "TIME_QA_TRANSLATION_ENABLED": "true",
                                      "TIME_QA_UNTIL": invalid, "OPENAI_API_KEY": "loopback-only"}), \
                    patch("time.time", return_value=1800000000), self.assertRaises(RuntimeError):
                create_app()

    async def test_expiration_blocks_translation_but_not_the_wallet(self):
        await self.translation_qa()
        with patch("time.time", return_value=1800003600):
            for path in (free_relay.TICKET, free_relay.COMIC):
                response = await self.client.post(path, headers={"Authorization": "Bearer tester"}, json={})
                self.assertEqual(403, response.status)
            self.assertEqual(403, (await self.client.get(free_relay.STREAM)).status)
            self.assertEqual(200, (await self.post()).status)

    async def translation_qa(self):
        self.enterContext(patch("time.time", return_value=1800000000))
        self.options.update(TIME_QA_TRANSLATION_ENABLED="true", TIME_QA_UNTIL="1800003600",
                            OPENAI_API_KEY="loopback-only")
        self.enterContext(patch("os.environ", self.options.copy()))
        await self.start(sales=True)

    async def test_qa_translation_accepts_only_the_verified_tester_and_never_deletion(self):
        await self.translation_qa()
        for path, body in ((free_relay.TICKET, json.loads(BODY)), (free_relay.COMIC, PAGE)):
            response = await self.client.post(path, headers={"Authorization": "Bearer other"}, json=body)
            self.assertEqual(403, response.status)
        self.assertEqual(404, (await self.post("delete")).status)
        self.assertEqual(404, (await self.client.post(free_relay.STREAM)).status)
        self.assertEqual(404, (await self.client.get(free_relay.TICKET)).status)
        self.assertEqual(404, (await self.client.post(free_relay.COMIC + "?unexpected")).status)
        self.assertEqual({}, self.store.docs)

    async def test_single_qa_ledger_from_login_through_translation_recovery_and_void(self):
        await self.translation_qa()
        before = await (await self.post()).json()
        self.assertEqual((600, 5), (before["seconds"], before["images"]))
        proof = self.play.add(before["accountId"])
        self.play.purchases[proof["purchaseToken"]]["testPurchaseContext"] = {"fopType": "TEST"}
        for _ in range(2):
            self.assertEqual(2400, (await (await self.post("purchase", payload=proof)).json())["seconds"])
        self.assertEqual(1, len(self.play.calls))

        async def provider(request):
            self.assertNotIn("tester", request.headers.get("Authorization", ""))
            socket = web.WebSocketResponse()
            await socket.prepare(request)
            await socket.receive_json()
            await socket.send_json({"type": "session.updated"})
            for _ in range(5):
                await socket.receive_json()
            await socket.send_json({"type": "session.output_transcript.delta", "delta": "안녕하세요."})
            await socket.receive()
            return socket

        upstream = web.Application()
        upstream.router.add_get("/audio", provider)
        fake = TestServer(upstream)
        await fake.start_server()
        self.addAsyncCleanup(fake.close)
        self.enterContext(patch.dict(free_relay.UPSTREAM, translate=str(fake.make_url("/audio"))))
        auth = {"Authorization": "Bearer tester"}
        ticket = await self.client.post(free_relay.TICKET, headers=auth, json={
            **json.loads(BODY), "nonce": str(uuid4()), "task": "translate"})
        self.assertEqual(200, ticket.status)
        socket = await self.client.ws_connect(free_relay.STREAM, headers={
            "Authorization": "Bearer " + (await ticket.json())["ticket"], "X-Installation-Id": INSTALL})
        self.addAsyncCleanup(socket.close)
        await socket.send_json(TRANSLATE)
        self.assertEqual({"type": "session.updated"}, await socket.receive_json(timeout=2))
        for _ in range(5):
            await socket.send_json({**APPEND, "type": "session.input_audio_buffer.append"})
        self.assertEqual("안녕하세요.", (await socket.receive_json(timeout=2))["delta"])
        # Disconnect before a graceful session.close, then reconnect to a new server instance.
        await socket.close()
        for _ in range(50):
            if not (await (await self.post()).json()).get("audioActive"):
                break
            await asyncio.sleep(0.02)
        await self.start(sales=True)
        self.assertEqual(2399, (await (await self.post()).json())["seconds"])
        with patch.object(free_relay, "translate_page", return_value=["가자!", "잠깐만."]):
            for kind in ("comic", "image"):
                page = str(uuid4())
                response = await self.client.post(free_relay.COMIC, headers={
                    **auth, "X-Usage-Kind": kind, "X-Usage-Id": page}, json={**PAGE, "nonce": str(uuid4())})
                self.assertEqual(200, response.status)
                if kind == "comic":
                    active = await self.post("comic/pulse", payload={"id": page, "active": True})
                    self.assertEqual(200, active.status)
                    self.now += 3000
                    paused = await self.post("comic/pulse", payload={"id": page, "active": False})
                    self.assertEqual(2396, (await paused.json())["seconds"])
                    self.now += 7000
                    stopped = await self.post("comic/end", payload={"id": page})
                    self.assertEqual(2396, (await stopped.json())["seconds"])
                else:
                    for _ in range(2):
                        saved = await (await self.post("image/finish", payload={"id": page, "saved": True})).json()
                        self.assertEqual((2396, 4), (saved["seconds"], saved["images"]))
        self.play.voided = [proof["purchaseToken"]]
        self.assertTrue(self.service.reconcile())
        after = await (await self.post()).json()
        self.assertEqual((596, 4), (after["seconds"], after["images"]))
        self.assertEqual(403, (await self.post("purchase", payload=proof)).status)
        self.assertNotIn("안녕하세요", repr(self.store.docs))
