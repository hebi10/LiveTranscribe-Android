"""Account-only billing. All ledger mutations run inside one Firestore transaction.

One unit is one byte at 24 kHz mono PCM16, so fractional audio and comic time
survive reconnections. No audio, OCR, Firebase IDs or ID tokens enter the ledger.
"""
from base64 import urlsafe_b64encode
from datetime import datetime
from hashlib import sha256
import hmac
import re
import secrets
from time import time_ns

from free_protocol import PCM_RATE, UUID4

PRODUCTS = {"time_30m": 1800, "time_60m": 3600, "time_180m": 10800}
TOKEN = re.compile(r"[A-Za-z0-9._:/-]{10,1500}")
DAILY_IMAGES = 5
DAY_MS = 86_400_000
LEASE_MS = 10_000
NO_CAPTION_WINDOW_MS = 60_000
NO_CAPTION_ATTEMPTS = 3
IMAGE_MS = 600_000
PENDING = "timePending"
DELETIONS = "timeDeletions"
ACCOUNTS = "timeAccounts"
ORDERS = "timeOrders"
REVIEW_OWNER = sha256(b"livetranslate-time-v1\nreview").hexdigest()
REVIEW_ACCOUNTS = "timeReviewAccounts"


def account_collection(owner):
    return REVIEW_ACCOUNTS if owner == REVIEW_OWNER else ACCOUNTS


class WalletError(Exception):
    def __init__(self, status, code=None, *, retry_after=None):
        self.status = status
        self.retry_after = retry_after
        self.code = code or {400: "config", 401: "auth", 403: "auth", 402: "quota",
                             409: "busy", 429: "quota"}.get(status, "server")


def digest(value):
    return sha256(value.encode("utf-8")).hexdigest()


def balance(account):
    return sum(item["units"] for item in account["lots"])


def debit(account, kind, units):
    """Consume non-expiring credits in grant order, without rounding each session."""
    remaining = min(balance(account), units)
    account[kind + "Used"] = account.get(kind + "Used", 0) + remaining
    while remaining:
        first = account["lots"][0]
        taken = min(remaining, first["units"])
        first["units"] -= taken
        remaining -= taken
        if not first["units"]:
            account["lots"].pop(0)


def check_purchase(purchase, owner, product, test):
    """Validate a ProductPurchaseV2 response obtained from the fixed package URL."""
    context = purchase.get("purchaseStateContext") or {}
    state = context.get("purchaseState")
    if state != "PURCHASED":
        raise WalletError(409 if state == "PENDING" else 403)
    lines = purchase.get("productLineItem")
    test_context = purchase.get("testPurchaseContext")
    if (not isinstance(lines, list) or len(lines) != 1 or not isinstance(lines[0], dict)
            or lines[0].get("productId") != product or purchase.get("obfuscatedExternalAccountId") != owner
            or ("testPurchaseContext" in purchase) != test
            or test and (not isinstance(test_context, dict) or test_context.get("fopType") != "TEST")):
        raise WalletError(403)
    offer = lines[0].get("productOfferDetails") or {}
    if (not isinstance(offer, dict) or "rentOfferDetails" in offer
            or any(type(offer.get(field)) is not int or offer[field] != 1
                   for field in ("quantity", "refundableQuantity"))):
        raise WalletError(403)
    consumption = offer.get("consumptionState")
    if consumption not in ("CONSUMPTION_STATE_YET_TO_BE_CONSUMED", "CONSUMPTION_STATE_CONSUMED"):
        raise WalletError(403)
    try:
        completed = datetime.fromisoformat(purchase["purchaseCompletionTime"].replace("Z", "+00:00"))
    except (KeyError, AttributeError, TypeError, ValueError):
        raise WalletError(403) from None
    if completed.tzinfo is None:
        raise WalletError(403)
    return consumption == "CONSUMPTION_STATE_CONSUMED", int(completed.timestamp() * 1000)


class Wallet:
    def __init__(self, store, play, verify, delete_user, auth_exists, *, trial_key, sales=False,
                 test=False, cutoff_ms=None, review_code_sha256=None,
                 clock=lambda: time_ns() // 1_000_000):
        from cryptography.fernet import Fernet

        self.store, self.play = store, play
        self.verify, self.delete_user, self.auth_exists = verify, delete_user, auth_exists
        self.sales, self.test, self.clock, self.cutoff_ms = sales, test, clock, cutoff_ms
        self.trial_key = trial_key
        self.review_code_sha256 = review_code_sha256
        key = hmac.digest(trial_key, b"livetranslate-delete-queue-v1", "sha256")
        self.deletion_cipher = Fernet(urlsafe_b64encode(key))

    def authenticate(self, token):
        if token.startswith("review-"):
            match = re.fullmatch(r"review-v1\.([A-Za-z0-9]{32})", token)
            if (self.test or not self.review_code_sha256 or not match
                    or not hmac.compare_digest(digest(match[1]), self.review_code_sha256)):
                raise WalletError(401)
            # A fixed, non-secret account handle survives credential rotation.
            return REVIEW_OWNER, {}
        claims = self.verify(token)
        uid = claims.get("uid")
        if not isinstance(uid, str) or not 1 <= len(uid) <= 128:
            raise WalletError(401)
        if (claims.get("firebase") or {}).get("sign_in_provider") != "google.com":
            raise WalletError(403)
        namespace = "test" if self.test else "live"
        owner = digest("livetranslate-time-v1\n" + namespace + "\n" + uid)
        if self.trial_key:
            identities = claims["firebase"].get("identities") or {}
            subjects = identities.get("google.com")
            if (not isinstance(subjects, list) or len(subjects) != 1
                    or not isinstance(subjects[0], str) or not subjects[0]):
                raise WalletError(403)
            # Independent of Firebase UID. Never persist the Google identity or
            # a link between the anti-duplication marker and a wallet.
            marker = hmac.new(self.trial_key, (namespace + "\n" + subjects[0]).encode(), sha256).hexdigest()

            def register(tx):
                if tx.get(ACCOUNTS, owner) is not None:
                    return
                lots = []
                if tx.get("timeTrials", marker) is None:
                    lots.append({"key": "trial", "units": 600 * PCM_RATE})
                    tx.set("timeTrials", marker, {"claimed": True})
                tx.set(ACCOUNTS, owner, {"lots": lots})
            self.store.run(register)
        return owner, claims

    def _account(self, tx, owner, now):
        account = tx.get(account_collection(owner), owner)
        if account is None:
            account = {"lots": []}
        if account.get("deleted"):
            raise WalletError(403)
        if account.get("closing"):
            raise WalletError(409)
        day = (now + 32_400_000) // DAY_MS
        if account.get("day") != day:
            recent = {k: until for k, until in account.get("images", {}).items() if until > now}
            account.update(day=day, images={}, recent=recent)
        lease = account.get("lease")
        if lease and lease["until"] <= now:
            account.pop("lease")
            if lease["kind"] == "comic" and "comic" in account:
                account["comic"]["active"] = False
        return account

    def _edit(self, owner, change):
        def transact(tx):
            now = self.clock()
            account = self._account(tx, owner, now)
            result = change(account, now)
            tx.set(account_collection(owner), owner, account)
            return result
        return self.store.run(transact)

    def _summary(self, owner, account):
        result = {"accountId": owner, "seconds": (balance(account) + PCM_RATE - 1) // PCM_RATE,
                  "images": DAILY_IMAGES - len(account["images"]),
                  "salesEnabled": self.sales and owner != REVIEW_OWNER}
        if (account.get("lease") or {}).get("kind") == "audio":
            result["audioActive"] = True
        return result

    def snapshot(self, owner):
        return self.store.run(lambda tx: self._summary(owner, self._account(tx, owner, self.clock())))

    def _review_balance(self):
        def refresh(account, now):
            # Reopen the demo only when idle. Keep pending sessions and the
            # unanswered-audio cooldown intact across sign-ins and renewals.
            if not account.get("lease"):
                account["lots"] = [{"key": "review", "units": 3600 * PCM_RATE}]
                recent = account["recent"] | account["images"]
                account["recent"] = {k: until for k, until in recent.items() if until > now}
                account["images"] = {}
            return self._summary(REVIEW_OWNER, account)
        return self._edit(REVIEW_OWNER, refresh)

    def request(self, token, op, body):
        owner, claims = self.authenticate(token)
        fields = {"balance": set(), "delete": set(), "purchase": {"productId", "purchaseToken"},
                  "comic/pulse": {"id", "active"}, "comic/end": {"id"}, "image/finish": {"id", "saved"}}
        if (op not in fields or body.keys() != fields[op]
                or ("id" in body and not UUID4.fullmatch(str(body["id"])))
                or any(type(body[k]) is not bool for k in ("active", "saved") if k in body)):
            raise WalletError(400)
        if owner == REVIEW_OWNER:
            if op == "balance":
                return self._review_balance()
            if op in ("delete", "purchase"):
                raise WalletError(403)
        if op == "delete":
            auth_time = claims.get("auth_time")
            if type(auth_time) is not int or not -30 <= self.clock() // 1000 - auth_time <= 300:
                raise WalletError(403)
            self._delete(owner, claims["uid"])
            return {"accountId": owner, "seconds": 0, "images": 0, "salesEnabled": False}
        if op == "purchase":
            self.purchase(owner, body["productId"], body["purchaseToken"])
        if op == "image/finish":
            return self.finish_image(owner, body["id"], body["saved"])
        if op.startswith("comic/"):
            return self.pulse(owner, body["id"], body.get("active"), end=op == "comic/end")
        return self.snapshot(owner)

    def _delete(self, owner, uid):
        # Firestore and Auth cannot commit atomically. Persist the work first.
        job = {"owner": owner, "id": secrets.token_hex(16), "after": self.clock() + 60_000,
               "identity": self.deletion_cipher.encrypt(uid.encode("utf-8"))}

        def lock(tx):
            account = self._account(tx, owner, self.clock())
            if account.get("lease"):
                raise WalletError(409)
            account["closing"] = job["id"]
            tx.set(ACCOUNTS, owner, account)
            tx.set(DELETIONS, owner, job)

        self.store.run(lock)
        try:
            self.delete_user(uid)
        except Exception:
            # Even a timeout can follow an actual Auth deletion. Keep the job
            # locked if the user lookup itself is unavailable.
            if not self._resolve_deletion(job):
                raise
        else:
            self._finish_deletion(job, removed=True)

    def _resolve_deletion(self, job):
        uid = self.deletion_cipher.decrypt(job["identity"]).decode("utf-8")
        removed = not self.auth_exists(uid)
        self._finish_deletion(job, removed)
        return removed

    def _finish_deletion(self, job, removed):
        def finish(tx):
            owner = job["owner"]
            account = tx.get(ACCOUNTS, owner)
            if account and account.get("closing") == job["id"]:
                del account["closing"]
                tx.set(ACCOUNTS, owner, {"deleted": True} if removed else account)
                tx.delete(DELETIONS, owner)
        self.store.run(finish)

    def purchase(self, owner, product, token, *, retry=False):
        # Also reject the private reconciliation path, including existing orders.
        if owner == REVIEW_OWNER:
            raise WalletError(403)
        if (not isinstance(product, str) or product not in PRODUCTS or not isinstance(token, str)
                or not TOKEN.fullmatch(token)):
            raise WalletError(400)
        key = digest(token)
        if retry or not self.sales:
            prior = self.store.run(lambda tx: tx.get(ORDERS, key))
            if not prior and (retry or self.cutoff_ms is None):
                raise WalletError(409)
            if prior:
                if prior.get("owner") != owner or prior.get("product") != product or prior.get("void"):
                    raise WalletError(403)
                if prior["consumed"]:
                    return
        receipt = self.play.purchase(token)
        consumed, completed = check_purchase(receipt, owner, product, self.test)
        attempt = secrets.token_hex(16)

        def grant(tx):
            claim = {"consumingUntil": self.clock() + 30_000, "attempt": attempt}
            prior = tx.get(ORDERS, key)
            if prior:
                if prior.get("owner") != owner or prior.get("product") != product or prior.get("void"):
                    raise WalletError(403)
                if prior["consumed"] or prior.get("consumingUntil", 0) > self.clock():
                    return False
                tx.set(ORDERS, key, {**prior, **claim})
                return True
            if retry or consumed:
                raise WalletError(403)
            if not self.sales and (self.cutoff_ms is None or completed >= self.cutoff_ms):
                raise WalletError(409)
            account = self._account(tx, owner, self.clock())
            account["lots"].append({"key": key, "units": PRODUCTS[product] * PCM_RATE})
            tx.set(ACCOUNTS, owner, account)
            order = {"owner": owner, "product": product, "completed": completed, "consumed": False}
            tx.set(ORDERS, key, {**order, **claim})
            # Only the restricted, transient retry queue ever holds a purchase token.
            tx.set(PENDING, key, {**order, "token": token})
            return True

        if not self.store.run(grant):
            return

        def finish(tx):
            order = tx.get(ORDERS, key)
            if order and not order.get("void") and order.get("attempt") == attempt:
                order.pop("consumingUntil", None)
                order.pop("attempt")
                order["consumed"] = order["consumed"] or consumed
                tx.set(ORDERS, key, order)
                if order["consumed"]:
                    tx.delete(PENDING, key)

        try:
            if not consumed:
                self.play.consume(product, token)
                consumed = True
        finally:
            self.store.run(finish)

    def _void(self, token):
        key = digest(token)

        def refund(tx):
            order = tx.get(ORDERS, key)
            if not order:
                # A void arriving during Play verification must fence a late grant.
                tx.set(ORDERS, key, {"void": True})
                return
            if order.get("void"):
                return
            owner = order["owner"]
            account = tx.get(ACCOUNTS, owner)
            unused = 0
            if account and not account.get("deleted"):
                lease = account.get("lease") or {}
                comic = account.get("comic") or {}
                now = self.clock()
                if (lease.get("kind") == "comic" and lease["until"] > now
                        and comic.get("active") and comic["id"] == lease["id"]):
                    # Record reading before the reversal against the original lot.
                    self._elapsed(account, now)
                    comic["active"] = True
                # Audio reserves the FIFO prefix. Voiding a lot in that prefix
                # must not transfer its unsettled usage to another purchase.
                held = lease["reserved"] if lease.get("kind") == "audio" else 0
                for item in account["lots"]:
                    if item["key"] == key:
                        unused = item["units"]
                        if held > 0:
                            lease["exhausted"] = True
                        account["lots"].remove(item)
                        break
                    held -= item["units"]
                # Never discard another operation's exclusive reservation.
                # A zeroed time session must end even if a new grant races it.
                if lease.get("kind") in ("comic", "audio") and not balance(account):
                    lease["exhausted"] = True
                    if comic:
                        comic["active"] = False
                tx.set(ACCOUNTS, owner, account)
            tx.set(ORDERS, key, {**order, "void": True, "recovered": unused,
                                 "review": PRODUCTS[order["product"]] * PCM_RATE - unused})
            tx.delete(PENDING, key)
        self.store.run(refund)

    def reconcile(self):
        """Private scheduler only. Flag failures and the last 24h before the 3-day deadline."""
        alert = False
        for job in self.store.pending(DELETIONS):
            if self.clock() >= job["after"]:
                try:
                    if not self._resolve_deletion(job):
                        alert = True
                except Exception:
                    alert = True
        try:
            for token in self.play.refunds():
                self._void(token)
        except Exception:
            alert = True
        for task in self.store.pending():
            try:
                alert |= self.clock() - task["completed"] >= 2 * DAY_MS
                self.purchase(task["owner"], task["product"], task["token"], retry=True)
            except Exception:
                alert = True
        return not alert

    @staticmethod
    def _check_audio_retries(account, now):
        # Across reconnects and instances, without storing text, a device ID or audio.
        recent = [t for t in account.get("unanswered", ()) if t > now - NO_CAPTION_WINDOW_MS]
        if len(recent) >= NO_CAPTION_ATTEMPTS:
            wait = max(1, (recent[0] + NO_CAPTION_WINDOW_MS - now + 999) // 1000)
            raise WalletError(429, "audio_wait", retry_after=wait)
        if recent:
            account["unanswered"] = recent
        else:
            account.pop("unanswered", None)

    def audio_check(self, owner, previous):
        def check(account, now):
            lease = account.get("lease")
            if lease and (lease["kind"] != "audio" or lease["id"] != previous):
                raise WalletError(409)
            if not balance(account):
                raise WalletError(402)
            self._check_audio_retries(account, now)
        self._edit(owner, check)

    def audio_start(self, owner, identifier):
        def start(account, now):
            if account.get("lease"):
                raise WalletError(409)
            self._check_audio_retries(account, now)
            available = min(10 * PCM_RATE, balance(account))
            if not available:
                raise WalletError(402)
            account["lease"] = {"kind": "audio", "id": identifier,
                                "until": now + LEASE_MS, "seq": 0, "reserved": available}
            return available
        return self._edit(owner, start)

    def audio_settle(self, owner, identifier, seq, units, *, end=False, unanswered=False):
        def settle(account, now):
            lease = account.get("lease") or {}
            if lease.get("kind") != "audio" or lease["id"] != identifier:
                raise WalletError(409)
            if end and unanswered and not units and not lease.get("exhausted"):
                account["unanswered"] = [*account.get("unanswered", ()), now][-NO_CAPTION_ATTEMPTS:]
            if lease["seq"] == seq:
                if end:
                    account.pop("lease")
                return lease["reserved"]
            if lease["seq"] + 1 != seq or not 0 <= units <= lease["reserved"]:
                raise WalletError(409)
            if lease.get("exhausted"):
                account.pop("lease")
                return 0
            # Any void touching this reservation has already fenced it above.
            debit(account, "audio", units)
            available = min(10 * PCM_RATE, balance(account))
            if end or not available:
                account.pop("lease")
            else:
                lease.update(until=now + LEASE_MS, seq=seq, reserved=available)
            return available
        return self._edit(owner, settle)

    @staticmethod
    def _elapsed(account, now):
        comic = account["comic"]
        lease = account.get("lease") or {}
        if (lease.get("kind") == "comic" and lease["id"] == comic["id"]
                and comic.get("active") and 0 <= now - comic["since"] <= LEASE_MS):
            debit(account, "comic", (now - comic["since"]) * (PCM_RATE // 1000))
        comic.update(since=now, active=False)

    def page_start(self, owner, kind, identifier):
        if kind not in ("comic", "image") or not UUID4.fullmatch(identifier):
            raise WalletError(400)

        attempt = secrets.token_hex(16)

        def reserve(account, now):
            lease = account.get("lease") or {}
            if lease and (lease["id"] != identifier or lease["kind"] != kind or lease.get("busy")):
                raise WalletError(409)
            if kind == "image":
                previous = account["images"].get(identifier) or account["recent"].get(identifier)
                if previous is not None and previous <= now:
                    raise WalletError(409)
                if previous is None and len(account["images"]) >= DAILY_IMAGES:
                    raise WalletError(429, "image_limit")
            elif balance(account) == 0 or lease.get("exhausted"):
                raise WalletError(402)
            # A provider call can take 12 seconds. Reserve the slot, never
            # charge for a provisional page or extend a heartbeat on failure.
            lease.update(id=identifier, kind=kind, busy=attempt, until=now + 15_000)
            account["lease"] = lease
        self._edit(owner, reserve)
        return attempt

    def page_result(self, owner, kind, identifier, attempt, success):
        def complete(account, now):
            lease = account.get("lease") or {}
            if lease.get("id") != identifier or lease["kind"] != kind or lease.get("busy") != attempt:
                raise WalletError(409)
            if not success:
                account.pop("lease")
                if kind == "comic" and "comic" in account:
                    account["comic"]["active"] = False
                return
            lease.update(busy=False, until=now + (IMAGE_MS if kind == "image" else LEASE_MS))
            if kind == "comic":
                comic = account.get("comic") or {}
                active = comic.get("id") == identifier and comic["active"]
                if active:
                    self._elapsed(account, now)
                # A successful response can still be discarded or contain no
                # visible Korean. The first visible result sends active=true.
                account["comic"] = {"id": identifier, "active": active, "since": now}
                if not balance(account) or lease.get("exhausted"):
                    account.pop("lease")
                    return False
            return True
        if self._edit(owner, complete) is False:
            raise WalletError(402)

    def finish_image(self, owner, identifier, saved):
        def finish(account, now):
            lease = account.get("lease") or {}
            if lease.get("kind") == "image" and lease["id"] == identifier and (not saved or not lease["busy"]):
                if saved and identifier not in account["recent"]:
                    if identifier not in account["images"] and len(account["images"]) >= DAILY_IMAGES:
                        raise WalletError(429, "image_limit")
                    account["images"].setdefault(identifier, now + IMAGE_MS)
                account.pop("lease")
            elif saved and identifier not in account["images"] and identifier not in account["recent"]:
                raise WalletError(409)
            return self._summary(owner, account)
        return self._edit(owner, finish)

    def pulse(self, owner, identifier, active, *, end):
        def tick(account, now):
            comic = account.get("comic") or {}
            lease = account.get("lease") or {}
            if comic.get("id") != identifier:
                if end or active is False:
                    if lease.get("kind") == "comic" and lease["id"] == identifier:
                        account.pop("lease")
                    return self._summary(owner, account)
                raise WalletError(409)
            if lease and (lease["kind"] != "comic" or lease["id"] != identifier):
                raise WalletError(409)
            self._elapsed(account, now)
            if end or lease.get("exhausted"):
                account.pop("comic")
                account.pop("lease", None)
                if not end and balance(account):
                    return None
            elif active and balance(account):
                comic["active"] = True
                if not lease.get("busy"):
                    account["lease"] = {"kind": "comic", "id": identifier, "until": now + LEASE_MS}
            else:
                account.pop("lease", None)
            return self._summary(owner, account)
        result = self._edit(owner, tick)
        if result is None:
            raise WalletError(409)
        return result
