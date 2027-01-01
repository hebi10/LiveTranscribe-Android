"""No actual Firebase project, service account or Play purchase is used."""
import json
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

import free_relay
import paid_relay
import time_backend


PRODUCTION = {
    "TIME_FIREBASE_PROJECT_ID": "hebi-baro-translate-7e53",
    "TIME_FIRESTORE_DATABASE": "baro-production",
    "TIME_METERING_ENABLED": "true",
    "TIME_TEST_PURCHASES": "false",
    "TIME_SALES_ENABLED": "false",
    "TIME_TRIAL_KEY": "x"*32,
}


class ServerGateTest(unittest.TestCase):
    def test_both_firestore_databases_are_server_only(self):
        root = Path(__file__).parent
        targets = json.loads((root / "firebase.json").read_text(encoding="utf-8"))["firestore"]
        self.assertIsInstance(targets, list)
        self.assertCountEqual(targets, [
            {"database": database, "rules": "firestore.rules"}
            for database in ("(default)", time_backend.PRODUCTION_DATABASE)
        ])
        rules = (root / "firestore.rules").read_text(encoding="utf-8")
        self.assertIn("match /{document=**}", rules)
        self.assertEqual([line.strip() for line in rules.splitlines() if line.strip().startswith("allow ")],
                         ["allow read, write: if false;"])

    def test_invalid_config_or_missing_trial_key_never_falls_back_to_free(self):
        for env in ({"TIME_METERING_ENABLED": "True"}, {"TIME_METERING_ENABLED": "true"},
                    {"TIME_SALES_ENABLED": "true"}):
            with self.subTest(env=env), patch("os.environ", env):
                with self.assertRaises(RuntimeError):
                    free_relay.create_app()

    def test_default_server_has_no_wallet_or_authorization_to_sell(self):
        with patch("os.environ", {}):
            app = free_relay.create_app()
            self.assertFalse(any("/v1/account/" in str(route.resource) for route in app.router.routes()))

    def test_production_configuration_needs_admin_and_uses_checked_tokens(self):
        with patch("os.environ", PRODUCTION.copy()):
            with patch("firebase_admin.initialize_app") as init, patch("firebase_admin.firestore.client") as client:
                service = free_relay.wallet_from_environment()
            client.assert_called_once_with(init.return_value, database_id="baro-production")
            self.assertFalse(service.test)
            self.assertFalse(service.sales)
            with patch("firebase_admin.auth.verify_id_token", return_value={}) as verify:
                service.verify("fixture")
                self.assertTrue(verify.call_args.kwargs.get("check_revoked"))

    def test_live_ledger_never_falls_back_to_qa_or_unmetered_mode(self):
        for override in ({"TIME_FIRESTORE_DATABASE": "(default)"}, {"TIME_FIRESTORE_DATABASE": "other-db"},
                         {"TIME_FIREBASE_PROJECT_ID": "example-app"}, {"TIME_TEST_PURCHASES": "true"},
                         {"TIME_QA_TRANSLATION_ENABLED": "false"}, {"TIME_QA_EMAIL_SHA256": ""},
                         {"TIME_METERING_ENABLED": "false"}, {"FIRESTORE_EMULATOR_HOST": "localhost"},
                         {"FIREBASE_AUTH_EMULATOR_HOST": "localhost"}, {"TIME_SALES_ENABLED": "TRUE"},
                         *({name: None} for name in PRODUCTION)):
            env = {k: v for k, v in {**PRODUCTION, **override}.items() if v is not None}
            with self.subTest(field=list(override)), patch("os.environ", env), \
                    patch("firebase_admin.initialize_app") as init, patch("firebase_admin.firestore.client"):
                with self.assertRaises(RuntimeError):
                    free_relay.wallet_from_environment()
                init.assert_not_called()

    def test_existing_qa_configuration_stays_on_default_database(self):
        env = {**PRODUCTION, "TIME_TEST_PURCHASES": "true", "TIME_QA_EMAIL_SHA256": "a"*64}
        del env["TIME_FIRESTORE_DATABASE"]
        with patch("os.environ", env), patch("firebase_admin.initialize_app") as init, \
                patch("firebase_admin.firestore.client") as client:
            wallet = free_relay.wallet_from_environment()
            self.assertTrue(wallet.test)
            client.assert_called_once_with(init.return_value)

    def test_paid_service_requires_operator_key_and_explicit_live_configuration(self):
        valid = {**PRODUCTION, "TIME_SALES_ENABLED": "true", "OPENAI_API_KEY": "fixture"}
        qa = {**valid, "TIME_TEST_PURCHASES": "true"}
        del qa["TIME_FIRESTORE_DATABASE"]
        for env in ({}, PRODUCTION, qa, {**valid, "OPENAI_API_KEY": " "},
                    {**valid, "TIME_QA_EMAIL_SHA256": "a"*64}):
            with patch("os.environ", env), patch("firebase_admin.initialize_app") as init, \
                    patch("firebase_admin.firestore.client"):
                with self.assertRaises(RuntimeError):
                    paid_relay.create_app()
                init.assert_not_called()
        with patch("os.environ", valid), patch("firebase_admin.initialize_app") as init, \
                patch("firebase_admin.firestore.client") as client:
            app = paid_relay.create_app()
            routes = {route.resource.canonical for route in app.router.routes()}
            self.assertIn("/v1/account/purchase", routes)
            self.assertIn("/v1/account/delete", routes)
            client.assert_called_once_with(init.return_value, database_id="baro-production")

    def test_private_reconciliation_uses_live_database_without_translation_key(self):
        qa = {**PRODUCTION, "TIME_TEST_PURCHASES": "true"}
        del qa["TIME_FIRESTORE_DATABASE"]
        for env, exit_code in ((PRODUCTION, 0), (qa, 1), ({}, 1)):
            with (self.subTest(expected=exit_code), patch("os.environ", env.copy()),
                  patch("logging.disable"), patch("firebase_admin.initialize_app") as init,
                  patch("firebase_admin.firestore.client") as client,
                  patch("time_wallet.Wallet.reconcile", return_value=True) as reconcile):
                with self.assertRaises(SystemExit) as result:
                    runpy.run_path(time_backend.__file__, run_name="__main__")
                self.assertEqual(exit_code, result.exception.code)
                if exit_code:
                    init.assert_not_called()
                    reconcile.assert_not_called()
                else:
                    client.assert_called_once_with(init.return_value, database_id="baro-production")
                    reconcile.assert_called_once_with()
