"""Firebase identity checks with a mocked Admin client and no external accounts."""
import os
import unittest
from unittest.mock import patch

import wallet
import wallet_store as store
from wallet_ledger import WalletError


class WalletAuthentication(unittest.TestCase):
    def setUp(self):
        self.app = object()
        self.enterContext(patch.object(store, "backend", return_value=(self.app, None, None)))
        self.enterContext(patch.dict(os.environ, {"LIVE_ACCOUNT_SECRET": "x" * 32}))
        self.verify = self.enterContext(patch.object(wallet.auth, "verify_id_token"))
        self.snapshot = self.enterContext(patch.object(store, "snapshot"))

    def read(self, header="Bearer fixture"):
        return wallet.dispatch("/v1/wallet", b"", header, "")

    def test_verified_uid_alone_selects_the_wallet_after_account_switch(self):
        for uid in ("first", "second", "first"):
            self.verify.return_value = {
                "uid": uid, "email": "same@example.invalid",
                "firebase": {"sign_in_provider": "google.com"},
            }
            self.read()
            self.verify.assert_called_with("fixture", app=self.app, check_revoked=True)
            self.snapshot.assert_called_with(store.account_id(uid))
        self.assertNotEqual(store.account_id("first"), store.account_id("second"))

    def test_missing_bearer_or_malformed_identity_cannot_read_a_balance(self):
        for header in ("", "Bearer ", "Bearer two parts", "Basic fixture", "Bearer " + "a" * 8192):
            with self.subTest(header=header[:12]), self.assertRaisesRegex(WalletError, "auth"):
                self.read(header)
        self.verify.assert_not_called()
        for claims in ({}, {"uid": "a", "firebase": None},
                       {"uid": "a", "firebase": {"sign_in_provider": "password"}},
                       {"uid": "", "firebase": {"sign_in_provider": "google.com"}}):
            self.verify.return_value = claims
            with self.assertRaisesRegex(WalletError, "auth"):
                self.read()
        self.snapshot.assert_not_called()

    def test_expired_revoked_or_disabled_accounts_cannot_read_a_balance(self):
        for error in (wallet.auth.ExpiredIdTokenError("expired", ValueError()),
                      wallet.auth.RevokedIdTokenError("revoked"),
                      wallet.auth.UserDisabledError("disabled"),
                      wallet.auth.UserNotFoundError("deleted")):
            self.verify.side_effect = error
            with self.subTest(error=type(error).__name__), self.assertRaisesRegex(WalletError, "auth"):
                self.read()
        self.snapshot.assert_not_called()
