"""Android Publisher transport and a separate, idempotent recovery job for test purchases."""
from urllib.parse import quote, urlencode
from urllib.request import Request

from billing_gateway import OPENER
from billing_verify import GOOGLE, PACKAGE, access_token, read_bounded_json
from wallet_ledger import WalletError, verify_purchase
import wallet_store as store

BASE = f"{GOOGLE}{PACKAGE}/purchases/"


def play(path, method="GET"):
    try:
        req = Request(BASE + path, method=method, headers={
            "Authorization": "Bearer " + access_token(), "Accept": "application/json",
        })
        with OPENER.open(req, timeout=8) as response:
            if method == "POST":
                return {}
            return read_bounded_json(response, 1_000_000)
    except Exception:
        # Publisher exceptions can include the purchase token in the URL.
        raise WalletError("unavailable") from None


def ready():
    # Check test service-account access before the checkout sheet is opened.
    play("voidedpurchases?maxResults=1")


def _consume(key: str, product: str, safe: str, consumed: bool):
    if not consumed:
        play(f"products/{product}/tokens/{safe}:consume", "POST")
    store.finish_consumption(key)


def _retry_consumption(key: str, token: str):
    """Only recover a verified grant. Never create an entitlement from a queue item."""
    receipt = store.doc(store.RECEIPTS, key).get().to_dict()
    if not receipt or receipt["refunded"] or receipt["consumed"]:
        return
    safe = quote(token, safe="")
    data = play(f"productsv2/tokens/{safe}")
    if data.get("purchaseStateContext", {}).get("purchaseState") == "CANCELLED":
        # This exact token is already linked to the verified original receipt.
        store.void_purchase(key)
        return
    consumed = verify_purchase(data, receipt["owner"], receipt["product"])
    _consume(key, receipt["product"], safe, consumed)


def credit(owner: str, product: str, token: str):
    safe = quote(token, safe="")
    data = play(f"productsv2/tokens/{safe}")
    consumed = verify_purchase(data, owner, product)
    if not store.grant(owner, token, product, consumed):
        return
    key = store.digest(token)
    try:
        _consume(key, product, safe, consumed)
    except WalletError:
        # Test purchases have a three-minute acknowledgment window. A lost
        # response might have succeeded: recheck once before another POST.
        try:
            _retry_consumption(key, token)
        except WalletError:
            # The encrypted retry record was persisted atomically with the credit.
            return


def _retry_queue():
    _, db, cipher = store.backend()
    errors = 0
    for row in db.collection(store.RETRIES).stream():
        try:
            token = cipher.decrypt(row.to_dict()["tokenCiphertext"]).decode()
            if store.digest(token) != row.id:
                raise WalletError("forbidden")
            _retry_consumption(row.id, token)
            if store.doc(store.RETRIES, row.id).get().exists:
                errors += 1
        except Exception:
            errors += 1
    return errors


def _apply_voids():
    errors = 0
    cursor = ""
    while True:
        query = {"token": cursor} if cursor else {"maxResults": 500}
        page = play("voidedpurchases?" + urlencode(query))
        for entry in page.get("voidedPurchases", []):
            try:
                store.void_purchase(store.digest(entry["purchaseToken"]))
            except Exception:
                errors += 1
        cursor = page.get("tokenPagination", {}).get("nextPageToken")
        if not cursor:
            return errors


def reconcile():
    """Prioritize consumption. A failing source must not suppress the other job."""
    errors = 0
    for task in (_retry_queue, _apply_voids):
        try:
            errors += task()
        except Exception:
            errors += 1
    if errors:
        raise WalletError("unavailable")


if __name__ == "__main__":
    try:
        reconcile()
    except Exception:
        raise SystemExit("Wallet recovery needs attention") from None
