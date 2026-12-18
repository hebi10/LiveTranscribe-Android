"""LIVE-005 time wallet. All state transitions run inside a per-account transaction."""
from hashlib import sha256

RATE = 16000  # authoritative input sample clock, before resampling
BLOCK = RATE * 10
LEASE_MS = 35_000
CATALOG = {f"lt_minutes_{n}": 60 * n for n in range(30, 181, 10)}
CONSUMED = "CONSUMPTION_STATE_CONSUMED"
UNCONSUMED = "CONSUMPTION_STATE_YET_TO_BE_CONSUMED"


class WalletError(Exception):
    def __init__(self, code: str):
        super().__init__(code)
        self.code = code


def integrity_hash(path: str, body: bytes) -> str:
    return sha256(f"livetranscribe-wallet-v1\nPOST\n{path}\n".encode() + body).hexdigest()


def verify_purchase(play: dict, account_id: str, product: str) -> bool:
    """Reject everything except this tester's single, fully paid test product."""
    if (product not in CATALOG or not account_id
            or play.get("obfuscatedExternalAccountId") != account_id
            or not isinstance(play.get("testPurchaseContext"), dict)):
        raise WalletError("forbidden")
    context = play.get("purchaseStateContext")
    state = context.get("purchaseState") if isinstance(context, dict) else None
    if state == "PENDING":
        raise WalletError("pending")
    lines = play.get("productLineItem")
    if (state != "PURCHASED" or not isinstance(lines, list) or len(lines) != 1
            or not isinstance(lines[0], dict) or lines[0].get("productId") != product):
        raise WalletError("forbidden")
    offer = lines[0].get("productOfferDetails")
    if (not isinstance(offer, dict) or offer.get("consumptionState") not in (CONSUMED, UNCONSUMED)
            or any(type(offer.get(k)) is not int or offer[k] != 1
                   for k in ("quantity", "refundableQuantity"))):
        raise WalletError("forbidden")
    return offer["consumptionState"] == CONSUMED


class Account:
    """One writer at a time; uncommitted samples stay in their original purchase lots."""

    def __init__(self, data: dict, now: int):
        self.data = data
        self.now = now
        self.lots = data.setdefault("lots", [])
        self.history = data.setdefault("history", [])
        self.lease = data.get("session")
        if self.lease and self.lease["until"] <= now:
            self.close(self.lease["id"])

    @property
    def remaining(self) -> int:
        return sum(lot["samples"] for lot in self.lots)

    def snapshot(self, account_id: str) -> dict:
        return {
            # Preserve the ability to start with a positive sub-second remainder.
            # The relay still accepts only the exact number of paid samples.
            "balanceSeconds": (self.remaining + RATE - 1) // RATE,
            "accountId": account_id,
            "deletionRequested": "deletionMs" in self.data,
            "history": self.history,
        }

    def _record(self, kind: str, samples: int):
        seconds = abs(samples) // RATE
        self.history.insert(0, {"kind": kind, "atMs": self.now,
                                "seconds": -seconds if samples < 0 else seconds})
        del self.history[20:]

    def credit(self, key: str, product: str):
        # Permanent uniqueness, including fully spent lots, is enforced by the receipt.
        samples = CATALOG[product] * RATE
        self.lots.append({"key": key, "samples": samples})
        self._record("credit", samples)

    def refund(self, key: str) -> int:
        for lot in self.lots:
            if lot["key"] == key:
                if self.lease:
                    self.close(self.lease["id"])
                self.lots.remove(lot)
                self._record("refund", -lot["samples"])
                return lot["samples"]
        return 0

    def require_active(self):
        if "deletionMs" in self.data:
            raise WalletError("forbidden")

    def request_deletion(self):
        self.data.setdefault("deletionMs", self.now)
        if self.lease:
            self.close(self.lease["id"])

    def can_stream(self):
        self.require_active()
        if self.lease:
            raise WalletError("busy")
        if not self.remaining:
            raise WalletError("balance")

    def start(self, session_id: str):
        self.can_stream()
        self.lease = self.data["session"] = {
            "id": session_id, "until": self.now + LEASE_MS, "reserved": 0, "spent": 0,
        }

    def _check(self, session_id: str):
        if not self.lease or self.lease["id"] != session_id:
            raise WalletError("expired")

    def reserve(self, session_id: str) -> int:
        self._check(session_id)
        if self.lease["reserved"]:
            raise WalletError("busy")
        self.lease["reserved"] = min(BLOCK, self.remaining)
        self.lease["until"] = self.now + LEASE_MS
        return self.lease["reserved"]

    def settle(self, session_id: str, samples: int):
        self._check(session_id)
        held = self.lease["reserved"]
        if not held or type(samples) is not int or not 0 <= samples <= held:
            raise WalletError("expired")
        self.lease.update(reserved=0, until=self.now + LEASE_MS, spent=self.lease["spent"] + samples)
        while samples:
            lot = self.lots[0]
            charge = min(lot["samples"], samples)
            lot["samples"] -= charge
            samples -= charge
            if not lot["samples"]:
                self.lots.pop(0)

    def close(self, session_id: str):
        if self.lease and self.lease["id"] == session_id:
            if self.lease["spent"]:
                self._record("debit", -self.lease["spent"])
            self.lease = None
            del self.data["session"]
