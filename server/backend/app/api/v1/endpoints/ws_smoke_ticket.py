"""GET /v1/ws/smoke-ticket — mint a short-lived ws_ticket for smoke tests.

Gated by an `X-Smoke-Secret` header matching `WS_SMOKE_SECRET` (constant-time
compare, at least 32 characters). The ticket subject is `WS_SMOKE_USER_ID`, a
dedicated synthetic account with no conversations or friends, so the probe
can prove the full first-frame auth path without being able to read anyone's
data. The AI bot account is refused as a subject because it is a member of
every private AI conversation.
"""
from __future__ import annotations

import hmac
import uuid

from fastapi import APIRouter, Header, HTTPException, status

from app.core.config import WS_SMOKE_SECRET_MIN_LENGTH, settings
from app.core.security import create_ws_ticket

router = APIRouter(tags=["internal"])

_SMOKE_TICKET_TTL_SECONDS = 30


def _forbidden(detail: str) -> HTTPException:
    return HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=detail)


async def _is_ai_bot(user_id: uuid.UUID) -> bool:
    from sqlalchemy import select

    from app.adapters.database import AsyncSessionLocal
    from app.models.core import User

    async with AsyncSessionLocal() as db:
        email = (
            await db.execute(select(User.email).where(User.id == user_id))
        ).scalar_one_or_none()
    return email is not None and email.strip().lower() == settings.ai_bot_email.strip().lower()


@router.get("/ws/smoke-ticket")
async def smoke_ticket(x_smoke_secret: str = Header(...)) -> dict[str, str]:
    configured_secret = settings.ws_smoke_secret or ""
    if len(configured_secret) < WS_SMOKE_SECRET_MIN_LENGTH:
        raise _forbidden("smoke endpoint not configured")
    if not hmac.compare_digest(x_smoke_secret.encode("utf-8"), configured_secret.encode("utf-8")):
        raise _forbidden("invalid smoke secret")
    try:
        smoke_user_id = uuid.UUID((settings.ws_smoke_user_id or "").strip())
    except ValueError as exc:
        raise _forbidden("smoke user not configured") from exc
    if await _is_ai_bot(smoke_user_id):
        raise _forbidden("smoke user must be an isolated synthetic account")
    ticket = create_ws_ticket(subject=str(smoke_user_id), expires_seconds=_SMOKE_TICKET_TTL_SECONDS)
    return {"ticket": ticket}
