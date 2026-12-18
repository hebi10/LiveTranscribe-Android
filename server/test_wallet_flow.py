"""Offline HTTP contract and Firestore transaction tests using local in-memory doubles."""
from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
import os
from threading import Barrier
import unittest
from unittest.mock import Mock, patch

from cryptography.fernet import Fernet

from test_wallet import purchase
import wallet
from wallet_ledger import BLOCK, CONSUMED, WalletError
import wallet_play as play
import wallet_store as store


class Documents:
    """Firestore-style document snapshots, no network. Sequential calls only."""
    def __init__(self):
        self.data = {}
        self.writing = False

    def doc(self, name, key):
        return name, key

    def collection(self, group):
        def stream():
            for (name, key), value in list(self.data.items()):
                if name == group:
                    yield Mock(id=key, to_dict=lambda data=value: deepcopy(data))
        return Mock(stream=stream)

    def ref(self, name, key):
        target = self.doc(name, key)

        def read(transaction=None):
            if transaction is not None:
                assert not transaction.writing
            value = deepcopy(self.data.get(target))
            return Mock(to_dict=lambda: value, exists=value is not None)

        return Mock(address=target, get=read)

    def set(self, ref, value):
        self.writing = True
        self.data[ref.address] = deepcopy(value)

    def update(self, ref, fields):
        self.writing = True
        self.data[ref.address].update(fields)

    def create(self, ref, value):
        assert ref.address not in self.data
        self.set(ref, value)

    def delete(self, ref):
        self.writing = True
        self.data.pop(ref.address, None)

    def transact(self, callback):
        self.writing = False
        previous = deepcopy(self.data)
        try:
            return callback(self)
        except Exception:
            self.data = previous
            raise


class AdminStartup(unittest.TestCase):
    def setUp(self):
        store.backend.cache_clear()
        self.addCleanup(store.backend.cache_clear)
        self.enterContext(patch.dict(os.environ, {
            "LIVE_WALLET_MODE": "test", "LIVE_FIREBASE_PROJECT": "demo-wallet",
            "LIVE_FIRESTORE_DATABASE": "wallet-test", "LIVE_ACCOUNT_SECRET": "x" * 32,
            "LIVE_TOKEN_KEY": Fernet.generate_key().decode("ascii"),
        }))
        self.app = Mock(project_id="demo-wallet")
        self.initialize = self.enterContext(patch.object(
            store.firebase_admin, "initialize_app", return_value=self.app))

        def lookup(name):
            if not self.initialize.called:
                raise ValueError("not initialized")
            return self.app
        self.enterContext(patch.object(store.firebase_admin, "get_app", side_effect=lookup))
        self.client = self.enterContext(patch.object(store.firestore, "client"))

    def test_parallel_first_requests_share_the_named_application(self):
        barrier = Barrier(4)

        def open_wallet():
            barrier.wait(timeout=5)
            return store.backend()[0]

        with ThreadPoolExecutor(max_workers=4) as pool:
            requests = [pool.submit(open_wallet) for _ in range(4)]
            self.assertTrue(all(r.result(timeout=5) is self.app for r in requests))
        self.initialize.assert_called_once_with(options={"projectId": "demo-wallet"}, name="lt-test-wallet")

    def test_retry_after_firestore_failure_reuses_app_and_rejects_other_project(self):
        db = Mock()
        self.client.side_effect = [RuntimeError("not ready"), db]
        with self.assertRaises(RuntimeError):
            store.backend()
        self.assertIs(store.backend()[1], db)
        self.initialize.assert_called_once()
        self.client.assert_called_with(app=self.app, database_id="wallet-test")
        store.backend.cache_clear()
        self.app.project_id = "other-project"
        with self.assertRaisesRegex(WalletError, "unavailable"):
            store.backend()
        self.assertEqual(self.client.call_count, 2)


class WalletFlow(unittest.TestCase):
    owner = "tester"
    product = "lt_minutes_30"
    token = "purchased.1234"

    def setUp(self):
        self.db = Documents()
        self.mock = self.enterContext(patch.object(store, "backend", return_value=(
            None, self.db, Fernet(Fernet.generate_key()))))
        self.enterContext(patch.object(store, "doc", self.db.ref))
        self.enterContext(patch.object(store, "transact", self.db.transact))
        store.prepare(self.owner, self.product)

    def add(self):
        return store.grant(self.owner, self.token, self.product, False)

    def balance(self):
        return store.snapshot(self.owner)["balanceSeconds"]

    def test_prepare_requires_a_single_known_product_bound_to_exact_bytes(self):
        self.enterContext(patch.object(wallet, "authenticate", return_value="uid"))
        self.enterContext(patch.object(store, "account_id", return_value="customer"))
        self.enterContext(patch.dict(os.environ, {"LIVE_TESTER_UIDS": "uid"}))
        proof = self.enterContext(patch.object(wallet, "verify_integrity"))
        ready = self.enterContext(patch.object(play, "ready"))
        for bad in (b'{}', b'{"productId":null}', b'{"productId":[]}',
                    b'{"productId":"lt_minutes_10"}', b'{"productId":"lt_minutes_30","amount":1}',
                    b'{"productId":"lt_minutes_30","productId":"lt_minutes_40"}'):
            with self.subTest(body=bad), self.assertRaisesRegex(WalletError, "bad_request"):
                wallet.dispatch("/v1/prepare", bad, "", "proof")
        ready.assert_not_called()
        self.assertNotIn((store.ACCOUNTS, "customer"), self.db.data)
        raw = b'{ "productId" : "lt_minutes_40" }'
        wallet.dispatch("/v1/prepare", raw, "", "proof")
        proof.assert_called_once_with("/v1/prepare", raw, "proof")
        ready.assert_called_once()
        self.assertTrue(store.grant("customer", "separate.1234", "lt_minutes_40", False))
        self.assertEqual(store.snapshot("customer")["balanceSeconds"], 2400)

    def test_wrong_product_is_not_consumed_and_pending_order_survives_other_purchase(self):
        other = "lt_minutes_40"
        data = purchase()
        data["productLineItem"][0]["productId"] = other
        with patch.object(play, "play", return_value=data) as api:
            with self.assertRaisesRegex(WalletError, "forbidden"):
                play.credit(self.owner, other, "separate.1234")
        self.assertEqual(api.call_count, 1)
        self.assertEqual(self.balance(), 0)
        with patch.object(play, "play", return_value=purchase("PENDING")):
            with self.assertRaisesRegex(WalletError, "pending"):
                play.credit(self.owner, self.product, self.token)
        store.prepare(self.owner, other)
        store.grant(self.owner, "separate.1234", other, False)
        self.add()
        self.assertEqual(self.balance(), 4200)
        store.void_purchase(store.digest("separate.1234"))
        self.assertEqual(self.balance(), 1800)

    def test_repeat_prepare_creates_one_slot_and_old_receipt_does_not_take_new_slot(self):
        store.prepare(self.owner, self.product)
        self.add()
        with self.assertRaisesRegex(WalletError, "forbidden"):
            store.grant(self.owner, "duplicate.1234", self.product, False)
        store.prepare(self.owner, self.product)
        self.add()
        store.grant(self.owner, "separate.1234", self.product, False)
        self.assertEqual(self.balance(), 3600)

    def test_legacy_preparation_requires_review_and_does_not_block_existing_receipts(self):
        self.add()
        account = self.db.data[(store.ACCOUNTS, self.owner)]
        account["preparedMs"] = 123
        with patch.object(play, "play", return_value=purchase()) as api:
            with self.assertRaisesRegex(WalletError, "pending"):
                play.credit(self.owner, self.product, "legacy.1234")
            self.assertEqual(api.call_count, 1)
        with self.assertRaisesRegex(WalletError, "pending"):
            store.prepare(self.owner, self.product)
        self.assertTrue(self.add())
        self.assertEqual(self.balance(), 1800)
        self.assertEqual(self.db.data[(store.ACCOUNTS, self.owner)]["preparedMs"], 123)
        self.assertNotIn((store.RECEIPTS, store.digest("legacy.1234")), self.db.data)

    def test_consume_retry_credits_only_once(self):
        with patch.object(play, "play", side_effect=[
            purchase(), WalletError("unavailable"), purchase(), WalletError("unavailable"),
            purchase(), {}, purchase()
        ]) as publisher:
            play.credit(self.owner, self.product, self.token)
            self.assertEqual(self.balance(), 1800)
            encrypted = self.db.data[(store.RETRIES, store.digest(self.token))]["tokenCiphertext"]
            self.assertNotIn(self.token.encode(), encrypted)
            play.credit(self.owner, self.product, self.token)
            self.assertEqual(self.balance(), 1800)
            self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)
            play.credit(self.owner, self.product, self.token)
            self.assertEqual(publisher.call_count, 7)
            self.assertEqual(self.balance(), 1800)
            self.assertEqual(len(store.snapshot(self.owner)["history"]), 1)

    def test_lost_consume_response_rechecks_play_without_second_post(self):
        result = purchase()
        result["productLineItem"][0]["productOfferDetails"]["consumptionState"] = CONSUMED
        with patch.object(play, "play", side_effect=[
            purchase(), WalletError("unavailable"), result
        ]) as api:
            play.credit(self.owner, self.product, self.token)
        self.assertEqual(api.call_count, 3)
        self.assertEqual(self.balance(), 1800)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)

    def test_consumption_retried_immediately_if_still_unconsumed(self):
        with patch.object(play, "play", side_effect=[
            purchase(), WalletError("unavailable"), purchase(), {}
        ]) as api:
            play.credit(self.owner, self.product, self.token)
        self.assertEqual([len(call.args) for call in api.call_args_list], [1, 2, 1, 2])
        self.assertEqual(self.balance(), 1800)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)

    def test_cancel_during_consume_revokes_only_remaining_lot(self):
        with patch.object(play, "play", side_effect=[
            purchase(), WalletError("unavailable"), purchase("CANCELLED")
        ]):
            play.credit(self.owner, self.product, self.token)
        self.assertEqual(self.balance(), 0)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)
        with self.assertRaises(WalletError):
            self.add()

    def test_void_page_error_does_not_block_time_sensitive_consumption(self):
        self.add()
        def respond(path, method="GET"):
            if path.startswith("voidedpurchases?"):
                raise WalletError("unavailable")
            return {} if method == "POST" else purchase()
        with patch.object(play, "play", side_effect=respond):
            with self.assertRaises(WalletError):
                play.reconcile()
        self.assertEqual(self.balance(), 1800)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)

    def test_bad_queue_item_and_bad_void_do_not_block_other_refunds(self):
        self.add()
        self.db.data[(store.RETRIES, "bad")] = {"tokenCiphertext": b"invalid"}
        def respond(path, method="GET"):
            if path.startswith("voidedpurchases?"):
                return {"voidedPurchases": [{}, {"purchaseToken": self.token}]}
            raise WalletError("unavailable")
        with patch.object(play, "play", side_effect=respond):
            with self.assertRaises(WalletError):
                play.reconcile()
        self.assertEqual(self.balance(), 0)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)
        self.assertIn((store.RETRIES, "bad"), self.db.data)

    def test_reject_unknown_consumed_and_cross_account_replay(self):
        with self.assertRaises(WalletError):
            store.grant(self.owner, self.token, self.product, True)
        self.add()
        store.prepare("other", self.product)
        with self.assertRaises(WalletError):
            store.grant("other", self.token, self.product, False)
        self.assertEqual(store.snapshot("other")["balanceSeconds"], 0)

    def test_refund_before_notification_blocks_late_grant(self):
        store.void_purchase(store.digest(self.token))
        with self.assertRaises(WalletError):
            self.add()
        self.assertEqual(self.balance(), 0)

    def test_redeem_once_exclusive_and_refund_unspent(self):
        self.add()
        ticket = store.issue(self.owner)["ticket"]
        stream = store.redeem(ticket)
        with self.assertRaises(WalletError):
            store.issue(self.owner)
        self.assertEqual(stream.reserve(), BLOCK)
        stream.settle(BLOCK)
        stream.close()
        with self.assertRaises(WalletError):
            store.redeem(ticket)
        self.assertEqual(self.balance(), 1790)
        new = "separate.1234"
        store.prepare(self.owner, self.product)
        store.grant(self.owner, new, self.product, False)
        key = store.digest(self.token)
        store.void_purchase(key)
        store.void_purchase(key)
        self.assertEqual(self.balance(), 1800)
        self.assertEqual(store.snapshot(self.owner)["history"][0]["seconds"], -1790)

    def test_deletion_request_disables_checkout_and_old_ticket(self):
        self.add()
        ticket = store.issue(self.owner)["ticket"]
        self.assertTrue(store.deletion(self.owner, "fixture")["deletionRequested"])
        self.assertTrue(store.deletion(self.owner, "fixture")["deletionRequested"])
        with self.assertRaises(WalletError):
            store.prepare(self.owner, self.product)
        with self.assertRaises(WalletError):
            store.redeem(ticket)

    def test_late_approval_after_deletion_creates_no_entitlement_or_consumption(self):
        store.deletion(self.owner, "fixture")
        with patch.object(play, "play", return_value=purchase()) as api:
            with self.assertRaisesRegex(WalletError, "forbidden"):
                play.credit(self.owner, self.product, self.token)
        self.assertEqual(api.call_count, 1)
        self.assertEqual(self.balance(), 0)
        for collection in (store.RECEIPTS, store.RETRIES):
            self.assertNotIn((collection, store.digest(self.token)), self.db.data)

    def test_deletion_does_not_duplicate_or_strand_a_previously_granted_receipt(self):
        self.add()
        store.deletion(self.owner, "fixture")
        with patch.object(play, "play", side_effect=[purchase(), {}]):
            play.credit(self.owner, self.product, self.token)
        self.assertEqual(self.balance(), 1800)
        self.assertNotIn((store.RETRIES, store.digest(self.token)), self.db.data)
        self.assertEqual(len(store.snapshot(self.owner)["history"]), 1)

    def test_tickets_expire_even_before_ttl_cleanup(self):
        self.add()
        with patch.object(store, "now_ms", return_value=0):
            ticket = store.issue(self.owner)["ticket"]
        with self.assertRaises(WalletError):
            store.redeem(ticket)

    def test_denied_by_default_and_no_write_on_missing_proof(self):
        self.enterContext(patch.object(wallet, "authenticate", return_value="uid"))
        self.enterContext(patch.object(store, "account_id", return_value=self.owner))
        body = b'{"productId":"lt_minutes_30"}'
        with patch.dict(os.environ, {"LIVE_TESTER_UIDS": ""}):
            with self.assertRaisesRegex(WalletError, "forbidden"):
                wallet.dispatch("/v1/prepare", body, "", "")
        with patch.dict(os.environ, {"LIVE_TESTER_UIDS": "uid"}):
            with self.assertRaisesRegex(WalletError, "forbidden"):
                wallet.dispatch("/v1/prepare", body, "", "")
            with self.assertRaises(WalletError):
                wallet.dispatch("/v1/credit", b'{"productId":"a","productId":"b"}', "", "")
        self.assertEqual(self.balance(), 0)
