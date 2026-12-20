from __future__ import annotations

import hashlib
import hmac
from datetime import datetime, timedelta, timezone

from redis.asyncio import Redis
from redis.exceptions import ResponseError
from sqlalchemy import delete, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import settings
from app.models.core import EmailOtp

OTP_TTL_SECONDS = 300
OTP_MAX_ATTEMPTS = 5


def hash_otp_code(code: str) -> str:
    payload = f"{settings.secret_key}:{code}".encode("utf-8")
    return hashlib.sha256(payload).hexdigest()


def otp_hash_matches(stored_hash: bytes | str | None, submitted_code: str) -> bool:
    """Constant-time comparison of a stored OTP hash against a submitted code."""
    if stored_hash is None:
        return False
    stored = stored_hash.decode("utf-8") if isinstance(stored_hash, bytes) else str(stored_hash)
    return hmac.compare_digest(stored.encode("utf-8"), hash_otp_code(submitted_code).encode("utf-8"))


def otp_attempts_key(purpose: str, email: str) -> str:
    return f"auth:otp:attempts:{purpose}:{email.strip().lower()}"


async def reserve_otp_attempt(redis: Redis, purpose: str, email: str) -> int:
    """Count one verification attempt *before* the code is compared.

    The Redis counter is authoritative even when the EmailOtp audit row could
    not be written. Reserving the slot with an atomic INCR up front means
    concurrent guesses cannot all slip past a read-only check: every caller
    gets a distinct ordinal and must refuse when it exceeds
    ``OTP_MAX_ATTEMPTS``. The window starts with the first attempt and lasts
    as long as an OTP; a successful verification or a new code clears it.
    A corrupted (non-integer) counter fails closed.
    """
    key = otp_attempts_key(purpose, email)
    try:
        count = int(await redis.incr(key))
    except (ResponseError, TypeError, ValueError):
        return OTP_MAX_ATTEMPTS + 1
    if count == 1:
        await redis.expire(key, OTP_TTL_SECONDS)
    return count


def otp_attempt_over_limit(count: int) -> bool:
    return count > OTP_MAX_ATTEMPTS


async def clear_otp_attempts(redis: Redis, purpose: str, email: str) -> None:
    await redis.delete(otp_attempts_key(purpose, email))


def otp_expiry_time(ttl_seconds: int = OTP_TTL_SECONDS) -> datetime:
    return datetime.now(timezone.utc) + timedelta(seconds=ttl_seconds)


async def cleanup_expired_otps(db: AsyncSession, email: str, purpose: str) -> None:
    email = email.strip().lower()
    now = datetime.now(timezone.utc)
    await db.execute(
        delete(EmailOtp).where(
            EmailOtp.email == email,
            EmailOtp.purpose == purpose,
            EmailOtp.expires_at < now,
        )
    )


async def get_latest_active_otp(
    db: AsyncSession,
    email: str,
    purpose: str,
) -> EmailOtp | None:
    email = email.strip().lower()
    now = datetime.now(timezone.utc)
    result = await db.execute(
        select(EmailOtp)
        .where(
            EmailOtp.email == email,
            EmailOtp.purpose == purpose,
            EmailOtp.expires_at > now,
            EmailOtp.consumed_at.is_(None),
        )
        .order_by(EmailOtp.created_at.desc())
    )
    return result.scalars().first()


async def create_otp_audit_record(
    db: AsyncSession,
    email: str,
    purpose: str,
    raw_code: str,
    expires_at: datetime,
) -> EmailOtp:
    email = email.strip().lower()
    record = EmailOtp(
        email=email,
        purpose=purpose,
        code_hash=hash_otp_code(raw_code),
        expires_at=expires_at,
        attempts_left=OTP_MAX_ATTEMPTS,
    )
    db.add(record)
    await db.flush()
    return record


async def decrement_attempts(db: AsyncSession, record: EmailOtp) -> int:
    result = await db.execute(
        update(EmailOtp)
        .where(EmailOtp.id == record.id, EmailOtp.attempts_left > 0)
        .values(attempts_left=EmailOtp.attempts_left - 1)
        .returning(EmailOtp.attempts_left)
    )
    remaining = result.scalar_one_or_none()
    if remaining is None:
        record.attempts_left = 0
        return 0
    record.attempts_left = int(remaining)
    return record.attempts_left


async def mark_otp_consumed(db: AsyncSession, record: EmailOtp) -> None:
    record.consumed_at = datetime.now(timezone.utc)
    await db.flush()


async def redis_getdel_compat(redis: Redis, key: str) -> bytes | str | None:
    """Atomically consume a Redis key on servers with or without GETDEL."""
    try:
        return await redis.getdel(key)
    except ResponseError as exc:
        error_text = str(exc).lower()
        if "unknown command" not in error_text or "getdel" not in error_text:
            raise
        return await redis.eval(
            "local v=redis.call('GET',KEYS[1]); if v then redis.call('DEL',KEYS[1]); end; return v",
            1,
            key,
        )
