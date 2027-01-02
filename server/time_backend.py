"""Server-only Google adapters. Import the Admin SDK only in the metered process."""
from datetime import datetime
import logging
import os
import re
from time import time_ns
from urllib.parse import quote

from free_protocol import parse
from time_wallet import PENDING, Wallet, WalletError

PLAY = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.hebi.livetranslate/purchases/"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"


class Documents:
    def __init__(self, db, transaction):
        self.db, self.transaction = db, transaction

    def get(self, collection, key):
        document = self.db.collection(collection).document(key)
        return document.get(transaction=self.transaction, timeout=5).to_dict()

    def set(self, collection, key, value):
        self.transaction.set(self.db.collection(collection).document(key), value)

    def delete(self, collection, key):
        self.transaction.delete(self.db.collection(collection).document(key))


class FirestoreLedger:
    def __init__(self, db):
        self.db = db

    def run(self, operation):
        from firebase_admin import firestore

        @firestore.transactional
        def run(transaction):
            return operation(Documents(self.db, transaction))
        return run(self.db.transaction())

    def pending(self, collection=PENDING):
        for snapshot in self.db.collection(collection).stream():
            yield snapshot.to_dict()


class Publisher:
    @staticmethod
    def _request(method, path, params=None):
        import google.auth
        from google.auth.transport.requests import AuthorizedSession

        credentials, _ = google.auth.default(scopes=[SCOPE])
        with AuthorizedSession(credentials) as session:
            session.trust_env = False
            with session.request(method, PLAY + path, params=params, timeout=(4, 8), stream=True,
                                 headers={"Accept-Encoding": "identity"}, allow_redirects=False) as response:
                if response.status_code in (404, 410):
                    raise WalletError(403)
                if method == "POST" and response.status_code in (200, 204):
                    return
                if response.status_code != 200 or response.headers.get("Content-Encoding", "identity") != "identity":
                    raise WalletError(503)
                raw = response.raw.read(200_001)
                if len(raw) > 200_000:
                    raise WalletError(503)
                return parse(raw.decode("utf-8"))

    def purchase(self, token):
        return self._request("GET", "productsv2/tokens/" + quote(token, safe=""))

    def consume(self, product, token):
        self._request("POST", "products/" + product + "/tokens/" + quote(token, safe="") + ":consume")

    def refunds(self):
        # Re-read the Play void window on every job. All reversals are idempotent.
        params = {"type": 0, "maxResults": 100}
        while True:
            result = self._request("GET", "voidedpurchases", params)
            for purchase in result.get("voidedPurchases", []):
                yield purchase["purchaseToken"]
            page = result.get("tokenPagination", {}).get("nextPageToken")
            if not page:
                return
            params = {"token": page}


def flag(name):
    value = os.getenv(name, "false")
    if value not in ("true", "false"):
        raise RuntimeError("Invalid wallet feature flag")
    return value == "true"


PRODUCTION_DATABASE = "baro-production"


def require_production():
    """Prevent a misconfigured paid process or scheduled job from opening the QA ledger."""
    if (os.getenv("TIME_FIREBASE_PROJECT_ID") != "hebi-baro-translate-7e53"
            or os.getenv("TIME_FIRESTORE_DATABASE") != PRODUCTION_DATABASE
            or os.getenv("TIME_METERING_ENABLED") != "true"
            or os.getenv("TIME_TEST_PURCHASES") != "false"
            or os.getenv("TIME_SALES_ENABLED") not in ("true", "false")
            or any(name.startswith("TIME_QA_") for name in os.environ)):
        raise RuntimeError("Invalid production wallet configuration")


def wallet_from_environment():
    sales = flag("TIME_SALES_ENABLED")
    test = flag("TIME_TEST_PURCHASES")
    review_hash = os.getenv("TIME_REVIEW_CODE_SHA256")
    if review_hash is not None and (test or not re.fullmatch(r"[a-f0-9]{64}", review_hash)):
        raise RuntimeError("Invalid review account configuration")
    if not flag("TIME_METERING_ENABLED"):
        if sales or test or review_hash is not None or "TIME_FIRESTORE_DATABASE" in os.environ:
            raise RuntimeError("A metered relay is required")
        return None
    if test:
        if os.getenv("TIME_FIRESTORE_DATABASE", "(default)") != "(default)":
            raise RuntimeError("QA requires the default ledger")
    else:
        require_production()
    cutoff_ms = None
    cutoff = os.getenv("TIME_SALES_CUTOFF", "")
    if cutoff:
        try:
            if not cutoff.endswith("Z"):
                raise ValueError
            cutoff_ms = int(datetime.fromisoformat(cutoff).timestamp() * 1000)
            if cutoff_ms > time_ns() // 1_000_000:
                raise ValueError
        except ValueError:
            raise RuntimeError("Invalid sales cutoff") from None
    project = os.getenv("TIME_FIREBASE_PROJECT_ID", "")
    secret = os.getenv("TIME_TRIAL_KEY", "")
    if (not re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]", project)
            or not re.fullmatch(r"[!-~]{32,512}", secret)
            or os.getenv("FIREBASE_AUTH_EMULATOR_HOST") or os.getenv("FIRESTORE_EMULATOR_HOST")):
        raise RuntimeError("Metering configuration missing or invalid")

    import firebase_admin
    from firebase_admin import auth, firestore

    app = firebase_admin.initialize_app(options={"projectId": project, "httpTimeout": 5})

    def verify(token):
        try:
            return auth.verify_id_token(token, app=app, check_revoked=True)
        except (auth.InvalidIdTokenError, auth.UserDisabledError, auth.UserNotFoundError, ValueError):
            raise WalletError(401) from None

    def delete_user(uid):
        try:
            auth.delete_user(uid, app=app)
        except auth.UserNotFoundError:
            pass

    def auth_exists(uid):
        try:
            auth.get_user(uid, app=app)
            return True
        except auth.UserNotFoundError:
            return False

    # Reconciliation streams pending work across a database, not just one account.
    db = firestore.client(app) if test else firestore.client(app, database_id=PRODUCTION_DATABASE)
    return Wallet(FirestoreLedger(db), Publisher(), verify, delete_user, auth_exists,
                  sales=sales, trial_key=secret.encode("ascii"), test=test, cutoff_ms=cutoff_ms,
                  review_code_sha256=review_hash)


if __name__ == "__main__":
    # Separate, private scheduled command. Only a nonzero exit code is reported.
    logging.disable(logging.CRITICAL)
    try:
        require_production()
        success = wallet_from_environment().reconcile()
    except Exception:
        success = False
    raise SystemExit(0 if success else 1)
