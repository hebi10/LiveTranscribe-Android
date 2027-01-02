"""Exercise metering through the relay with loopback HTTP and isolated transactions."""
import asyncio
import copy
from hashlib import sha256
import json
from threading import Lock
import unittest
from unittest.mock import patch
from uuid import uuid4

from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

import free_relay as relay
from test_free_relay import APPEND, ASR, BODY, INSTALL, TRANSCRIPT, TRANSLATE, error
from test_comic_relay import PAGE


class MemoryStore:
    """Commit a fresh snapshot only if the transaction finishes successfully."""

    def __init__(self):
        self.lock = Lock()
        self.docs = {}
        self.claimed = True

    def run(self, fn):
        with self.lock:
            self.buffer = copy.deepcopy(self.docs)
            result = fn(self)
            self.docs = self.buffer
            return result

    def get(self, collection, key):
        if collection == "timeTrials" and self.claimed:
            return {"claimed": True}
        return copy.deepcopy(self.buffer.get((collection, key)))

    def set(self, collection, key, value):
        self.buffer[collection, key] = copy.deepcopy(value)

    def delete(self, collection, key):
        self.buffer.pop((collection, key), None)

    def pending(self, collection="timePending"):
        return [data for (group, _), data in self.docs.items() if group == collection]


class Play:
    def __init__(self):
        self.purchases = {}
        self.unavailable = False
        self.calls = []
        self.voided = []

    def add(self, owner, product="time_30m", token="purchase.fixture.001"):
        self.purchases[token] = {
            "productLineItem": [{"productId": product, "productOfferDetails": {
                "quantity": 1, "refundableQuantity": 1,
                "consumptionState": "CONSUMPTION_STATE_YET_TO_BE_CONSUMED",
            }}],
            "purchaseStateContext": {"purchaseState": "PURCHASED"},
            "obfuscatedExternalAccountId": owner,
            "purchaseCompletionTime": "2027-01-01T14:59:59Z",
        }
        return {"productId": product, "purchaseToken": token}

    def purchase(self, token):
        return copy.deepcopy(self.purchases[token])

    def consume(self, product, token):
        self.calls.append((product, token))
        if self.unavailable:
            raise TimeoutError("private detail")
        item = self.purchases[token]["productLineItem"][0]
        if item["productId"] != product:
            raise ValueError
        item["productOfferDetails"]["consumptionState"] = "CONSUMPTION_STATE_CONSUMED"

    def refunds(self):
        return iter(self.voided)


class TimeWalletTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.now = 1_799_418_000_000
        self.store = MemoryStore()
        self.play = Play()
        self.deleted = []
        self.sales = True
        self.trial = False
        self.review_hash = None
        self.enterContext(patch("os.environ", {"OPENAI_API_KEY": "fixture", "TIME_METERING_ENABLED": "true"}))
        self.enterContext(patch.object(relay, "wallet_from_environment", self.wallet, create=True))
        self.translate = self.enterContext(patch.object(relay, "translate_page", return_value=["안녕", "반가워"]))
        await self.start()

    def wallet(self):
        from time_wallet import Wallet
        self.store.claimed = not self.trial
        self.service = Wallet(self.store, self.play, self.identity, self.deleted.append,
                              lambda uid: uid not in self.deleted, sales=self.sales,
                              trial_key=b"x" * 32, clock=lambda: self.now, review_code_sha256=self.review_hash)
        return self.service

    def identity(self, token):
        if token == "offline":
            raise TimeoutError("sensitive input")
        if token == "invalid":
            return {}
        return {"uid": "secret-uid-" + token, "auth_time": self.now // 1000 - (500 if token == "old" else 0),
                "firebase": {"sign_in_provider": "anonymous" if token == "guest" else "google.com",
                             "identities": {"google.com": ["google-" + token.partition("-")[0]]}}}

    async def start(self):
        self.client = TestClient(TestServer(relay.create_app()))
        await self.client.start_server()
        self.addAsyncCleanup(self.client.close)

    async def post(self, op="balance", payload=None, token="userA", **headers):
        path = op if op.startswith("/") else "/v1/account/" + op
        if token:
            headers["Authorization"] = "Bearer " + token
        return await self.client.post(path, json=payload or {}, headers=headers)

    async def ok(self, *args, **kwargs):
        result = await self.post(*args, **kwargs)
        self.assertEqual(200, result.status, await result.text())
        self.assertEqual("no-store", result.headers["Cache-Control"])
        return await result.json()

    async def buy(self, product="time_30m", token="purchase.fixture.001"):
        owner = (await self.ok())["accountId"]
        return await self.ok("purchase", self.play.add(owner, product, token))

    async def page(self, kind, identifier, token="userA"):
        return await self.post(relay.COMIC, {**PAGE, "nonce": str(uuid4())}, token,
                               **{"X-Usage-Kind": kind, "X-Usage-Id": identifier})

    async def test_metering_prevents_anonymous_access_even_using_legacy_routes(self):
        for op, payload in [(relay.TICKET, json.loads(BODY)), (relay.COMIC, PAGE), ("balance", {})]:
            response = await self.post(op, payload, token=None)
            self.assertEqual(401, response.status)
        self.assertEqual(401, (await self.post(token="invalid")).status)
        self.assertEqual(403, (await self.post(token="guest")).status)
        self.assertEqual(503, (await self.post(token="offline")).status)
        self.assertEqual(400, (await self.post("balance", {"uid": "other"})).status)
        self.assertEqual(402, (await self.post(relay.TICKET, json.loads(BODY))).status)
        self.assertEqual(400, (await self.post(relay.COMIC, {**PAGE, 'nonce': str(uuid4())})).status)
        self.translate.assert_not_awaited()

    async def start_review(self):
        code = uuid4().hex
        self.review_hash = sha256(code.encode()).hexdigest()
        self.trial = True
        await self.start()
        return "review-v1." + code

    async def test_review_is_separate_from_trial_and_cannot_buy_restore_or_delete(self):
        from time_wallet import WalletError

        token = await self.start_review()
        data = await self.ok(token=token)
        owner = data["accountId"]
        self.assertEqual({"accountId": owner, "seconds": 3600, "images": 5, "salesEnabled": False}, data)
        self.assertEqual(["timeReviewAccounts"], [group for group, _ in self.store.docs])
        before = copy.deepcopy(self.store.docs)
        proof = self.play.add(owner)
        self.assertEqual(403, (await self.post("purchase", proof, token)).status)
        self.assertEqual(403, (await self.post("delete", token=token)).status)
        for retry in (False, True):
            with self.assertRaises(WalletError) as error:
                self.service.purchase(owner, proof["productId"], proof["purchaseToken"], retry=retry)
            self.assertEqual(403, error.exception.status)
        self.assertEqual([], self.play.calls)
        self.assertEqual([], self.deleted)
        self.assertEqual(before, self.store.docs)
        customer = await self.ok()
        self.assertNotEqual(owner, customer["accountId"])
        self.assertEqual(600, customer["seconds"])
        self.assertTrue(customer["salesEnabled"])
        self.assertEqual(2400, (await self.buy(token="purchase.fixture.002"))["seconds"])
        self.assertEqual(data, await self.ok(token=token))
        self.assertEqual(1, sum(key == "timeTrials" for key, _ in self.store.docs))
        for value in (token.partition(".")[2], self.review_hash):
            self.assertFalse(value in repr(self.store.docs) or value in repr(data))

    async def test_review_meter_preserves_audio_lease_and_failure_limits_when_reopened(self):
        from time_wallet import WalletError

        token = await self.start_review()
        login = await self.ok(token=token)
        self.assertEqual(3600, login["seconds"])
        owner = login["accountId"]
        session = str(uuid4())
        self.service.audio_start(owner, session)
        self.service.audio_settle(owner, session, 1, 96_000)
        active = await self.ok(token=token)
        self.assertTrue(active["audioActive"])
        self.assertEqual(3598, active["seconds"])
        self.assertEqual(409, (await self.page("comic", str(uuid4()), token)).status)
        self.service.audio_settle(owner, session, 2, 0, end=True)
        self.assertEqual(3600, (await self.ok(token=token))["seconds"])
        for _ in range(3):
            self.service.audio_start(owner, session)
            self.service.audio_settle(owner, session, 1, 0, end=True, unanswered=True)
            await self.ok(token=token)
        with self.assertRaises(WalletError) as error:
            self.service.audio_check(owner, None)
        self.assertEqual(429, error.exception.status)
        self.now += 60_001
        self.service.audio_check(owner, None)

    async def test_review_meter_reopens_only_after_image_or_comic_work_finishes(self):
        token = await self.start_review()
        await self.ok(token=token)
        image = str(uuid4())
        self.assertEqual(200, (await self.page("image", image, token)).status)
        await self.ok(token=token)
        saved = await self.ok("image/finish", {"id": image, "saved": True}, token)
        self.assertEqual(4, saved["images"])
        comic = str(uuid4())
        self.assertEqual(200, (await self.page("comic", comic, token)).status)
        await self.ok("comic/pulse", {"id": comic, "active": True}, token)
        self.now += 5000
        active = await self.ok("comic/pulse", {"id": comic, "active": True}, token)
        self.assertEqual((3595, 4, False), (active["seconds"], active["images"], active["salesEnabled"]))
        self.assertEqual(active, await self.ok(token=token))
        self.assertEqual(active, await self.ok("comic/end", {"id": comic}, token))
        refreshed = await self.ok(token=token)
        self.assertEqual((3600, 5), (refreshed["seconds"], refreshed["images"]))
        self.assertEqual(refreshed, await self.ok("image/finish", {"id": image, "saved": True}, token))
        self.assertEqual(["timeReviewAccounts"], [group for group, _ in self.store.docs])

    async def test_parallel_redelivery_is_one_credit_and_other_accounts_cannot_claim(self):
        snapshot = await self.ok()
        owner = snapshot["accountId"]
        self.assertRegex(owner, r"^[a-f0-9]{64}$")
        self.assertEqual({"accountId": owner, "seconds": 0, "images": 5, "salesEnabled": True}, snapshot)
        proof = self.play.add(owner)
        replies = await asyncio.gather(self.post("purchase", proof), self.post("purchase", proof))
        self.assertIn(200, [response.status for response in replies])
        self.assertEqual(1800, (await self.ok("purchase", proof))["seconds"])
        self.assertEqual(403, (await self.post("purchase", proof, "userB")).status)
        self.assertEqual(0, (await self.ok(token="userB"))["seconds"])
        await self.start()
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertNotIn("secret-uid-", repr(self.store.docs))
        self.assertNotIn(proof["purchaseToken"], repr(self.store.docs))

    async def test_sales_disabled_and_trial_is_granted_only_once(self):
        self.sales, self.trial = False, True
        await self.start()
        snapshot = await self.ok()
        self.assertFalse(snapshot["salesEnabled"])
        self.assertEqual(600, snapshot["seconds"])
        self.assertEqual(600, (await self.ok())["seconds"])
        self.assertEqual(409, (await self.post("purchase", self.play.add(snapshot["accountId"]))).status)

    async def test_only_play_confirmed_one_unit_credit_matching_account_product_and_environment(self):
        owner = (await self.ok())["accountId"]
        for variant in ("PENDING", "CANCELLED", "wrong_product", "duplicate", "test", "consumed", "account",
                        "missing_quantity", "multiple", "boolean", "refunded"):
            proof = self.play.add(owner)
            purchase = self.play.purchases[proof["purchaseToken"]]
            lines = purchase["productLineItem"]
            offer = lines[0]["productOfferDetails"]
            match variant:
                case "PENDING" | "CANCELLED":
                    purchase["purchaseStateContext"]["purchaseState"] = variant
                case "test":
                    purchase["testPurchaseContext"] = {}
                case "wrong_product":
                    lines[0]["productId"] = "time_60m"
                case "duplicate":
                    lines.append(lines[0])
                case "consumed":
                    offer["consumptionState"] = "CONSUMPTION_STATE_CONSUMED"
                case "account":
                    purchase["obfuscatedExternalAccountId"] = ""
                case "missing_quantity":
                    offer.pop("quantity")
                case "multiple":
                    offer["quantity"] = 2
                case "boolean":
                    offer["quantity"] = True
                case "refunded":
                    offer["refundableQuantity"] = 0
            with self.subTest(variant=variant):
                self.assertIn((await self.post("purchase", proof)).status, (403, 409))
                self.assertEqual(0, (await self.ok())["seconds"])
        self.assertEqual([], self.play.calls)

    async def test_consumption_outage_and_crash_do_not_lose_or_repeat_the_grant(self):
        self.play.unavailable = True
        proof = self.play.add((await self.ok())["accountId"])
        reply = await self.post("purchase", proof)
        self.assertEqual(503, reply.status)
        self.assertNotIn("private detail", await reply.text())
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertEqual(1, len(self.store.pending()))
        self.play.unavailable = False
        await self.start()
        self.service.reconcile()
        self.assertEqual([], self.store.pending())
        self.assertEqual(1800, (await self.ok("purchase", proof))["seconds"])
        self.assertEqual(2, len(self.play.calls))

    async def test_trial_participation_survives_reinstall_reauth_and_firebase_uid_change(self):
        self.trial = True
        await self.start()
        results = await asyncio.gather(self.ok(), self.ok(), self.ok())
        self.assertEqual([600, 600, 600], [value["seconds"] for value in results])
        await self.start()
        self.assertEqual(600, (await self.ok())["seconds"])
        await self.ok("delete")
        self.assertEqual(0, (await self.ok(token="userA-rejoined"))["seconds"])
        self.assertEqual(600, (await self.ok(token="userB"))["seconds"])
        self.assertNotIn("google-user", repr(self.store.docs))

    async def test_delete_requires_recent_google_login_and_rejects_old_session(self):
        self.assertEqual(403, (await self.post("delete", token="old")).status)
        await self.buy()
        snapshot = await self.ok("delete")
        self.assertEqual((0, 0, False), (snapshot["seconds"], snapshot["images"], snapshot["salesEnabled"]))
        self.assertEqual(["secret-uid-userA"], self.deleted)
        self.assertEqual(403, (await self.post()).status)
        self.assertEqual(0, (await self.ok(token="userB"))["seconds"])

    async def test_mixed_30m_session_pause_comic_and_image_then_refund_only_unused_fifo(self):
        owner = (await self.buy())["accountId"]
        # 7:30 of 24 kHz PCM, 2:00 paused, 5:00 of active comics.
        session = str(uuid4())
        self.service.audio_start(owner, session)
        for seq in range(1, 91):
            self.now += 5000
            self.service.audio_settle(owner, session, seq, 240_000, end=(seq == 90))
        self.now += 120_000
        comic = str(uuid4())
        self.assertEqual(200, (await self.page("comic", comic)).status)
        await self.ok("comic/pulse", {"id": comic, "active": True})
        for _ in range(60):
            self.now += 5000
            await self.ok("comic/pulse", {"id": comic, "active": True})
        self.assertEqual(1050, (await self.ok("comic/end", {"id": comic}))["seconds"])
        image = str(uuid4())
        self.assertEqual(200, (await self.page("image", image)).status)
        snapshot = await self.ok("image/finish", {"id": image, "saved": True})
        self.assertEqual((1050, 4), (snapshot["seconds"], snapshot["images"]))
        self.assertEqual(4650, (await self.buy("time_60m", "purchase.fixture.002"))["seconds"])
        self.play.voided = ["purchase.fixture.001"]
        self.service.reconcile()
        self.service.reconcile()
        self.assertEqual(3600, (await self.ok())["seconds"])
        self.assertEqual(14400, (await self.buy("time_180m", "purchase.fixture.003"))["seconds"])
        self.assertEqual(403, (await self.post("purchase", {
            "productId": "time_30m", "purchaseToken": "purchase.fixture.001",
        })).status)

    async def test_image_multiple_batches_save_failure_retry_limit_and_korean_midnight(self):
        self.now = 1_799_333_999_000  # One second before midnight KST.
        for remaining in range(4, -1, -1):
            job = str(uuid4())
            self.assertEqual(200, (await self.page("image", job)).status)
            failed = await self.ok("image/finish", {"id": job, "saved": False})
            self.assertEqual(remaining + 1, failed["images"])
            for _ in range(2):
                self.assertEqual(200, (await self.page("image", job)).status)
            for _ in range(2):
                snapshot = await self.ok("image/finish", {"id": job, "saved": True})
                self.assertEqual((remaining, 0), (snapshot["images"], snapshot["seconds"]))
        self.assertEqual(200, (await self.page("image", job)).status)
        await self.ok("image/finish", {"id": job, "saved": True})
        denied = await self.page("image", str(uuid4()))
        self.assertEqual(429, denied.status)
        self.assertEqual("image_limit", denied.headers.get("X-Relay-Recovery"))
        self.assertEqual(5, (await self.ok(token="userB"))["images"])
        self.now += 1000
        self.assertEqual(5, (await self.ok())["images"])

    async def test_failed_requests_and_expired_image_hold_never_charge(self):
        image = str(uuid4())
        self.translate.side_effect = TimeoutError
        self.assertEqual(504, (await self.page("image", image)).status)
        self.assertEqual(409, (await self.post("image/finish", {"id": image, "saved": True})).status)
        self.translate.side_effect = None
        self.assertEqual(200, (await self.page("image", image)).status)
        self.now += 601_000
        self.assertEqual(409, (await self.post("image/finish", {"id": image, "saved": True})).status)
        self.assertEqual(5, (await self.ok())["images"])
        self.assertNotIn("行こう", repr(self.store.docs))

    async def test_comic_pauses_disconnect_and_end_cannot_deduct_twice(self):
        job = str(uuid4())
        self.assertEqual(402, (await self.page("comic", job)).status)
        await self.buy()
        self.assertEqual(409, (await self.post("comic/pulse", {"id": job, "active": True})).status)
        self.translate.side_effect = TimeoutError
        self.assertEqual(504, (await self.page("comic", job)).status)
        self.translate.side_effect = None
        self.assertEqual(200, (await self.page("comic", job)).status)
        await self.ok("comic/pulse", {"id": job, "active": True})
        self.now += 3000
        self.assertEqual(1797, (await self.ok("comic/pulse", {"id": job, "active": False}))["seconds"])
        self.now += 120_000
        await self.ok("comic/pulse", {"id": job, "active": True})
        self.now += 11_000
        await self.ok("comic/pulse", {"id": job, "active": True})
        self.now += 2000
        for _ in range(2):
            self.assertEqual(1795, (await self.ok("comic/end", {"id": job}))["seconds"])

    async def test_audio_overlap_sequence_replay_overdraft_expiry_and_renewal(self):
        owner = (await self.buy())["accountId"]
        instance = self.service
        identifier = str(uuid4())
        instance.audio_start(owner, identifier)
        self.assertEqual(409, (await self.page("comic", str(uuid4()))).status)
        self.assertEqual(409, (await self.page("image", str(uuid4()))).status)
        self.assertEqual(409, (await self.post(relay.TICKET, json.loads(BODY))).status)
        instance.audio_settle(owner, identifier, 1, 48_000)
        instance.audio_settle(owner, identifier, 1, 48_000)
        self.assertEqual(1799, (await self.ok())["seconds"])
        from time_wallet import WalletError
        with self.assertRaises(WalletError):
            instance.audio_settle(owner, identifier, 2, 480_002)
        self.now += 11_000
        self.assertEqual(200, (await self.page("comic", str(uuid4()))).status)
        with self.assertRaises(WalletError):
            instance.audio_settle(owner, identifier, 2, 48_000)
        self.assertEqual(1799, (await self.ok())["seconds"])

    async def test_unshown_comic_and_cancelled_start_do_not_bill_or_block_another_session(self):
        owner = (await self.buy())["accountId"]
        job = str(uuid4())
        self.assertEqual(200, (await self.page("comic", job)).status)
        self.now += 5500
        self.assertEqual(1800, (await self.ok("comic/end", {"id": job}))["seconds"])
        self.service.page_start(owner, "comic", job)
        await self.ok("comic/end", {"id": job})
        self.assertEqual(200, (await self.page("image", str(uuid4()))).status)

    async def test_auth_delete_failure_preserves_wallet_and_retry(self):
        await self.buy()
        def unavailable(uid):
            raise TimeoutError
        with patch.object(self.service, "delete_user", unavailable):
            self.assertEqual(503, (await self.post("delete")).status)
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertEqual(0, (await self.ok("delete"))["seconds"])

    async def test_sales_off_allows_finish_but_never_new_grants(self):
        self.play.unavailable = True
        proof = self.play.add((await self.ok())["accountId"])
        self.assertEqual(503, (await self.post("purchase", proof)).status)
        self.sales = False
        self.play.unavailable = False
        await self.start()
        self.assertEqual(1800, (await self.ok("purchase", proof))["seconds"])
        self.assertEqual([], self.store.pending())

    async def test_consume_reply_lost_is_recovered_from_play_state_in_private_job(self):
        proof = self.play.add((await self.ok())["accountId"])
        original = self.play.consume
        def crash(product, token):
            original(product, token)
            raise TimeoutError
        with patch.object(self.play, "consume", crash):
            self.assertEqual(503, (await self.post("purchase", proof)).status)
        self.service.reconcile()
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertEqual([], self.store.pending())
        self.assertEqual(1, len(self.play.calls))

    async def audio_server(self, task="transcribe"):
        frames = asyncio.Queue()
        self.forwarded = None

        async def provider(request):
            self.forwarded = request.headers
            self.upstream = socket = web.WebSocketResponse()
            await socket.prepare(request)
            await socket.receive_json()
            await socket.send_json({"type": "session.updated"})
            async for message in socket:
                await frames.put(message.json())
            return socket

        service = web.Application()
        service.router.add_get("/audio", provider)
        fake = TestServer(service)
        await fake.start_server()
        self.addAsyncCleanup(fake.close)
        self.enterContext(patch.dict(relay.UPSTREAM, {task: str(fake.make_url("/audio"))}))
        issued = await self.ok(relay.TICKET, {**json.loads(BODY), "nonce": str(uuid4()), "task": task})
        self.assertEqual({"ticket"}, issued.keys())
        client = await self.client.ws_connect(relay.STREAM, headers={
            "Authorization": "Bearer " + issued["ticket"], "X-Installation-Id": INSTALL,
        })
        self.addAsyncCleanup(client.close)
        await client.send_json(ASR if task == "transcribe" else TRANSLATE)
        self.assertEqual({"type": "session.updated"}, await client.receive_json(timeout=3))
        return client, frames

    async def first_text(self, client):
        first = {"type": TRANSCRIPT + "delta", "item_id": "opening", "delta": "Hello"}
        await self.upstream.send_json(first)
        self.assertEqual(first, await client.receive_json(timeout=3))

    async def test_empty_and_control_replies_do_not_charge_or_extend_the_initial_deadline(self):
        await self.buy()
        with patch.object(relay, "FIRST_CAPTION_SECONDS", 0.25, create=True):
            client, frames = await self.audio_server()
            await client.send_json(APPEND)
            self.assertEqual(APPEND, await asyncio.wait_for(frames.get(), 2))
            for event in ({"type": "input_audio_buffer.committed", "item_id": "one"},
                          {"type": TRANSCRIPT + "delta", "item_id": "one", "delta": " "},
                          {"type": TRANSCRIPT + "completed", "item_id": "one", "transcript": ""}):
                await self.upstream.send_json(event)
                self.assertEqual(event, await client.receive_json(timeout=2))
            self.assertEqual(error("no_caption"), await client.receive_json(timeout=2))
        after = await self.ok()
        self.assertEqual(1800, after["seconds"])
        self.assertNotIn("audioActive", after)

    async def test_translation_escrow_released_on_receive_or_charged_once_on_first_text(self):
        owner = (await self.buy())["accountId"]
        client, frames = await self.audio_server("translate")
        frame = {**APPEND, "type": "session.input_audio_buffer.append"}
        with patch.object(relay, "FIRST_CAPTION_SECONDS", 0.35, create=True):
            await client.send_json(frame)
            await asyncio.wait_for(frames.get(), 2)
            for delta in ("첫", " 문장"):
                event = {"type": "session.output_transcript.delta", "delta": delta}
                await self.upstream.send_json(event)
                self.assertEqual(event, await client.receive_json(timeout=2))
            await asyncio.sleep(0.45)
            await client.send_json(frame)
            await asyncio.wait_for(frames.get(), 2)
            await client.send_json({"type": "session.close"})
            self.assertEqual({"type": "session.close"}, await asyncio.wait_for(frames.get(), 2))
            await self.upstream.send_json({"type": "session.closed"})
            self.assertEqual({"type": "session.closed"}, await client.receive_json(timeout=2))
            await client.close()
        self.assertEqual(19_200, self.store.docs["timeAccounts", owner]["audioUsed"])
        self.assertNotIn("audioActive", await self.ok())

    async def test_silence_before_the_first_sentence_does_not_start_the_clock(self):
        await self.buy()
        with patch.object(relay, "FIRST_CAPTION_SECONDS", 0.25, create=True):
            client, frames = await self.audio_server()
            await client.send_json({**APPEND, "audio": "AAAAAA=="})
            await asyncio.wait_for(frames.get(), 2)
            await asyncio.sleep(0.35)
            await client.send_json(APPEND)
            await asyncio.wait_for(frames.get(), 2)
            event = {"type": TRANSCRIPT + "completed", "item_id": "one", "transcript": "Hi"}
            await self.upstream.send_json(event)
            self.assertEqual(event, await client.receive_json(timeout=2))

    async def test_tiny_balance_accepts_the_last_commit_and_grants_no_more_audio(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 9600
        client, frames = await self.audio_server()
        await client.send_json(APPEND)
        self.assertEqual(APPEND, await asyncio.wait_for(frames.get(), 2))
        await client.send_json(APPEND)
        commit = {"type": "input_audio_buffer.commit"}
        await client.send_json(commit)
        self.assertEqual(commit, await asyncio.wait_for(frames.get(), 2))
        await self.first_text(client)
        self.assertEqual(error("quota"), await client.receive_json(timeout=2))
        self.assertEqual(0, (await self.ok())["seconds"])

    async def test_last_second_of_transcription_can_wait_for_the_android_turn_boundary(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = relay.PCM_RATE
        client, frames = await self.audio_server()
        # Compress the 5s Android turn and 2s final grace while preserving their order.
        with patch.object(relay, "FINAL_CAPTION_GRACE", 0.2):
            for _ in range(5):
                await client.send_json(APPEND)
                self.assertEqual(APPEND, await asyncio.wait_for(frames.get(), 2))
            await asyncio.sleep(0.38)
            await client.send_json(APPEND)
            commit = {"type": "input_audio_buffer.commit"}
            await client.send_json(commit)
            self.assertEqual(commit, await asyncio.wait_for(frames.get(), 2))
            await self.first_text(client)
            self.assertEqual(error("quota"), await client.receive_json(timeout=2))
        self.assertEqual(0, (await self.ok())["seconds"])

    async def test_no_commit_cannot_hold_the_last_second_past_the_first_deadline(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 9600
        with patch.object(relay, "FIRST_CAPTION_SECONDS", 0.2):
            client, frames = await self.audio_server()
            await client.send_json(APPEND)
            self.assertEqual(APPEND, await asyncio.wait_for(frames.get(), 2))
            self.assertEqual(error("no_caption"), await client.receive_json(timeout=2))
        self.assertEqual(9600, self.store.docs["timeAccounts", owner]["lots"][0]["units"])

    async def test_translation_balance_limit_needs_no_explicit_commit(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 9600
        with patch.object(relay, "FINAL_CAPTION_GRACE", 0.2):
            client, frames = await self.audio_server("translate")
            frame = {**APPEND, "type": "session.input_audio_buffer.append"}
            await client.send_json(frame)
            self.assertEqual(frame, await asyncio.wait_for(frames.get(), 2))
            self.assertEqual(error("no_caption"), await client.receive_json(timeout=2))
        self.assertEqual(9600, self.store.docs["timeAccounts", owner]["lots"][0]["units"])

    async def test_tiny_balance_untouched_if_final_response_never_arrives(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 9600
        with patch.object(relay, "FINAL_CAPTION_GRACE", 0.2):
            client, frames = await self.audio_server()
            await client.send_json(APPEND)
            self.assertEqual(APPEND, await asyncio.wait_for(frames.get(), 2))
            commit = {"type": "input_audio_buffer.commit"}
            await client.send_json(commit)
            self.assertEqual(commit, await asyncio.wait_for(frames.get(), 2))
            self.assertEqual(error("no_caption"), await client.receive_json(timeout=2))
        self.assertEqual(9600, self.store.docs["timeAccounts", owner]["lots"][0]["units"])

    async def test_multiple_renewals_and_five_second_flush_do_not_collect_without_a_caption(self):
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        await meter.start()
        provider = AsyncMock()
        for i in range(50):
            await meter.upload(provider, APPEND)
            if i in (19, 39):
                self.now += 4000
                await meter.settle()
                self.assertEqual(1800, (await self.ok())["seconds"])
        await meter.upload(provider, APPEND)
        self.assertEqual(50, provider.send_json.await_count)
        await meter.settle(end=True)
        self.assertEqual(1800, (await self.ok())["seconds"])

    async def test_failed_first_text_delivery_releases_all_audio(self):
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        await meter.start()
        await meter.upload(AsyncMock(), APPEND)
        client = AsyncMock()
        client.send_json.side_effect = ConnectionResetError()
        with self.assertRaises(ConnectionResetError):
            await meter.deliver_first(client, {"type": TRANSCRIPT + "delta", "item_id": "one", "delta": "A"})
        await meter.settle(end=True)
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertEqual(0, self.store.docs["timeAccounts", owner].get("audioUsed", 0))

    async def test_first_text_after_renewal_charges_held_audio_once_and_continues(self):
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        await meter.start()
        target = AsyncMock()
        for i in range(50):
            await meter.upload(target, APPEND)
            if i in (19, 39):
                self.now += 4000
                await meter.settle()
        await meter.deliver_first(target, {"type": TRANSCRIPT + "delta", "item_id": "one", "delta": "A"})
        self.assertEqual(1790, (await self.ok())["seconds"])
        for _ in range(25):
            await meter.upload(target, APPEND)
        await meter.settle(end=True)
        self.assertEqual(15 * relay.PCM_RATE, self.store.docs["timeAccounts", owner]["audioUsed"])
        self.assertNotIn("audioActive", await self.ok())

    async def test_repeated_unanswered_audio_is_bounded_across_restarts_without_blocking_other_usage(self):
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        target = AsyncMock()
        # An idle connection or a short aborted start must not count as a sustained attempt.
        for frames in (0, 1, 10, 10, 10):
            meter = relay.AudioMeter(self.service, owner)
            await meter.start()
            for _ in range(frames):
                await meter.upload(target, APPEND)
            await meter.settle(end=True)
            self.now += 1000
        self.assertEqual(1800, (await self.ok())["seconds"])
        await self.start()
        timeout = await self.post(relay.TICKET, {**json.loads(BODY), "nonce": str(uuid4())})
        self.assertEqual(429, timeout.status)
        self.assertEqual("audio_wait", timeout.headers.get("X-Relay-Recovery"))
        self.assertTrue(1 <= int(timeout.headers["Retry-After"]) <= 60)
        with self.assertRaises(relay.WalletError) as limited:
            self.service.audio_start(owner, "preissued")
        self.assertEqual(429, limited.exception.status)
        identifier = str(uuid4())
        self.assertEqual(200, (await self.page("image", identifier)).status)
        await self.ok("image/finish", {"id": identifier, "saved": False})
        self.now += 60_000
        await self.ok(relay.TICKET, {**json.loads(BODY), "nonce": str(uuid4())})

    async def test_live_stream_silence_is_free_audio_stops_at_zero_and_never_forwards_identity(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 48_000
        socket, frames = await self.audio_server()
        self.assertEqual("Bearer fixture", self.forwarded["Authorization"])
        self.assertNotIn(owner, repr(self.forwarded))
        self.assertNotIn("userA", repr(self.forwarded))
        silent = {"type": APPEND["type"], "audio": "AAAAAA=="}
        for index, frame in enumerate((silent, APPEND, APPEND, APPEND, APPEND, APPEND)):
            await socket.send_json(frame)
            self.assertEqual(frame, await asyncio.wait_for(frames.get(), 3))
            if index == 1:
                await self.first_text(socket)
        self.assertEqual(error("quota"), await socket.receive_json(timeout=3))
        self.assertEqual(0, (await self.ok())["seconds"])
        self.assertNotIn(APPEND["audio"], repr(self.store.docs))

    async def test_audio_close_commits_only_fractional_pcm_and_releases_the_session(self):
        owner = (await self.buy())["accountId"]
        for _ in range(2):
            socket, frames = await self.audio_server()
            await socket.send_json(APPEND)
            await asyncio.wait_for(frames.get(), 3)
            await self.first_text(socket)
            await socket.close()
            for _ in range(50):
                if "lease" not in self.store.docs["timeAccounts", owner]:
                    break
                await asyncio.sleep(0.02)
        self.assertEqual(86_380_800, self.store.docs["timeAccounts", owner]["lots"][0]["units"])
        self.assertEqual(1800, (await self.ok())["seconds"])

    async def test_cancel_while_translating_releases_slot_and_rejects_late_result(self):
        identifier = str(uuid4())
        owner = (await self.buy())["accountId"]
        for kind, operation, key in [("image", "image/finish", "saved"), ("comic", "comic/pulse", "active")]:
            with self.subTest(kind=kind):
                reserved = self.service.page_start(owner, kind, identifier)
                await self.ok(operation, {"id": identifier, key: False})
                self.assertNotIn("lease", self.store.docs["timeAccounts", owner])
                second = self.service.page_start(owner, kind, identifier)
                from time_wallet import WalletError
                with self.assertRaises(WalletError):
                    self.service.page_result(owner, kind, identifier, reserved, True)
                self.service.page_result(owner, kind, identifier, second, True)
                await self.ok(operation, {"id": identifier, key: False})
        self.assertEqual(5, (await self.ok())["images"])

    async def test_midnight_does_not_duplicate_a_late_image_ack_or_retry(self):
        self.now = 1_799_333_999_000
        job = str(uuid4())
        self.assertEqual(200, (await self.page("image", job)).status)
        self.assertEqual(4, (await self.ok("image/finish", {"id": job, "saved": True}))["images"])
        self.now += 2000
        self.assertEqual(5, (await self.ok("image/finish", {"id": job, "saved": True}))["images"])
        self.assertEqual(200, (await self.page("image", job)).status)
        self.assertEqual(5, (await self.ok("image/finish", {"id": job, "saved": True}))["images"])

    async def test_retrying_an_inflight_final_audio_sequence_can_end_without_double_charging(self):
        owner = (await self.buy())["accountId"]
        session = str(uuid4())
        self.service.audio_start(owner, session)
        self.service.audio_settle(owner, session, 1, 48_000)
        self.service.audio_settle(owner, session, 1, 48_000, end=True)
        self.assertEqual(1799, (await self.ok())["seconds"])
        self.assertEqual(200, (await self.page("image", str(uuid4()))).status)

    async def test_provider_safety_identifier_never_reaches_billing_storage(self):
        await self.buy()
        socket, _ = await self.audio_server()
        safety_id = self.forwarded["OpenAI-Safety-Identifier"]
        self.assertNotIn(safety_id, repr(self.store.docs))
        other = {**json.loads(BODY), "nonce": str(uuid4()), "installation": str(uuid4())}
        self.assertEqual(409, (await self.post(relay.TICKET, other)).status)
        renewal = {**json.loads(BODY), "nonce": str(uuid4())}
        self.assertEqual(200, (await self.post(relay.TICKET, renewal)).status)
        await socket.close()

    async def test_test_environment_accepts_only_explicit_play_test_cards(self):
        self.service.test = True
        owner = (await self.ok())["accountId"]
        for context in [None, {}, {"fopType": "FOP_TYPE_UNSPECIFIED"}]:
            proof = self.play.add(owner)
            self.play.purchases[proof["purchaseToken"]]["testPurchaseContext"] = context
            self.assertEqual(403, (await self.post("purchase", proof)).status)
        proof = self.play.add(owner)
        self.play.purchases[proof["purchaseToken"]]["testPurchaseContext"] = {"fopType": "TEST"}
        self.assertEqual(1800, (await self.ok("purchase", proof))["seconds"])

    async def test_all_test_packs_credit_once_and_leave_image_quota_untouched(self):
        self.trial = True
        await self.start()
        self.service.test = True
        initial = await self.ok()
        self.assertEqual((600, 5), (initial["seconds"], initial["images"]))
        for index, (product, expected) in enumerate((
                ("time_30m", 2400), ("time_60m", 6000), ("time_180m", 16800)), start=1):
            with self.subTest(product=product):
                proof = self.play.add(initial["accountId"], product, "fixture.test." + product)
                self.play.purchases[proof["purchaseToken"]]["testPurchaseContext"] = {"fopType": "TEST"}
                for _ in range(2):
                    snapshot = await self.ok("purchase", proof)
                    self.assertEqual((expected, 5), (snapshot["seconds"], snapshot["images"]))
                self.assertEqual(index, len(self.play.calls))
                self.assertEqual([], self.store.pending())
                self.assertNotIn(proof["purchaseToken"], repr(self.store.docs))

    async def test_unavailable_play_lookup_then_automatic_refund_never_credits(self):
        from time_wallet import WalletError
        self.trial = True
        await self.start()
        self.service.test = True
        proof = self.play.add((await self.ok())["accountId"])
        receipt = self.play.purchases[proof["purchaseToken"]]
        receipt["testPurchaseContext"] = {"fopType": "TEST"}
        with patch.object(self.play, "purchase", side_effect=WalletError(503)):
            self.assertEqual(503, (await self.post("purchase", proof)).status)
        receipt["purchaseStateContext"]["purchaseState"] = "CANCELLED"
        self.assertEqual(403, (await self.post("purchase", proof)).status)
        snapshot = await self.ok()
        self.assertEqual((600, 5), (snapshot["seconds"], snapshot["images"]))
        self.assertEqual([], self.play.calls)
        self.assertEqual([], self.store.pending())
        self.assertFalse(any(group == "timeOrders" for group, _ in self.store.docs))

    async def test_invalid_refund_state_or_incomplete_purchase_cannot_grant(self):
        owner = (await self.ok())["accountId"]
        for field in ["missing", "boolean", "no_completion"]:
            proof = self.play.add(owner)
            purchase = self.play.purchases[proof["purchaseToken"]]
            offer = purchase["productLineItem"][0]["productOfferDetails"]
            if field == "missing":
                offer.pop("refundableQuantity")
            elif field == "boolean":
                offer["refundableQuantity"] = True
            else:
                purchase.pop("purchaseCompletionTime")
            self.assertEqual(403, (await self.post("purchase", proof)).status)
            self.assertEqual(0, (await self.ok())["seconds"])

    async def test_verified_account_cannot_inject_time_or_forge_image_completion(self):
        payload = {"id": str(uuid4()), "saved": True}
        self.assertEqual(409, (await self.post("image/finish", payload)).status)
        self.assertEqual(400, (await self.post("comic/pulse", {"id": payload["id"], "active": 1})).status)
        self.assertEqual(400, (await self.post("purchase", {"seconds": 10800})).status)
        self.assertEqual(0, (await self.ok())["seconds"])

    async def test_refund_never_cancels_a_pending_image_save(self):
        await self.buy()
        image = str(uuid4())
        self.assertEqual(200, (await self.page("image", image)).status)
        self.play.voided = ["purchase.fixture.001"]
        self.service.reconcile()
        result = await self.ok("image/finish", {"id": image, "saved": True})
        self.assertEqual((0, 4), (result["seconds"], result["images"]))

    async def test_refund_during_audio_holds_the_slot_then_closes_at_zero(self):
        owner = (await self.buy())["accountId"]
        stream = str(uuid4())
        self.service.audio_start(owner, stream)
        self.play.voided = ["purchase.fixture.001"]
        self.service.reconcile()
        self.assertEqual(409, (await self.page("image", str(uuid4()))).status)
        self.assertEqual(0, self.service.audio_settle(owner, stream, 1, 96_000))
        self.assertEqual(0, (await self.ok())["seconds"])
        self.assertEqual(200, (await self.page("image", str(uuid4()))).status)

    async def test_refund_of_reserved_audio_cannot_debit_another_purchase(self):
        owner = (await self.buy())["accountId"]
        await self.buy("time_60m", "purchase.fixture.002")
        stream = str(uuid4())
        self.service.audio_start(owner, stream)
        self.play.voided = ["purchase.fixture.001"]
        self.service.reconcile()
        self.assertEqual(0, self.service.audio_settle(owner, stream, 1, 96_000))
        self.assertEqual(3600, (await self.ok())["seconds"])
        # Reserving the unaffected lot again still works.
        self.service.audio_start(owner, "new")
        self.service.audio_settle(owner, "new", 1, 48_000, end=True)
        self.assertEqual(3599, (await self.ok())["seconds"])

    async def test_void_only_invalidates_lots_covered_by_this_reservation(self):
        owner = (await self.buy())["accountId"]
        await self.buy("time_60m", "purchase.fixture.002")
        stream = str(uuid4())
        self.service.audio_start(owner, stream)
        self.play.voided = ["purchase.fixture.002"]
        self.service.reconcile()
        self.assertGreater(self.service.audio_settle(owner, stream, 1, 48_000), 0)
        self.assertEqual(1799, (await self.ok())["seconds"])

    async def test_cross_lot_audio_is_invalidated_even_if_the_second_order_is_refunded(self):
        owner = (await self.buy())["accountId"]
        self.store.docs["timeAccounts", owner]["lots"][0]["units"] = 48_000
        await self.buy("time_60m", "purchase.fixture.002")
        stream = str(uuid4())
        self.service.audio_start(owner, stream)
        self.play.voided = ["purchase.fixture.002"]
        self.service.reconcile()
        self.assertEqual(0, self.service.audio_settle(owner, stream, 1, 96_000, end=True))
        self.assertEqual(1, (await self.ok())["seconds"])

    async def test_audio_status_only_signals_an_unexpired_exclusive_audio_hold(self):
        owner = (await self.buy())["accountId"]
        self.assertNotIn("audioActive", await self.ok())
        self.service.audio_start(owner, "audio")
        self.assertIs(True, (await self.ok()).get("audioActive"))
        self.service.audio_settle(owner, "audio", 1, 0, end=True)
        self.assertNotIn("audioActive", await self.ok())
        self.service.audio_start(owner, "expired")
        self.now += 11_000
        self.assertNotIn("audioActive", await self.ok())

    async def test_refund_during_comic_only_charges_new_time_to_remaining_credit(self):
        await self.buy()
        await self.buy("time_60m", "purchase.fixture.002")
        job = str(uuid4())
        self.assertEqual(200, (await self.page("comic", job)).status)
        await self.ok("comic/pulse", {"id": job, "active": True})
        self.now += 2000
        self.play.voided = ["purchase.fixture.001"]
        self.service.reconcile()
        self.assertEqual(409, (await self.page("image", str(uuid4()))).status)
        self.now += 1000
        self.assertEqual(3599, (await self.ok("comic/end", {"id": job}))["seconds"])

    async def test_account_service_overload_is_not_an_image_limit(self):
        with patch.object(relay, "ACCOUNT_REQUESTS_PER_MINUTE", 1, create=True):
            await self.ok()
            response = await self.post()
            self.assertEqual(503, response.status)
            self.assertEqual(error("server"), await response.json())

    async def test_audio_reservation_renews_during_slow_provider_setup(self):
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        initial = self.now
        connected = asyncio.Event()

        async def slow_setup(*args):
            self.now += 7000
            for _ in range(50):
                lease = self.store.docs["timeAccounts", owner]["lease"]
                if lease["until"] == initial + 17_000:
                    connected.set()
                    return
                await asyncio.sleep(0.01)

        with patch.object(relay, "bridge", slow_setup), patch.object(relay, "RENEW_SECONDS", 0.01, create=True):
            await relay.metered_bridge(None, None, None, None, meter)
        self.assertTrue(connected.is_set())
        self.assertEqual(1800, (await self.ok())["seconds"])

    async def test_no_caption_releases_all_provisional_audio_even_on_disconnect(self):
        from base64 import b64encode
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        provider = AsyncMock()

        async def no_response(*args):
            # Playback reaches the provider without any downstream transcript.
            packet = relay.PCM_RATE // 50
            for level in (0, 1):
                frame = {**APPEND, "audio": b64encode(bytes([level]) * packet).decode("ascii")}
                for _ in range(50):
                    await meter.upload(provider, frame)
                    self.now += 20
            self.assertEqual(relay.PCM_RATE, meter.pending)
            self.assertGreater(meter.reserved, meter.pending)

        with patch.object(relay, "bridge", no_response):
            await relay.metered_bridge(None, None, None, None, meter)
        self.assertEqual(100, provider.send_json.await_count)
        self.assertEqual(1800, (await self.ok())["seconds"])
        self.assertNotIn("lease", self.store.docs["timeAccounts", owner])

    async def test_expired_local_audio_hold_never_forwards_pcm(self):
        from unittest.mock import AsyncMock
        owner = (await self.buy())["accountId"]
        meter = relay.AudioMeter(self.service, owner)
        provider = AsyncMock()
        with patch.object(relay, "monotonic", return_value=10) as clock:
            await meter.start()
            clock.return_value = 21
            with self.assertRaises(relay.RelayError):
                await meter.upload(provider, APPEND)
        provider.send_json.assert_not_awaited()

    async def test_interrupted_firestore_delete_reconciles_after_auth_user_is_gone(self):
        owner = (await self.buy())["accountId"]
        write = self.store.set

        def interrupt(collection, key, value):
            if collection == "timeAccounts" and value.get("deleted"):
                raise TimeoutError
            write(collection, key, value)

        with patch.object(self.store, "set", interrupt):
            self.assertEqual(503, (await self.post("delete")).status)
        self.assertEqual(["secret-uid-userA"], self.deleted)
        self.assertNotIn("secret-uid", repr(self.store.docs))
        self.now += 61_000
        await self.start()
        self.assertTrue(self.service.reconcile())
        self.assertEqual({"deleted": True}, self.store.docs["timeAccounts", owner])
        self.assertFalse(any(group == "timeDeletions" for group, _ in self.store.docs))
        self.assertEqual(403, (await self.post()).status)

    async def test_cutoff_restores_only_play_completed_purchases_before_sales_stop(self):
        self.sales = False
        await self.start()
        self.service.cutoff_ms = 1_798_815_600_000  # 2027-01-01T15:00:00Z
        owner = (await self.ok())["accountId"]
        before = self.play.add(owner)
        self.assertEqual(1800, (await self.ok("purchase", before))["seconds"])
        after = self.play.add(owner, token="purchase.fixture.002")
        self.play.purchases[after["purchaseToken"]]["purchaseCompletionTime"] = "2027-01-01T15:00:01Z"
        self.assertEqual(409, (await self.post("purchase", after)).status)
        self.assertFalse((await self.ok())["salesEnabled"])
        self.assertEqual(1800, (await self.ok())["seconds"])

    async def test_late_failed_consumer_cannot_revert_a_successful_retry(self):
        owner = (await self.ok())["accountId"]
        proof = self.play.add(owner)
        consume = self.play.consume

        def superseded(product, token):
            self.now += 31_000
            with patch.object(self.play, "consume", consume):
                self.service.purchase(owner, product, token, retry=True)
            raise TimeoutError

        with patch.object(self.play, "consume", superseded):
            await self.post("purchase", proof)
        records = [entry for (group, _), entry in self.store.docs.items() if group == "timeOrders"]
        self.assertEqual([True], [entry["consumed"] for entry in records])
        self.assertEqual([], self.store.pending())
        self.assertEqual(1800, (await self.ok())["seconds"])
