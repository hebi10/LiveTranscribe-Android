"""Allowlisted Play tester only. Translation routes require an explicit opt-in."""
from hashlib import sha256
import hmac
import logging
import os
import re

from aiohttp import web

from free_relay import (
    ACCOUNT, COMIC, MAX_COMIC_BODY, STREAM, TICKET, Relay, handle_wallet_errors, operator_key, reply,
)
from time_wallet import WalletError

PATHS = (ACCOUNT + "balance", ACCOUNT + "purchase")


def create_app():
    allowed = os.getenv("TIME_QA_EMAIL_SHA256", "")
    mode = os.getenv("TIME_QA_TRANSLATION_ENABLED", "false")
    translate = mode == "true"
    if (os.getenv("TIME_METERING_ENABLED") != "true"
            or os.getenv("TIME_TEST_PURCHASES") != "true"
            or mode not in ("true", "false")
            or (not operator_key() if translate else "OPENAI_API_KEY" in os.environ)
            or not re.fullmatch(r"[0-9a-fA-F]{64}", allowed)):
        raise RuntimeError("Invalid QA configuration")

    relay = Relay()
    if relay.wallet is None or not relay.wallet.test:
        raise RuntimeError("QA requires test-only purchase verification")
    verify_firebase = relay.wallet.verify

    def verify_tester(token):
        claims = verify_firebase(token)
        email = claims.get("email")
        if (claims.get("email_verified") is not True
                or (claims.get("firebase") or {}).get("sign_in_provider") != "google.com"
                or not isinstance(email, str) or not email.strip()
                or not hmac.compare_digest(sha256(email.strip().lower().encode("utf-8")).hexdigest(),
                                           allowed.lower())):
            raise WalletError(403)
        return claims

    # Wallet.authenticate calls verify before touching the trial or account ledger.
    relay.wallet.verify = verify_tester
    paths = PATHS
    if translate:
        paths += (TICKET, COMIC, ACCOUNT + "comic/pulse", ACCOUNT + "comic/end", ACCOUNT + "image/finish")
        # Keep the test service bounded even when no daily environment limits are supplied.
        relay.audio_quota.maximum = min(300, relay.audio_quota.maximum)
        relay.comic_quota.maximum = min(60, relay.comic_quota.maximum)

    @web.middleware
    async def qa_only(request, handler):
        if request.method == "POST" and request.raw_path in paths:
            return await handler(request)
        if translate and request.method == "GET" and request.raw_path == STREAM:
            # Relay.stream requires a one-use ticket bound to the verified tester.
            return await handler(request)
        return reply(404, "config")

    app = web.Application(middlewares=[qa_only, handle_wallet_errors],
                          client_max_size=MAX_COMIC_BODY if translate else 2048,
                          handler_args={"auto_decompress": False, "max_field_size": 16_512})
    for path in paths:
        app.router.add_post(path, relay.post)
    if translate:
        app.router.add_get(STREAM, relay.stream, allow_head=False)
    return app


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    try:
        web.run_app(create_app(), host=os.getenv("RELAY_BIND", "127.0.0.1"),
                    port=int(os.getenv("PORT", "8080")), access_log=None,
                    handler_cancellation=True, print=None)
    except Exception:
        raise SystemExit("QA wallet unavailable") from None
