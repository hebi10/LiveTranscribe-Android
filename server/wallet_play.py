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


def credit(owner: str, product: str, token: str):
    safe = quote(token, safe="")
    data = play(f"productsv2/tokens/{safe}")
    consumed = verify_purchase(data, owner, product)
    if not store.grant(owner, token, product, consumed):
        return
    if not consumed:
        try:
            play(f"products/{product}/tokens/{safe}:consume", "POST")
        except WalletError:
            # The wallet was credited. The private retry job rechecks Play before consuming.
            return
    store.finish_consumption(store.digest(token))


def reconcile():
    """Run as a private scheduled job, never as a client-callable HTTP handler."""
    _, db, cipher = store.backend()
    cursor = ""
    while True:
        query = {"token": cursor} if cursor else {"maxResults": 500}
        page = play("voidedpurchases?" + urlencode(query))
        for entry in page.get("voidedPurchases", []):
            store.void_purchase(store.digest(entry["purchaseToken"]))
        cursor = page.get("tokenPagination", {}).get("nextPageToken")
        if not cursor:
            break
    errors = 0
    for row in db.collection(store.RETRIES).stream():
        try:
            token = cipher.decrypt(row.to_dict()["tokenCiphertext"]).decode()
            if store.digest(token) != row.id:
                raise WalletError("forbidden")
            receipt = store.doc(store.RECEIPTS, row.id).get().to_dict()
            if not receipt["refunded"]:
                credit(receipt["owner"], receipt["product"], token)
            if store.doc(store.RETRIES, row.id).get().exists:
                errors += 1
        except Exception:
            errors += 1
    if errors:
        raise WalletError("unavailable")


if __name__ == "__main__":
    try:
        reconcile()
    except Exception:
        raise SystemExit("Wallet recovery needs attention") from None
