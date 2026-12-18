"""No Firebase credentials, network, device or Play purchase required."""
import unittest
from copy import deepcopy

from wallet_ledger import (
    RATE, BLOCK, LEASE_MS, Account, WalletError, verify_purchase, CATALOG,
    CONSUMED, UNCONSUMED, integrity_hash,
)


def purchase(state="PURCHASED"):
    return {
        "productLineItem": [{"productId": "lt_minutes_30", "productOfferDetails": {
            "quantity": 1, "refundableQuantity": 1, "consumptionState": UNCONSUMED,
        }}],
        "obfuscatedExternalAccountId": "tester",
        "purchaseStateContext": {"purchaseState": state},
        "testPurchaseContext": {},
    }


class PurchaseTests(unittest.TestCase):
    def test_sixteen_fixed_packages(self):
        self.assertEqual(CATALOG, {f"lt_minutes_{n}": 60 * n for n in range(30, 181, 10)})

    def test_verification_uses_play_and_not_client_quantity(self):
        def check(data):
            return verify_purchase(data, "tester", "lt_minutes_30")
        self.assertFalse(check(purchase()))
        used = purchase()
        used["productLineItem"][0]["productOfferDetails"]["consumptionState"] = CONSUMED
        self.assertTrue(check(used))
        for patch in ({"quantity": 2}, {"quantity": True}, {"refundableQuantity": 0},
                      {"consumptionState": None}):
            data = purchase()
            data["productLineItem"][0]["productOfferDetails"].update(patch)
            with self.assertRaises(WalletError):
                check(data)
        for state in ("PENDING", "CANCELLED", ""):
            with self.assertRaises(WalletError):
                check(purchase(state))
        for key in purchase():
            data = purchase()
            del data[key]
            with self.assertRaises(WalletError):
                check(data)
        with self.assertRaises(WalletError):
            verify_purchase(purchase(), "another", "lt_minutes_30")
        with self.assertRaises(WalletError):
            verify_purchase(purchase(), "tester", "lt_minutes_40")
        with self.assertRaises(WalletError):
            verify_purchase(purchase(), "tester", "lt_minutes_10")

    def test_integrity_binds_path_and_bytes(self):
        credit = integrity_hash("/v1/credit", b"{}")
        self.assertNotEqual(credit, integrity_hash("/v1/ticket", b"{}"))
        self.assertNotEqual(credit, integrity_hash("/v1/credit", b"{ }"))


class AccountTests(unittest.TestCase):
    def setUp(self):
        self.wallet = Account({}, 10)
        self.wallet.credit("first", "lt_minutes_30")
        self.wallet.start("session")

    def use(self, samples):
        available = self.wallet.reserve("session")
        self.assertGreaterEqual(available, samples)
        self.wallet.settle("session", samples)

    def test_first_charge_pause_recharge_and_nonrounded_frames(self):
        for _ in range(75):
            self.use(BLOCK)
        self.wallet.close("session")
        self.assertEqual(self.wallet.remaining, 1050 * RATE)
        self.wallet.credit("second", "lt_minutes_40")
        self.assertEqual(self.wallet.remaining, 3450 * RATE)
        self.wallet.start("session")
        self.use(1)
        self.use(RATE - 1)
        self.assertEqual(self.wallet.remaining, 3449 * RATE)

    def test_exclusivity_settle_only_reserved_and_no_repeat(self):
        with self.assertRaises(WalletError):
            self.wallet.start("other")
        self.assertEqual(self.wallet.reserve("session"), BLOCK)
        with self.assertRaises(WalletError):
            self.wallet.reserve("session")
        for invalid in (-1, 0.1, True, BLOCK + 1):
            with self.assertRaises(WalletError):
                self.wallet.settle("session", invalid)
        self.wallet.settle("session", 0)
        with self.assertRaises(WalletError):
            self.wallet.settle("session", BLOCK)
        self.assertEqual(self.wallet.remaining, 1800 * RATE)

    def test_refund_only_unused_lot_once(self):
        for _ in range(60):
            self.use(BLOCK)
        self.wallet.credit("second", "lt_minutes_40")
        self.assertEqual(self.wallet.refund("first"), 1200 * RATE)
        self.assertEqual(self.wallet.refund("first"), 0)
        self.assertEqual(self.wallet.remaining, 2400 * RATE)
        with self.assertRaises(WalletError):
            self.wallet.reserve("session")

    def test_expired_ack_is_rejected_and_no_held_debit(self):
        self.use(123)
        self.wallet.reserve("session")
        after = Account(deepcopy(self.wallet.data), 10 + LEASE_MS)
        after.start("other")
        with self.assertRaises(WalletError):
            after.settle("session", BLOCK)
        after.close("session")
        self.assertEqual(after.remaining, 1800 * RATE - 123)
        self.assertEqual(after.reserve("other"), BLOCK)

    def test_fractional_last_second_can_still_be_started(self):
        for _ in range(179):
            self.use(BLOCK)
        self.use(BLOCK - 1)
        self.wallet.close("session")
        self.assertEqual(self.wallet.snapshot("tester")["balanceSeconds"], 1)
        self.wallet.start("next")
        self.assertEqual(self.wallet.reserve("next"), 1)
        self.wallet.settle("next", 1)
        self.assertEqual(self.wallet.snapshot("tester")["balanceSeconds"], 0)

    def test_last_sample_and_empty_wallet(self):
        for _ in range(179):
            self.use(BLOCK)
        self.use(BLOCK - 1)
        self.assertEqual(self.wallet.reserve("session"), 1)
        self.wallet.settle("session", 1)
        self.assertEqual(self.wallet.reserve("session"), 0)
        self.assertEqual(self.wallet.remaining, 0)

    def test_fifo_across_purchases(self):
        for _ in range(179):
            self.use(BLOCK)
        self.use(BLOCK // 2)
        self.wallet.credit("next", "lt_minutes_30")
        self.use(BLOCK)
        self.assertEqual(self.wallet.refund("first"), 0)
        self.assertEqual(self.wallet.refund("next"), 1800 * RATE - BLOCK // 2)
        self.assertEqual(self.wallet.remaining, 0)
