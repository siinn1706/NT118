"""WebSocket post-connect (first-frame) authentication.

Security: clients send the auth ticket as the FIRST frame after the socket
opens, instead of embedding it in the URL query string. URL-embedded tokens
leak into proxy/CDN access logs and browser history; a post-connect frame
stays inside the encrypted TLS tunnel.

Protocol contract (mirrored in frontend src/lib/ws-auth-protocol.ts):
  1. Client connects (no token in URL).
  2. Client sends: {"type": "auth", "ticket": "<ws_ticket>"}
  3. Server validates. Invalid -> close(4401). Timeout -> close(4401).
     Revocation store unavailable -> close(1013), fail closed.
  4. Tickets are single-use: the jti is burned the first time it is presented.
"""
from __future__ import annotations

import asyncio
import datetime
import json
import logging
import time
import uuid
from typing import Optional

from fastapi import WebSocket
from jose import JWTError
from sqlalchemy import select

from app.adapters.database import AsyncSessionLocal
from app.adapters.redis_client import get_redis
from app.core.config import settings
from app.core.security import JWT_BLACKLIST_PREFIX, decode_token_with_type
from app.models.core import User
from app.services.account_status import is_active_ban

_LOGGER = logging.getLogger("healthos.ws.auth")

AUTH_FRAME_TIMEOUT_SECONDS = 5.0
AUTH_REJECTED_CLOSE_CODE = 4401
# RFC 6455 "Try Again Later": the revocation store is unreachable, so the
# ticket cannot be proven unrevoked. Clients should retry with backoff.
AUTH_UNAVAILABLE_CLOSE_CODE = 1013
_REVOCATION_CHECK_TIMEOUT_SECONDS = 1.0


def _ts_now() -> str:
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


async def _load_user_for_ws_auth(user_id: uuid.UUID) -> User | None:
    async with AsyncSessionLocal() as db:
        result = await db.execute(select(User).where(User.id == user_id))
        return result.scalar_one_or_none()


async def authenticate_first_frame(ws: WebSocket) -> Optional[uuid.UUID]:
    """Accept the socket, await {type:"auth",ticket:...}, validate the ticket.

    THIS FUNCTION OWNS THE SINGLE ws.accept() CALL.
    Callers (endpoints, ConnectionManager.connect()) MUST NOT call accept again.
    The socket arrives un-accepted; this function accepts it, then validates
    the auth frame.  On success the caller receives the authenticated user_id
    and the socket is ready for the message loop.

    Returns the authenticated user_id on success.
    Returns None and closes the socket with code 4401 on any failure
    (timeout, malformed frame, invalid/expired/revoked ticket).

    Callers that want a string form can use str(user_id).
    """
    # Origin validation (CSWSH defense-in-depth — CORS does not apply to WS).
    # Only applied when the client sends an Origin header; non-browser clients
    # (API callers, test harnesses) do not send Origin and are not rejected here.
    # Browsers ALWAYS send Origin, so browser-originated CSWSH is still blocked.
    origin = ws.headers.get("origin")
    allowed = settings.allowed_origins
    if origin and origin not in allowed:
        await ws.close(code=4403)
        return None

    await ws.accept()

    try:
        raw = await asyncio.wait_for(ws.receive_text(), timeout=AUTH_FRAME_TIMEOUT_SECONDS)
    except asyncio.TimeoutError:
        await _reject(ws, "AUTH_TIMEOUT", "No auth frame received within timeout.")
        return None
    except Exception:  # noqa: BLE001 - socket may already be closed
        return None

    try:
        frame = json.loads(raw)
    except (json.JSONDecodeError, ValueError):
        await _reject(ws, "AUTH_INVALID_FRAME", "First frame must be JSON.")
        return None

    if not isinstance(frame, dict) or frame.get("type") != "auth":
        await _reject(ws, "AUTH_INVALID_FRAME", "First frame must be {type:'auth',ticket:...}.")
        return None

    ticket = frame.get("ticket")
    if not isinstance(ticket, str) or not ticket:
        await _reject(ws, "AUTH_INVALID_FRAME", "Missing ticket in auth frame.")
        return None

    try:
        payload = decode_token_with_type(
            ticket,
            expected_type="ws_ticket",
            allow_legacy_access=False,
        )
        jti = payload.get("jti")
        if not isinstance(jti, str) or not jti:
            raise JWTError("ws_ticket has no jti")
        user_id = uuid.UUID(payload.get("sub", ""))
    except (JWTError, ValueError, TypeError):
        await _reject(ws, "AUTH_INVALID_TOKEN", "Invalid or expired ticket.")
        return None

    # Burn the ticket atomically: SET NX on the revocation key succeeds for exactly
    # one connection, so a ticket that was revoked or already used is rejected and
    # a leaked ticket cannot open a second socket. The key lives as long as the
    # ticket could still decode.
    ttl_seconds = max(1, int(payload.get("exp", 0) - time.time()))
    try:
        redis_conn = await get_redis()
        burned = await asyncio.wait_for(
            redis_conn.set(f"{JWT_BLACKLIST_PREFIX}{jti}", "1", ex=ttl_seconds, nx=True),
            timeout=_REVOCATION_CHECK_TIMEOUT_SECONDS,
        )
    except Exception as exc:  # noqa: BLE001 - any store failure must fail closed
        _LOGGER.warning("WS ticket revocation check unavailable: %s", exc)
        await _reject(
            ws,
            "AUTH_UNAVAILABLE",
            "Authentication service temporarily unavailable.",
            close_code=AUTH_UNAVAILABLE_CLOSE_CODE,
        )
        return None
    if not burned:
        await _reject(ws, "AUTH_INVALID_TOKEN", "Invalid or expired ticket.")
        return None

    user = await _load_user_for_ws_auth(user_id)
    if user is None or user.deleted_at is not None or is_active_ban(user):
        await _reject(ws, "AUTH_ACCOUNT_INACTIVE", "Account is not active.")
        return None

    invalidated_at = getattr(user, "tokens_invalidated_at", None)
    if invalidated_at is not None:
        iat_epoch = payload.get("iat")
        cutoff_epoch = int(
            invalidated_at.replace(
                tzinfo=datetime.timezone.utc if invalidated_at.tzinfo is None else invalidated_at.tzinfo
            ).timestamp()
        )
        if iat_epoch is not None and iat_epoch < cutoff_epoch:
            await _reject(ws, "AUTH_TOKEN_REVOKED", "Session was revoked. Please sign in again.")
            return None

    return user_id


async def _reject(
    ws: WebSocket,
    code: str,
    message: str,
    *,
    close_code: int = AUTH_REJECTED_CLOSE_CODE,
) -> None:
    try:
        await ws.send_json({
            "event": "error",
            "payload": {"code": code, "message": message},
            "timestamp": _ts_now(),
        })
    except Exception:  # noqa: BLE001
        pass
    try:
        await ws.close(code=close_code)
    except Exception:  # noqa: BLE001
        pass
