"""Production-only metered translation service. The legacy and QA images stay independent."""
import logging
import os

from aiohttp import web

import free_relay
from time_backend import require_production


def create_app():
    require_production()
    if not free_relay.operator_key():
        raise RuntimeError("Production translation key required")
    return free_relay.create_app()


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    try:
        web.run_app(create_app(), host=os.getenv("RELAY_BIND", "127.0.0.1"),
                    port=int(os.getenv("PORT", "8080")), access_log=None,
                    handler_cancellation=True, print=None)
    except Exception:
        raise SystemExit("Paid relay unavailable") from None
