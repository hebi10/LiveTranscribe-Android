"""LIVE-005 authenticated HTTP routes, imported by relay.py from server/."""
import json
import os

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse
from firebase_admin import auth
from starlette.concurrency import run_in_threadpool

import billing_gateway as integrity
from billing_verify import MAX_BODY, TOKEN_PATTERN
from wallet_ledger import CATALOG, WalletError, integrity_hash
from wallet_store import Session, redeem
import wallet_play as publisher
import wallet_store as store

router = APIRouter()
__all__ = ["router", "Session", "redeem", "WalletError"]
STATUS = {"auth": 401, "bad_request": 400, "forbidden": 403, "balance": 402,
          "busy": 409, "pending": 409, "rate_limited": 429}


def authenticate(header: str) -> str:
    if (not header.startswith("Bearer ") or not 7 < len(header) <= 8192
            or any(ch.isspace() for ch in header[7:])):
        raise WalletError("auth")
    app, _, _ = store.backend()
    try:
        claims = auth.verify_id_token(header[7:], app=app, check_revoked=True)
    except (ValueError, auth.InvalidIdTokenError, auth.UserDisabledError, auth.UserNotFoundError):
        raise WalletError("auth") from None
    uid, identity = claims.get("uid"), claims.get("firebase")
    if (not isinstance(uid, str) or not uid or not isinstance(identity, dict)
            or identity.get("sign_in_provider") != "google.com"):
        raise WalletError("auth")
    return uid


def verify_integrity(path: str, raw: bytes, token: str):
    if not integrity.ATTESTATION.fullmatch(token):
        raise WalletError("forbidden")
    if not integrity.SLOTS.acquire(blocking=False):
        raise WalletError("rate_limited")
    try:
        integrity.reserve_attestation(token)
        verdict = integrity.decode_token(token)
        if not integrity.valid_verdict(verdict, integrity_hash(path, raw), store.now_ms()):
            raise WalletError("forbidden")
    except integrity.Denied:
        raise WalletError("forbidden") from None
    except integrity.RateLimited:
        raise WalletError("rate_limited") from None
    finally:
        integrity.SLOTS.release()


def unique_fields(fields):
    if len(fields) != len(dict(fields)):
        raise WalletError("bad_request")
    return dict(fields)


def dispatch(path: str, raw: bytes, authorization: str, proof: str):
    uid = authenticate(authorization)
    owner = store.account_id(uid)
    if path == "/v1/wallet":
        return store.snapshot(owner)
    try:
        data = json.loads(raw.decode(), object_pairs_hook=unique_fields)
    except ValueError:
        raise WalletError("bad_request") from None
    if not isinstance(data, dict):
        raise WalletError("bad_request")
    product = data.get("productId")
    if path == "/v1/prepare":
        if set(data) != {"productId"} or not isinstance(product, str) or product not in CATALOG:
            raise WalletError("bad_request")
    elif path != "/v1/credit" and data:
        raise WalletError("bad_request")
    if path == "/v1/delete-account":
        return store.deletion(owner, uid)
    if not uid or uid not in os.environ.get("LIVE_TESTER_UIDS", "").split(","):
        raise WalletError("forbidden")
    verify_integrity(path, raw, proof)
    if path == "/v1/ticket":
        return store.issue(owner)
    if path == "/v1/prepare":
        publisher.ready()
        return store.prepare(owner, product)
    token = data.get("purchaseToken")
    if (path != "/v1/credit" or set(data) != {"productId", "purchaseToken"}
            or not isinstance(product, str) or product not in CATALOG
            or not isinstance(token, str) or not TOKEN_PATTERN.fullmatch(token)):
        raise WalletError("bad_request")
    publisher.credit(owner, product, token)
    return store.snapshot(owner)


@router.get("/v1/wallet")
@router.post("/v1/credit")
@router.post("/v1/prepare")
@router.post("/v1/ticket")
@router.post("/v1/delete-account")
async def endpoint(request: Request):
    headers = {"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"}
    try:
        if (request.url.query or len(request.headers.getlist("authorization")) != 1
                or len(request.headers.getlist(integrity.INTEGRITY_HEADER)) > 1
                or request.headers.get("transfer-encoding")):
            raise WalletError("bad_request")
        if (request.method == "POST"
                and request.headers.get("content-type", "").split(";")[0].strip().lower() != "application/json"):
            raise WalletError("bad_request")
        body = bytearray()
        async for chunk in request.stream():
            if len(body) + len(chunk) > MAX_BODY:
                raise WalletError("bad_request")
            body.extend(chunk)
        if body and request.method == "GET":
            raise WalletError("bad_request")
        result = await run_in_threadpool(dispatch, request.url.path, bytes(body),
                                         request.headers["authorization"],
                                         request.headers.get(integrity.INTEGRITY_HEADER, ""))
        return JSONResponse(result, headers=headers)
    except WalletError as exc:
        code = exc.code
    except Exception:
        code = "unavailable"
    return JSONResponse({"error": code}, status_code=STATUS.get(code, 503), headers=headers)
