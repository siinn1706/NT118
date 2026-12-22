from __future__ import annotations

import hashlib
import secrets
import uuid
from datetime import datetime, timedelta, timezone

from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload

from app.core.config import settings
from app.models.core import RefreshTokenSession, User
from app.services.account_status import is_active_ban

REFRESH_REUSE_GRACE_S = 30


class RefreshTokenError(Exception):
    code = "INVALID_REFRESH_TOKEN"
    message = "Refresh token is invalid or expired."


class RefreshTokenReuseError(RefreshTokenError):
    code = "REFRESH_TOKEN_REUSE_DETECTED"
    message = "Refresh token reuse detected. Please sign in again."


class RefreshTokenUserBannedError(RefreshTokenError):
    code = "ACCOUNT_BANNED"
    message = "Your account has been banned."


def hash_refresh_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _generate_refresh_token() -> str:
    return secrets.token_urlsafe(64)


def _as_aware(value: datetime) -> datetime:
    return value if value.tzinfo is not None else value.replace(tzinfo=timezone.utc)


def _account_refuses_refresh(user: User, session: RefreshTokenSession) -> bool:
    """A soft-deleted account, or a session minted before the user's global
    token cutoff, must never be rotated into a fresh access token."""
    if getattr(user, "deleted_at", None) is not None:
        return True
    cutoff = getattr(user, "tokens_invalidated_at", None)
    created_at = getattr(session, "created_at", None)
    if cutoff is not None and created_at is not None:
        return _as_aware(created_at) < _as_aware(cutoff)
    return False


def _normalize_user_agent(user_agent: str | None) -> str | None:
    if user_agent is None:
        return None
    clipped = user_agent.strip()
    if not clipped:
        return None
    return clipped[:1024]


async def issue_refresh_token(
    db: AsyncSession,
    *,
    user_id: uuid.UUID,
    family_id: uuid.UUID | None = None,
    ip_address: str | None = None,
    user_agent: str | None = None,
) -> str:
    now = _utc_now()
    plaintext = _generate_refresh_token()
    row = RefreshTokenSession(
        user_id=user_id,
        token_hash=hash_refresh_token(plaintext),
        family_id=family_id or uuid.uuid4(),
        expires_at=now + timedelta(days=settings.refresh_token_expire_days),
        # The column default is the start of the transaction, which can fall before a `tokens_invalidated_at`
        # cutoff set in that same transaction; the new session would then be refused.
        created_at=now,
        ip_address=ip_address,
        user_agent=_normalize_user_agent(user_agent),
    )
    db.add(row)
    await db.flush()
    return plaintext


async def revoke_refresh_token(
    db: AsyncSession,
    *,
    refresh_token: str,
) -> bool:
    token_hash = hash_refresh_token(refresh_token)
    row = (
        await db.execute(
            select(RefreshTokenSession).where(RefreshTokenSession.token_hash == token_hash)
        )
    ).scalar_one_or_none()
    if row is None:
        return False
    if row.revoked_at is None:
        row.revoked_at = _utc_now()
        await db.flush()
    return True


async def revoke_refresh_token_family(
    db: AsyncSession,
    *,
    family_id: uuid.UUID,
    revoked_at: datetime | None = None,
) -> None:
    now = revoked_at or _utc_now()
    await db.execute(
        update(RefreshTokenSession)
        .where(
            RefreshTokenSession.family_id == family_id,
            RefreshTokenSession.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )
    await db.flush()


async def revoke_refresh_tokens_for_user(
    db: AsyncSession,
    *,
    user_id: uuid.UUID,
) -> None:
    now = _utc_now()
    await db.execute(
        update(RefreshTokenSession)
        .where(
            RefreshTokenSession.user_id == user_id,
            RefreshTokenSession.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )
    await db.flush()


async def rotate_refresh_token(
    db: AsyncSession,
    *,
    refresh_token: str,
    ip_address: str | None = None,
    user_agent: str | None = None,
) -> tuple[User, str]:
    now = _utc_now()
    token_hash = hash_refresh_token(refresh_token)
    session = (
        await db.execute(
            select(RefreshTokenSession)
            .where(RefreshTokenSession.token_hash == token_hash)
            .with_for_update()
        )
    ).scalar_one_or_none()
    if session is None:
        raise RefreshTokenError()

    if session.revoked_at is not None:
        if session.replaced_by_id is not None:
            norm_ua = _normalize_user_agent(user_agent)
            age = now - session.revoked_at
            within_grace = (
                not getattr(session, "grace_used", False)
                and timedelta(0) <= age <= timedelta(seconds=REFRESH_REUSE_GRACE_S)
                and session.expires_at > now
                and norm_ua == session.user_agent
            )
            if within_grace:
                successor = (
                    await db.execute(
                        select(RefreshTokenSession)
                        .where(RefreshTokenSession.id == session.replaced_by_id)
                        .with_for_update()
                    )
                ).scalar_one_or_none()
                if (
                    successor is not None
                    and successor.revoked_at is None
                    and successor.expires_at > now
                ):
                    user = (
                        await db.execute(
                            select(User)
                            .options(selectinload(User.profile))
                            .where(User.id == session.user_id)
                        )
                    ).scalar_one_or_none()
                    if user is None:
                        raise RefreshTokenError()
                    if is_active_ban(user, now=now):
                        raise RefreshTokenUserBannedError()
                    if _account_refuses_refresh(user, session):
                        raise RefreshTokenError()

                    sibling_plaintext = _generate_refresh_token()
                    sibling = RefreshTokenSession(
                        user_id=session.user_id,
                        token_hash=hash_refresh_token(sibling_plaintext),
                        family_id=session.family_id,
                        expires_at=now + timedelta(days=settings.refresh_token_expire_days),
                        ip_address=ip_address,
                        user_agent=norm_ua,
                        last_used_at=now,
                    )
                    db.add(sibling)
                    session.grace_used = True
                    session.last_used_at = now
                    await db.flush()
                    from app.core.event_logging import log_event
                    log_event(
                        "auth.refresh",
                        "rotate",
                        "reuse_within_grace",
                        user_id=str(session.user_id),
                    )
                    return user, sibling_plaintext

            await revoke_refresh_token_family(
                db,
                family_id=session.family_id,
                revoked_at=now,
            )
            from app.core.event_logging import log_event
            log_event("auth.refresh", "rotate", "reuse_detected",
                      user_id=str(session.user_id))
            raise RefreshTokenReuseError()
        raise RefreshTokenError()

    if session.expires_at <= now:
        session.revoked_at = now
        await db.flush()
        raise RefreshTokenError()

    user = (
        await db.execute(
            select(User)
            .options(selectinload(User.profile))
            .where(User.id == session.user_id)
        )
    ).scalar_one_or_none()
    if user is None:
        session.revoked_at = now
        await db.flush()
        raise RefreshTokenError()
    if is_active_ban(user, now=now):
        session.revoked_at = now
        await db.flush()
        raise RefreshTokenUserBannedError()
    if _account_refuses_refresh(user, session):
        session.revoked_at = now
        await db.flush()
        raise RefreshTokenError()

    replacement_plaintext = _generate_refresh_token()
    replacement = RefreshTokenSession(
        user_id=session.user_id,
        token_hash=hash_refresh_token(replacement_plaintext),
        family_id=session.family_id,
        expires_at=now + timedelta(days=settings.refresh_token_expire_days),
        ip_address=ip_address,
        user_agent=_normalize_user_agent(user_agent),
        last_used_at=now,
    )
    db.add(replacement)
    await db.flush()

    session.revoked_at = now
    session.replaced_by_id = replacement.id
    session.last_used_at = now
    await db.flush()
    from app.core.event_logging import log_event
    log_event("auth.refresh", "rotate", "ok", user_id=str(user.id))
    return user, replacement_plaintext
