"""Firestore Native backing for the isolated LiveTranscribe license-test wallet."""
from datetime import datetime, timezone
from functools import lru_cache
from hashlib import sha256
import hmac
import os
import secrets
from threading import Lock
import time

from cryptography.fernet import Fernet
import firebase_admin
from firebase_admin import firestore

from wallet_ledger import Account, CATALOG, WalletError

ACCOUNTS = "liveTestWallets"
RECEIPTS = "liveTestPurchases"
TICKETS = "liveTestTickets"
RETRIES = "liveTestConsumption"
TICKET_MS = 60_000
_APP_NAME = "lt-test-wallet"
_APP_LOCK = Lock()


def now_ms():
    return time.time_ns() // 1_000_000


def digest(value: str):
    return sha256(value.encode()).hexdigest()


@lru_cache(maxsize=1)
def backend():
    if os.getenv("LIVE_WALLET_MODE") != "test":
        raise WalletError("unavailable")
    project = os.environ["LIVE_FIREBASE_PROJECT"]
    database = os.environ["LIVE_FIRESTORE_DATABASE"]
    if not project or not database or len(os.environ["LIVE_ACCOUNT_SECRET"]) < 32:
        raise WalletError("unavailable")
    cipher = Fernet(os.environ["LIVE_TOKEN_KEY"].encode("ascii"))
    # Concurrent cache misses can enter here together. A failed Firestore
    # initialization can also leave the named Firebase app registered.
    with _APP_LOCK:
        try:
            app = firebase_admin.get_app(_APP_NAME)
        except ValueError:
            app = firebase_admin.initialize_app(options={"projectId": project}, name=_APP_NAME)
        if app.project_id != project:
            raise WalletError("unavailable")
        return app, firestore.client(app=app, database_id=database), cipher


def account_id(uid: str):
    return hmac.new(os.environ["LIVE_ACCOUNT_SECRET"].encode(), uid.encode(), "sha256").hexdigest()


def doc(group, key):
    return backend()[1].collection(group).document(key)


def transact(callback):
    return firestore.transactional(callback)(backend()[1].transaction())


def change(owner: str, callback):
    ref = doc(ACCOUNTS, owner)

    def write(tx):
        account = Account(ref.get(transaction=tx).to_dict() or {}, now_ms())
        result = callback(account, tx)
        tx.set(ref, account.data)
        return result
    return transact(write)


def snapshot(owner: str):
    data = doc(ACCOUNTS, owner).get().to_dict() or {}
    return Account(data, now_ms()).snapshot(owner)


def _preparations(account):
    # The old timestamp has no SKU. Keep it for review instead of matching
    # the next order or discarding an outstanding, already paid purchase.
    if "preparedMs" in account.data:
        raise WalletError("pending")
    return account.data.setdefault("preparedByProduct", {})


def prepare(owner: str, product: str):
    if product not in CATALOG:
        raise WalletError("bad_request")

    def mark(account, tx):
        account.require_active()
        prepared = _preparations(account)
        if len(account.lots) >= 2000:
            raise WalletError("busy")
        # One slot per SKU. Cancelled sheets and duplicate requests cannot
        # accumulate authorizations. Other pending products stay independent.
        prepared.setdefault(product, account.now)
        return account.snapshot(owner)
    return change(owner, mark)


def deletion(owner: str, uid: str):
    def mark(account, tx):
        if "deletionMs" not in account.data:
            account.request_deletion()
            # Only the restricted deletion queue needs a recoverable user identifier.
            tx.create(doc("liveTestDeletionRequests", owner), {
                "uidCiphertext": backend()[2].encrypt(uid.encode()), "requestedMs": account.now
            })
        return account.snapshot(owner)
    return change(owner, mark)


def grant(owner: str, token: str, product: str, consumed: bool) -> bool:
    """Create one global receipt. Return whether Play consumption is still outstanding."""
    key = digest(token)
    receipt = doc(RECEIPTS, key)

    def write(account, tx):
        row = receipt.get(transaction=tx).to_dict()
        if row is not None:
            if row.get("refunded") or row.get("owner") != owner or row.get("product") != product:
                raise WalletError("forbidden")
            return not row["consumed"]
        # A delayed purchase may complete after a deletion request. Check in
        # this transaction, without stranding existing consumption retries.
        account.require_active()
        if consumed or product not in CATALOG:
            raise WalletError("forbidden")
        prepared = _preparations(account)
        if product not in prepared:
            raise WalletError("forbidden")
        prepared_ms = prepared.pop(product)
        account.credit(key, product)
        tx.create(receipt, {
            "owner": owner, "product": product, "creditedMs": account.now,
            "preparedMs": prepared_ms,
            "consumed": False, "refunded": False,
        })
        # Keep raw tokens out of the ledger; no external call inside retryable transactions.
        tx.create(doc(RETRIES, key), {
            "tokenCiphertext": backend()[2].encrypt(token.encode()), "createdMs": account.now
        })
        return True

    return change(owner, write)


def finish_consumption(key):
    receipt = doc(RECEIPTS, key)

    def write(tx):
        row = receipt.get(transaction=tx).to_dict()
        if row and not row.get("refunded") and not row["consumed"]:
            tx.update(receipt, {"consumed": True})
            tx.delete(doc(RETRIES, key))

    transact(write)


def void_purchase(key):
    receipt = doc(RECEIPTS, key)

    def write(tx):
        row = receipt.get(transaction=tx).to_dict()
        if row is None:
            # A void event can race verification of a new purchase.
            tx.create(receipt, {"refunded": True, "refundedMs": now_ms()})
            return
        if row["refunded"]:
            return
        ref = doc(ACCOUNTS, row["owner"])
        account = Account(ref.get(transaction=tx).to_dict() or {}, now_ms())
        revoked = account.refund(key)
        tx.set(ref, account.data)
        tx.update(receipt, {"refunded": True, "refundedMs": account.now, "revokedSamples": revoked})
        tx.delete(doc(RETRIES, key))

    transact(write)


def issue(owner):
    ticket = secrets.token_urlsafe(32)

    def write(account, tx):
        account.can_stream()
        expires = account.now + TICKET_MS
        tx.create(doc(TICKETS, digest(ticket)), {
            "owner": owner, "until": expires,
            "expiresAt": datetime.fromtimestamp(expires / 1000, timezone.utc),
        })

    change(owner, write)
    return {"ticket": ticket}


class Session:
    """Synchronous server-side API. Each stream awaits each operation before the next."""
    def __init__(self, owner: str, session_id: str, remaining: int):
        self.account_id = owner
        self.session_id = session_id
        self.remaining_samples = remaining

    def reserve(self) -> int:
        def write(account, tx):
            return account.reserve(self.session_id), account.remaining
        amount, self.remaining_samples = change(self.account_id, write)
        return amount

    def settle(self, used_samples: int) -> int:
        def write(account, tx):
            account.settle(self.session_id, used_samples)
            return account.remaining
        self.remaining_samples = change(self.account_id, write)
        return self.remaining_samples

    def close(self):
        change(self.account_id, lambda account, tx: account.close(self.session_id))


def redeem(ticket: str) -> Session:
    if not isinstance(ticket, str) or len(ticket) != 43:
        raise WalletError("auth")
    ref = doc(TICKETS, digest(ticket))
    session_id = secrets.token_hex(16)

    def write(tx):
        info = ref.get(transaction=tx).to_dict()
        if not info or info["until"] <= now_ms():
            raise WalletError("auth")
        owner = info["owner"]
        wallet = doc(ACCOUNTS, owner)
        account = Account(wallet.get(transaction=tx).to_dict() or {}, now_ms())
        account.start(session_id)
        tx.set(wallet, account.data)
        tx.delete(ref)
        return Session(owner, session_id, account.remaining)

    try:
        return transact(write)
    except WalletError:
        raise
    except Exception:
        raise WalletError("unavailable") from None
