"""Auth endpoints — OAuth session exchange, email OTP, and current user."""
import asyncio
import hashlib
import hmac
import json
import logging
import secrets
import uuid
from datetime import datetime, timedelta, timezone
from typing import NoReturn

from fastapi import APIRouter, Depends, Request, status
from fastapi.security import HTTPAuthorizationCredentials
from fastapi.responses import PlainTextResponse
from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload
from redis.asyncio import Redis

from app.adapters.database import get_db
from app.adapters.email_client import send_otp_email
from app.adapters.redis_client import get_redis
from app.adapters.storage import serialize_avatar_url
from app.core.security import (
    create_restore_ticket,
    create_ws_ticket,
    get_current_user,
    http_bearer,
    revoke_token,
)
from app.core.rate_limit import (
    client_ip,
    rate_limit_availability,
    rate_limit_login,
    rate_limit_mfa,
    rate_limit_otp_request,
    rate_limit_otp_verify,
    rate_limit_password_change,
    rate_limit_password_reset,
    rate_limit_pwned_check,
)
from app.core.config import settings
from app.exceptions import (
    ApiException,
    ConflictException,
    NotFoundException,
    UnauthorizedException,
)
from app.models.core import User
from app.schemas.auth import (
    AuthLoginResponse,
    AuthToken,
    AuthTokenResponse,
    ChangePasswordBody,
    CheckEmailResponse,
    CheckUsernameResponse,
    CurrentUser,
    CurrentUserResponse,
    LoginBody,
    LogoutBody,
    GoogleSignInBody,
    MobileOAuthHandoffBody,
    MobileOAuthHandoff,
    MobileOAuthHandoffResponse,
    MobileOAuthRedeemBody,
    MfaLoginRequired,
    MfaLoginVerifyBody,
    OAuthLinkAttachBody,
    OAuthLinkDTO,
    OAuthLinkListResponse,
    OAuthLinkResponse,
    OAuthProfile,
    OtpRequested,
    OtpRequestedResponse,
    OtpVerified,
    OtpVerifiedResponse,
    RequestOtpBody,
    RefreshTokenBody,
    ResetPasswordBody,
    VerifyOtpBody,
    WsTicket,
    WsTicketResponse,
)
from app.schemas.common import DataResponse, ErrorResponse
from app.services.otp import (
    OTP_MAX_ATTEMPTS,
    OTP_TTL_SECONDS,
    cleanup_expired_otps,
    create_otp_audit_record,
    decrement_attempts,
    clear_otp_attempts,
    get_latest_active_otp,
    mark_otp_consumed,
    otp_attempt_over_limit,
    otp_expiry_time,
    otp_hash_matches,
    redis_getdel_compat,
    reserve_otp_attempt,
)
from app.services.auth import (
    UserBanned,
    UserPendingDeletion,
    check_email_availability,
    check_username_availability,
    create_user_access_token,
    get_or_create_user_from_oauth,
    get_user_by_identifier,
    validate_username,
)
from app.services.mfa import totp_service
from app.services.refresh_tokens import (
    RefreshTokenError,
    RefreshTokenReuseError,
    RefreshTokenUserBannedError,
    issue_refresh_token,
    revoke_refresh_token,
    revoke_refresh_tokens_for_user,
    rotate_refresh_token,
)
from app.services.account_status import is_active_ban
from app.services.security_logging import log_security_event
from app.services.audit import audit
from app.services import rbac as rbac_service
from app.services import google_identity
from app.services import oauth_links as oauth_link_svc
from app.services.oauth_links import LastSignInMethodError, OAuthLinkConflict
from app.models.audit import AuditEventTypeEnum
from app.services.hibp import check_password_breach
from app.core.event_logging import hash_email, log_event

router = APIRouter(prefix="/auth", tags=["Auth"])
logger = logging.getLogger(__name__)

WS_TICKET_EXPIRES_SECONDS = 120
MFA_LOGIN_CHALLENGE_TTL_SECONDS = 5 * 60
MFA_LOGIN_MAX_ATTEMPTS = 5
# Wrong codes across all challenges of one user; the window restarts with each one.
MFA_LOGIN_LOCK_SECONDS = 60 * 60
BFF_EXCHANGE_NONCE_PREFIX = "auth:bff_exchange_nonce:"
BFF_EXCHANGE_REQUIRED_ENVS = {"production", "staging"}
MOBILE_OAUTH_HANDOFF_PREFIX = "auth:mobile_oauth_handoff:"
MOBILE_OAUTH_HANDOFF_TTL_SECONDS = 5 * 60


def _can_use_debug_otp_delivery_fallback() -> bool:
    return settings.debug and settings.resolved_runtime_env() not in {"production", "staging"}


def _smtp_configured() -> bool:
    return bool(settings.smtp_host and settings.smtp_user and settings.smtp_password)


def _should_skip_otp_email_delivery_for_dev() -> bool:
    return _can_use_debug_otp_delivery_fallback() and not _smtp_configured()


# Headers a tunnel or reverse proxy (cloudflared, nginx, the web BFF) adds on the way to Core. A client that
# reaches Core directly, such as an emulator, a phone over `adb reverse` or a local test, sends none of them.
_FORWARDING_HEADERS = ("cf-connecting-ip", "x-forwarded-for", "forwarded", "x-real-ip")


def _may_echo_debug_otp(request: Request, *, email_sent: bool) -> bool:
    """Whether the OTP may be returned in the response so local debugging works without SMTP.

    Only when the debug fallback applies, the email was not delivered, and the request reached Core directly. A
    request relayed through a tunnel can come from anyone on the Internet, and echoing the code to it would hand
    out the login or reset code of any account.
    """
    if email_sent or not _can_use_debug_otp_delivery_fallback():
        return False
    return not any(request.headers.get(name) for name in _FORWARDING_HEADERS)


def _mfa_login_challenge_key(challenge_id: str) -> str:
    return f"auth:mfa:login:{challenge_id}"


def _reset_ticket_key(ticket: str) -> str:
    digest = hashlib.sha256(ticket.encode("utf-8")).hexdigest()
    return f"auth:otp:reset_ticket:{digest}"


def _decode_redis_str(value: object) -> str | None:
    if value is None:
        return None
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="ignore")
    return str(value)


async def _rbac_snapshot(db: AsyncSession, user_id: uuid.UUID) -> tuple[list[str], list[str]]:
    roles = list(await rbac_service.list_user_roles(db, user_id))
    permissions = sorted(await rbac_service.list_user_permissions(db, user_id))
    return roles, permissions


def _raise_if_account_banned(user: User) -> None:
    if not is_active_ban(user):
        return
    raise ApiException(
        status_code=status.HTTP_403_FORBIDDEN,
        code="ACCOUNT_BANNED",
        message="Your account has been banned.",
        details={
            "user_id": str(user.id),
            "banned_until": user.banned_until.isoformat() if user.banned_until else None,
        },
    )


def _restore_window_closed(user: User) -> bool:
    purge_at = user.purge_at
    if purge_at is None:
        return False
    if purge_at.tzinfo is None:
        purge_at = purge_at.replace(tzinfo=timezone.utc)
    return purge_at <= datetime.now(timezone.utc)


async def _raise_pending_deletion(db: AsyncSession, user: User, *, mfa_passed: bool) -> NoReturn:
    """Refuse a session for a soft-deleted account, handing out a restore ticket.

    Called only after the caller fully proved identity (password, OTP, OAuth or
    reset ticket). Work already done for that proof (consumed OTP, consumed MFA
    recovery code, a new password from the reset flow) is committed first so a
    pending-deletion user does not lose it to the request rollback. A
    ``restore_ticket`` is only minted once MFA is satisfied: MFA accounts get it
    from ``/login/mfa``; flows that cannot run the MFA challenge get
    ``restore_requires_mfa`` instead.
    """
    await db.commit()
    if _restore_window_closed(user):
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="ACCOUNT_DELETED",
            message="This account was deleted and can no longer be restored.",
        )
    details: dict[str, object] = {
        "user_id": str(user.id),
        "purge_at": user.purge_at.isoformat() if user.purge_at else None,
    }
    if mfa_passed or not getattr(user, "mfa_enabled", False):
        details["restore_ticket"] = create_restore_ticket(user.id)
    else:
        details["restore_requires_mfa"] = True
    log_event("auth", "session_refused", "account_pending_deletion", user_id=str(user.id))
    raise ApiException(
        status_code=status.HTTP_403_FORBIDDEN,
        code="ACCOUNT_PENDING_DELETION",
        message="Your account is pending deletion. Restore it to continue.",
        details=details,
    )


async def _issue_auth_token(
    *,
    db: AsyncSession,
    user: User,
    request: Request | None,
    mfa_passed: bool = False,
) -> AuthToken:
    _raise_if_account_banned(user)
    if getattr(user, "deleted_at", None) is not None:
        await _raise_pending_deletion(db, user, mfa_passed=mfa_passed)
    access_token = create_user_access_token(user)
    refresh_token = await issue_refresh_token(
        db,
        user_id=user.id,
        ip_address=client_ip(request) if request else None,
        user_agent=request.headers.get("user-agent") if request else None,
    )
    roles, permissions = await _rbac_snapshot(db, user.id)
    return AuthToken(
        access_token=access_token,
        refresh_token=refresh_token,
        user_id=str(user.id),
        email=user.email,
        username=user.username,
        display_name=user.display_name,
        avatar_url=serialize_avatar_url(user.id, user.profile.avatar_url) if user.profile is not None else None,
        onboarding_status=user.onboarding_status,
        roles=roles,
        permissions=permissions,
    )


_MFA_DECREMENT_ATTEMPTS_LUA = """
local raw = redis.call('GET', KEYS[1])
if not raw then
  return -1
end
local ok, data = pcall(cjson.decode, raw)
if not ok or type(data) ~= 'table' then
  redis.call('DEL', KEYS[1])
  return -1
end
local attempts = tonumber(data['attempts_left'] or 0) - 1
if attempts <= 0 then
  redis.call('DEL', KEYS[1])
  return 0
end
data['attempts_left'] = attempts
local ttl = redis.call('TTL', KEYS[1])
if ttl <= 0 then
  ttl = tonumber(ARGV[1])
end
redis.call('SETEX', KEYS[1], ttl, cjson.encode(data))
return attempts
"""


def _mfa_login_failures_key(user_id: uuid.UUID) -> str:
    return f"auth:mfa_login_failures:{user_id}"


async def _refuse_mfa_locked(redis: Redis, user_id: uuid.UUID, log_scope: str) -> None:
    """Refuse a user with too many wrong codes, whichever challenge they came from.

    Counted apart from wrong passwords: only someone who passed the first factor
    can raise it, so knowing an email is not enough to block an OAuth sign-in.
    """
    if int(await redis.get(_mfa_login_failures_key(user_id)) or 0) >= MFA_LOGIN_MAX_ATTEMPTS:
        log_event("auth", log_scope, "mfa_locked", user_id=str(user_id))
        raise UnauthorizedException(
            code="ACCOUNT_LOCKED",
            message="Account temporarily locked. Please try again later.",
        )


async def _mfa_challenge_or_token(
    *,
    db: AsyncSession,
    redis: Redis,
    user: User,
    request: Request,
    pending_password_hash: str | None = None,
    log_scope: str = "login_password",
) -> AuthLoginResponse:
    if getattr(user, "mfa_enabled", False):
        await _refuse_mfa_locked(redis, user.id, log_scope)
        challenge_id = secrets.token_urlsafe(24)
        challenge_payload: dict[str, object] = {
            "user_id": str(user.id),
            "attempts_left": MFA_LOGIN_MAX_ATTEMPTS,
        }
        if pending_password_hash is not None:
            challenge_payload["pending_password_hash"] = pending_password_hash
        await redis.setex(
            _mfa_login_challenge_key(challenge_id),
            MFA_LOGIN_CHALLENGE_TTL_SECONDS,
            json.dumps(challenge_payload),
        )
        log_event("auth", log_scope, "mfa_required", user_id=str(user.id))
        return AuthLoginResponse(
            data=MfaLoginRequired(
                challenge_id=challenge_id,
                expires_in_seconds=MFA_LOGIN_CHALLENGE_TTL_SECONDS,
            )
        )

    token = await _issue_auth_token(db=db, user=user, request=request)
    return AuthLoginResponse(data=token)


@router.get(
    "/ws-ticket",
    response_model=WsTicketResponse,
    responses={401: {"model": ErrorResponse}},
)
async def issue_ws_ticket(
    current_user: User = Depends(get_current_user),
) -> WsTicketResponse:
    ticket = create_ws_ticket(str(current_user.id), expires_seconds=WS_TICKET_EXPIRES_SECONDS)
    return WsTicketResponse(
        data=WsTicket(
            ws_ticket=ticket,
            expires_in_seconds=WS_TICKET_EXPIRES_SECONDS,
        )
    )


@router.post(
    "/login",
    response_model=AuthLoginResponse,
    responses={
        401: {"model": ErrorResponse},
        403: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
    },
)
async def login_with_password(
    body: LoginBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _rate: None = Depends(rate_limit_login),
) -> AuthLoginResponse:
    """
    Authenticate with email or username + password and return a JWT access token.

    The identifier can be an email address or username.
    Returns 401 INVALID_CREDENTIALS for both wrong password and unknown identifier
    to prevent user enumeration. Implements account lockout after 5 failed attempts.
    """
    from app.core.security import verify_password
    from app.services.auth import (
        check_account_lockout,
        record_failed_login,
        reset_failed_login_attempts,
    )

    user = await get_user_by_identifier(db, body.identifier)
    if user is None:
        from app.core.security import verify_password as _vp, DUMMY_HASH as _DH
        _vp(body.password, _DH)
        log_event("auth", "login_password", "invalid_credentials",
                  email_hash=hash_email(body.identifier), ip=client_ip(request))
        raise UnauthorizedException(
            message="Invalid username or password.",
            code="INVALID_CREDENTIALS",
        )

    # KNOWN LIMITATION: No cross-account per-IP failed login tracking.
    # Current mitigation: per-user lockout + per-IP rate limiting (10/min).
    # Future: Add Redis counter `failed_login:ip:{ip}` with threshold detection.

    # Check lockout BEFORE verifying password (prevents timing attacks)
    if await check_account_lockout(user):
        locked_minutes = int((user.locked_until - datetime.now(timezone.utc)).total_seconds() / 60)
        await log_security_event(
            db,
            AuditEventTypeEnum.ACCOUNT_LOCKED,
            user_id=user.id,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
            details={"locked_minutes": locked_minutes},
        )
        log_event("auth", "login_password", "locked",
                  user_id=str(user.id), ip=client_ip(request))
        raise UnauthorizedException(
            code="ACCOUNT_LOCKED",
            message=f"Account temporarily locked. Please try again in {locked_minutes} minutes.",
        )

    # Accounts created through Google hold a placeholder hash, never a usable password.
    password_ok = bool(user.hashed_password) and verify_password(body.password, user.hashed_password)
    if not password_ok or not getattr(user, "has_password", True):
        await record_failed_login(db, user)
        await log_security_event(
            db,
            AuditEventTypeEnum.LOGIN_FAILED,
            user_id=user.id,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
            details={"reason": "invalid_password"},
        )
        log_event("auth", "login_password", "invalid_credentials",
                  user_id=str(user.id), ip=client_ip(request))
        raise UnauthorizedException(
            message="Invalid username or password.",
            code="INVALID_CREDENTIALS",
        )

    _raise_if_account_banned(user)

    # Soft-deleted accounts never receive a session: `_issue_auth_token`
    # answers 403 ACCOUNT_PENDING_DELETION with a restore ticket, and MFA
    # accounts only reach it after `/login/mfa` succeeds.
    if user.mfa_enabled:
        return await _mfa_challenge_or_token(
            db=db,
            redis=redis,
            user=user,
            request=request,
            log_scope="login_password",
        )

    await reset_failed_login_attempts(db, user)
    await log_security_event(
        db,
        AuditEventTypeEnum.LOGIN_SUCCESS,
        user_id=user.id,
        ip_address=client_ip(request),
        user_agent=request.headers.get("user-agent"),
    )
    log_event("auth", "login_password", "ok",
              user_id=str(user.id), ip=client_ip(request))
    resp = await _mfa_challenge_or_token(
        db=db,
        redis=redis,
        user=user,
        request=request,
        log_scope="login_password",
    )
    await db.commit()
    return resp


@router.post(
    "/login/mfa",
    response_model=AuthTokenResponse,
    responses={401: {"model": ErrorResponse}, 403: {"model": ErrorResponse}},
)
async def login_with_mfa(
    body: MfaLoginVerifyBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _rate: None = Depends(rate_limit_mfa),
) -> AuthTokenResponse:
    from app.services.auth import record_failed_login, reset_failed_login_attempts

    challenge_key = _mfa_login_challenge_key(body.challenge_id)
    raw_payload = await redis.get(challenge_key)
    if not raw_payload:
        raise UnauthorizedException(
            code="MFA_CHALLENGE_INVALID",
            message="MFA challenge is invalid or expired.",
        )

    try:
        payload = json.loads(raw_payload)
        user_id = uuid.UUID(str(payload.get("user_id")))
        attempts_left = int(payload.get("attempts_left", 0))
    except (TypeError, ValueError, json.JSONDecodeError):
        await redis.delete(challenge_key)
        raise UnauthorizedException(
            code="MFA_CHALLENGE_INVALID",
            message="MFA challenge is invalid or expired.",
        )

    if attempts_left <= 0:
        await redis.delete(challenge_key)
        raise UnauthorizedException(
            code="MFA_CHALLENGE_LOCKED",
            message="MFA challenge was locked. Request a new login challenge.",
        )

    result = await db.execute(
        select(User)
        .options(selectinload(User.profile))
        .where(User.id == user_id)
        .with_for_update()
    )
    user = result.scalar_one_or_none()
    if user is None or not user.mfa_enabled or not user.mfa_secret:
        await redis.delete(challenge_key)
        raise UnauthorizedException(
            code="MFA_NOT_ENABLED",
            message="MFA is not enabled for this account.",
        )
    if is_active_ban(user):
        await redis.delete(challenge_key)
        _raise_if_account_banned(user)
    # Challenges issued before the lock must not allow more guesses. The row lock
    # above keeps parallel guesses from passing this check together.
    await _refuse_mfa_locked(redis, user.id, "login_mfa")

    method = None
    if user.mfa_recovery_codes:
        valid_recovery, remaining = totp_service.verify_recovery_code(body.code, user.mfa_recovery_codes)
        if valid_recovery:
            user.mfa_recovery_codes = remaining
            method = "recovery_code"

    if method is None and totp_service.verify(user.mfa_secret, body.code):
        method = "totp"

    if method is None:
        challenge_attempts_left = await redis.eval(
            _MFA_DECREMENT_ATTEMPTS_LUA,
            1,
            challenge_key,
            str(MFA_LOGIN_CHALLENGE_TTL_SECONDS),
        )
        failures = await redis.incr(_mfa_login_failures_key(user_id))
        await redis.expire(_mfa_login_failures_key(user_id), MFA_LOGIN_LOCK_SECONDS)
        await record_failed_login(db, user)
        await log_security_event(
            db,
            AuditEventTypeEnum.MFA_FAILED,
            user_id=user.id,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
            details={"reason": "invalid_login_mfa_code"},
        )
        if challenge_attempts_left <= 0 or failures >= MFA_LOGIN_MAX_ATTEMPTS:
            raise UnauthorizedException(
                code="MFA_CHALLENGE_LOCKED",
                message="MFA challenge was locked. Request a new login challenge.",
            )
        raise UnauthorizedException(
            code="INVALID_TOTP_CODE",
            message="Invalid verification code.",
        )

    consumed_challenge = await redis_getdel_compat(redis, challenge_key)
    if not consumed_challenge:
        raise UnauthorizedException(
            code="MFA_CHALLENGE_INVALID",
            message="MFA challenge is invalid or expired.",
        )

    pending_password_hash = payload.get("pending_password_hash")
    if isinstance(pending_password_hash, str) and pending_password_hash:
        user.hashed_password = pending_password_hash
        user.has_password = True
        await revoke_refresh_tokens_for_user(db, user_id=user.id)

    await redis.delete(_mfa_login_failures_key(user_id))
    await reset_failed_login_attempts(db, user)
    await log_security_event(
        db,
        AuditEventTypeEnum.MFA_VERIFIED,
        user_id=user.id,
        ip_address=client_ip(request),
        user_agent=request.headers.get("user-agent"),
        details={"method": method, "context": "password_reset" if pending_password_hash else "login"},
    )
    # A pending-deletion account is refused here (403 with a restore ticket),
    # so LOGIN_SUCCESS is recorded only once a session was actually issued.
    token = await _issue_auth_token(db=db, user=user, request=request, mfa_passed=True)
    await log_security_event(
        db,
        AuditEventTypeEnum.LOGIN_SUCCESS,
        user_id=user.id,
        ip_address=client_ip(request),
        user_agent=request.headers.get("user-agent"),
        details={"mfa_method": method},
    )
    await db.commit()
    return AuthTokenResponse(data=token)


@router.get(
    "/check-username",
    response_model=CheckUsernameResponse,
    responses={400: {"model": ErrorResponse}, 429: {"model": ErrorResponse}},
)
async def check_username(
    username: str,
    db: AsyncSession = Depends(get_db),
    _rate: None = Depends(rate_limit_availability),
) -> CheckUsernameResponse:
    """
    Check if a username is available.

    Returns { available: true } if the username can be used,
    { available: false } if it's taken or invalid.
    """
    # First validate format
    is_valid, _ = validate_username(username)
    if not is_valid:
        return CheckUsernameResponse(available=False)

    # Check availability in database
    available = await check_username_availability(db, username)
    return CheckUsernameResponse(available=available)


@router.get(
    "/check-email",
    response_model=CheckEmailResponse,
    responses={400: {"model": ErrorResponse}, 429: {"model": ErrorResponse}},
)
async def check_email(
    email: str,
    db: AsyncSession = Depends(get_db),
    _rate: None = Depends(rate_limit_availability),
) -> CheckEmailResponse:
    """
    Check if an email is available.

    Returns { available: true } if the email can be used,
    { available: false } if it's taken or invalid.
    """
    normalized_email = email.lower().strip()
    if not normalized_email or "@" not in normalized_email:
        return CheckEmailResponse(available=False)

    available = await check_email_availability(db, normalized_email)
    return CheckEmailResponse(available=available)


def verify_bff_secret(request: Request) -> None:
    """Dependency: ensures /auth/token is only callable from the BFF via a shared secret."""
    expected = settings.bff_shared_secret
    if not expected:
        raise ApiException(
            status_code=503,
            code="CONFIG_ERROR",
            message="BFF secret not configured on server",
        )
    actual = request.headers.get("X-BFF-Secret", "")
    if not hmac.compare_digest(actual, expected):
        raise ApiException(
            status_code=403,
            code="FORBIDDEN",
            message="Invalid BFF secret",
        )


def _runtime_requires_bff_exchange_signature() -> bool:
    configured = getattr(settings, "bff_exchange_signing_required", None)
    if configured is not None:
        return bool(configured)
    resolved = getattr(settings, "resolved_runtime_env", None)
    runtime_env = resolved() if callable(resolved) else getattr(settings, "app_env", "development")
    return str(runtime_env).strip().lower() in BFF_EXCHANGE_REQUIRED_ENVS


def _canonical_bff_exchange_payload(body: OAuthProfile) -> bytes:
    payload = {
        "avatar_url": body.avatar_url,
        "email": str(body.email),
        "exchange_audience": body.exchange_audience,
        "exchange_expires_at": body.exchange_expires_at,
        "exchange_issuer": body.exchange_issuer,
        "exchange_nonce": body.exchange_nonce,
        "name": body.name,
        "provider": body.provider,
        "provider_account_id": body.provider_account_id,
    }
    return json.dumps(payload, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def _parse_exchange_expiry(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


async def verify_bff_exchange_payload(body: OAuthProfile, redis: Redis) -> None:
    """Validate the signed BFF OAuth exchange envelope when required or present."""
    signature_fields = (
        body.exchange_issuer,
        body.exchange_audience,
        body.exchange_expires_at,
        body.exchange_nonce,
        body.exchange_signature,
    )
    if not _runtime_requires_bff_exchange_signature() and not any(signature_fields):
        return

    if not all(signature_fields):
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="BFF_EXCHANGE_SIGNATURE_REQUIRED",
            message="Signed BFF exchange payload is required.",
        )

    expected_issuer = getattr(settings, "bff_exchange_issuer", "healthos-bff")
    expected_audience = getattr(settings, "bff_exchange_audience", "healthos-core")
    if body.exchange_issuer != expected_issuer or body.exchange_audience != expected_audience:
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="BFF_EXCHANGE_CLAIMS_INVALID",
            message="BFF exchange issuer or audience is invalid.",
        )

    now = datetime.now(timezone.utc)
    expires_at = _parse_exchange_expiry(body.exchange_expires_at)
    max_age = int(getattr(settings, "bff_exchange_max_age_seconds", 300) or 300)
    if expires_at is None or expires_at <= now or expires_at > now + timedelta(seconds=max_age):
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="BFF_EXCHANGE_EXPIRED",
            message="BFF exchange payload is expired or outside the allowed window.",
        )

    secret = getattr(settings, "bff_shared_secret", "")
    expected_signature = hmac.new(
        secret.encode("utf-8"),
        _canonical_bff_exchange_payload(body),
        hashlib.sha256,
    ).hexdigest()
    if not hmac.compare_digest(body.exchange_signature or "", expected_signature):
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="BFF_EXCHANGE_SIGNATURE_INVALID",
            message="BFF exchange signature is invalid.",
        )

    ttl_seconds = max(1, int((expires_at - now).total_seconds()))
    replay_key = f"{BFF_EXCHANGE_NONCE_PREFIX}{body.exchange_nonce}"
    stored = await redis.set(replay_key, "1", nx=True, ex=ttl_seconds)
    if not stored:
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="BFF_EXCHANGE_REPLAYED",
            message="BFF exchange nonce has already been used.",
        )


async def _resolve_oauth_user_for_token_exchange(
    body: OAuthProfile, db: AsyncSession
) -> User:
    """Find or create the user, or raise the API error that refuses the sign-in.

    Callers must challenge MFA next: a pending-deletion account with MFA is
    returned, because `/login/mfa` hands out its restore ticket once the code
    is right.
    """
    try:
        try:
            return await get_or_create_user_from_oauth(body, db)
        except IntegrityError:
            # A parallel first sign-in created the account, or took the generated username.
            await db.rollback()
            return await get_or_create_user_from_oauth(body, db)
    except UserPendingDeletion as exc:
        await db.rollback()
        pending = (await db.execute(select(User).where(User.id == exc.user_id))).scalar_one_or_none()
        if pending is not None and pending.mfa_enabled:
            return pending
        log_event("auth.oauth", "token_exchange", "account_pending_deletion", provider=body.provider)
        await _raise_pending_deletion_for_id(db, exc.user_id)
        raise  # unreachable: the helper always raises
    except UserBanned as exc:
        await db.rollback()
        log_event("auth.oauth", "token_exchange", "account_banned", provider=body.provider)
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="ACCOUNT_BANNED",
            message="Your account has been banned.",
            details={
                "user_id": str(exc.user_id),
                "banned_until": exc.banned_until.isoformat() if exc.banned_until else None,
            },
        ) from exc


async def _raise_pending_deletion_for_id(db: AsyncSession, user_id: uuid.UUID) -> NoReturn:
    user = (
        await db.execute(select(User).where(User.id == user_id))
    ).scalar_one_or_none()
    if user is None:
        raise UnauthorizedException(code="AUTH_NOT_FOUND", message="User not found.")
    await _raise_pending_deletion(db, user, mfa_passed=False)


def _mobile_oauth_handoff_key(code: str) -> str:
    digest = hashlib.sha256(code.encode("utf-8")).hexdigest()
    return f"{MOBILE_OAUTH_HANDOFF_PREFIX}{digest}"


def _invalid_mobile_oauth_handoff() -> ApiException:
    return ApiException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        code="MOBILE_OAUTH_HANDOFF_INVALID",
        message="The mobile OAuth session expired or was already used.",
    )


def _mobile_oauth_code_challenge(verifier: str) -> str:
    return hashlib.sha256(verifier.encode("utf-8")).hexdigest()


@router.post(
    "/token",
    response_model=AuthLoginResponse,
    responses={401: {"model": ErrorResponse}, 403: {"model": ErrorResponse}, 500: {"model": ErrorResponse}},
)
async def exchange_oauth_profile_for_token(
    body: OAuthProfile,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _bff: None = Depends(verify_bff_secret),
) -> AuthLoginResponse:
    """
    Exchange an OAuth profile (from BFF) for a Core BE JWT.

    Flow:
      1. BFF calls this endpoint after OAuth login succeeds.
      2. Core BE finds or creates a User.
      3. Core BE returns a JWT access token bound to the user.id, or an MFA
         challenge for `/login/mfa` when the account has MFA on.

    Production/staging require the BFF to sign a short-lived exchange envelope.
    Core validates issuer, audience, expiry, nonce replay, and the profile
    fields before minting Core tokens. Provider JWKS verification can replace
    this interim trust boundary later without changing the user-facing flow.
    """
    await verify_bff_exchange_payload(body, redis)
    user = await _resolve_oauth_user_for_token_exchange(body, db)
    resp = await _mfa_challenge_or_token(
        db=db, redis=redis, user=user, request=request, log_scope="token_exchange"
    )
    if isinstance(resp.data, AuthToken):
        log_event("auth.oauth", "token_exchange", "ok",
                  user_id=str(user.id), provider=body.provider)
    await db.commit()
    return resp


@router.post(
    "/google",
    response_model=AuthLoginResponse,
    responses={
        401: {"model": ErrorResponse},
        403: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
        503: {"model": ErrorResponse},
    },
    summary="Sign in or sign up with a Google ID token (Android app)",
)
async def login_with_google(
    body: GoogleSignInBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _rate: None = Depends(rate_limit_login),
) -> AuthLoginResponse:
    """
    Verify the ID token, then find, link by verified email or create the account.

    Answers like `/login`: a token pair, or an MFA challenge when the account
    has MFA on. A pending deletion is 403 with a restore ticket.
    """
    client_id = settings.google_client_id.strip()
    if not client_id:
        raise ApiException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            code="GOOGLE_SIGN_IN_UNAVAILABLE",
            message="Google sign-in is not configured.",
        )
    try:
        profile = await google_identity.verify_google_id_token(
            body.id_token, nonce=body.nonce, client_id=client_id
        )
    except google_identity.GoogleKeysUnavailable as exc:
        log_event("auth.oauth", "google_id_token", "keys_unavailable", ip=client_ip(request))
        raise ApiException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            code="GOOGLE_SIGN_IN_UNAVAILABLE",
            message="Google sign-in is temporarily unavailable.",
        ) from exc
    except google_identity.InvalidGoogleIdToken as exc:
        log_event("auth.oauth", "google_id_token", "rejected", ip=client_ip(request))
        raise UnauthorizedException(
            code="GOOGLE_TOKEN_INVALID",
            message="Google sign-in could not be verified. Please try again.",
        ) from exc

    user = await _resolve_oauth_user_for_token_exchange(profile, db)
    if user.email_verified_at is None and user.email.lower() == profile.email:
        user.email_verified_at = datetime.now(timezone.utc)
    resp = await _mfa_challenge_or_token(
        db=db, redis=redis, user=user, request=request, log_scope="login_google"
    )
    if isinstance(resp.data, AuthToken):
        await log_security_event(
            db,
            AuditEventTypeEnum.LOGIN_SUCCESS,
            user_id=user.id,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
            details={"provider": "google"},
        )
        log_event("auth.oauth", "login_google", "ok", user_id=str(user.id))
    await db.commit()
    return resp


@router.post(
    "/mobile-oauth/handoff",
    response_model=MobileOAuthHandoffResponse,
    responses={403: {"model": ErrorResponse}, 500: {"model": ErrorResponse}},
    summary="Create a one-time mobile OAuth handoff code (BFF-internal)",
)
async def create_mobile_oauth_handoff(
    body: MobileOAuthHandoffBody,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _bff: None = Depends(verify_bff_secret),
) -> MobileOAuthHandoffResponse:
    await verify_bff_exchange_payload(body, redis)
    user = await _resolve_oauth_user_for_token_exchange(body, db)
    await db.commit()

    code = secrets.token_urlsafe(32)
    payload = json.dumps(
        {
            "user_id": str(user.id),
            "provider": body.provider,
            "mobile_state": body.mobile_state,
            "mobile_code_challenge": body.mobile_code_challenge,
        },
        separators=(",", ":"),
    )
    await redis.set(
        _mobile_oauth_handoff_key(code),
        payload,
        ex=MOBILE_OAUTH_HANDOFF_TTL_SECONDS,
    )
    log_event("auth.oauth", "mobile_handoff_created", "ok", provider=body.provider)
    return MobileOAuthHandoffResponse(
        data=MobileOAuthHandoff(
            code=code,
            expires_in_seconds=MOBILE_OAUTH_HANDOFF_TTL_SECONDS,
        ),
    )


@router.post(
    "/mobile-oauth/redeem",
    response_model=AuthLoginResponse,
    responses={401: {"model": ErrorResponse}, 403: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Redeem a one-time mobile OAuth handoff code",
)
async def redeem_mobile_oauth_handoff(
    body: MobileOAuthRedeemBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
) -> AuthLoginResponse:
    """Answer like `/login`: a token pair, or an MFA challenge when the account has MFA on."""
    raw = await redis_getdel_compat(redis, _mobile_oauth_handoff_key(body.code))
    if not raw:
        raise _invalid_mobile_oauth_handoff()

    try:
        payload = json.loads(raw.decode("utf-8") if isinstance(raw, bytes) else raw)
        user_id = uuid.UUID(str(payload.get("user_id")))
        mobile_state = str(payload.get("mobile_state") or "")
        mobile_code_challenge = str(payload.get("mobile_code_challenge") or "")
    except (AttributeError, TypeError, ValueError, json.JSONDecodeError) as exc:
        raise _invalid_mobile_oauth_handoff() from exc
    if not hmac.compare_digest(mobile_state, body.state):
        raise _invalid_mobile_oauth_handoff()
    if not hmac.compare_digest(mobile_code_challenge, _mobile_oauth_code_challenge(body.code_verifier)):
        raise _invalid_mobile_oauth_handoff()

    result = await db.execute(
        select(User).options(selectinload(User.profile)).where(User.id == user_id)
    )
    user = result.scalar_one_or_none()
    if user is None:
        raise _invalid_mobile_oauth_handoff()
    # With MFA on, `/login/mfa` hands out the restore ticket once the code is right.
    if user.deleted_at is not None and not getattr(user, "mfa_enabled", False):
        await _raise_pending_deletion(db, user, mfa_passed=False)

    resp = await _mfa_challenge_or_token(
        db=db, redis=redis, user=user, request=request, log_scope="mobile_handoff_redeemed"
    )
    await db.commit()
    if isinstance(resp.data, AuthToken):
        log_event("auth.oauth", "mobile_handoff_redeemed", "ok", user_id=str(user.id))
    return resp


# ─── B7 P3 — Linked OAuth accounts ──────────────────────────────────────────


@router.get(
    "/oauth/links",
    response_model=OAuthLinkListResponse,
    responses={401: {"model": ErrorResponse}},
    summary="List OAuth providers linked to the current user",
)
async def list_oauth_links(
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> OAuthLinkListResponse:
    links = await oauth_link_svc.list_links(db=db, user_id=current_user.id)
    return OAuthLinkListResponse(data=[OAuthLinkDTO.model_validate(link) for link in links])


@router.post(
    "/oauth/links/attach",
    response_model=OAuthLinkResponse,
    status_code=status.HTTP_201_CREATED,
    responses={
        403: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        409: {"model": ErrorResponse},
    },
    summary="Attach an OAuth provider to a user (BFF-internal; called from settings link flow)",
)
async def attach_oauth_link(
    body: OAuthLinkAttachBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _bff: None = Depends(verify_bff_secret),
) -> OAuthLinkResponse:
    """Server-to-server endpoint guarded by `X-BFF-Secret`.

    The BFF link callback verifies the user's session, decodes the link-state
    cookie, and posts here with the resolved `user_id` + the OAuth profile.
    Core enforces the conflict and last-method invariants.
    """
    await verify_bff_exchange_payload(body.profile, redis)
    user = await db.get(User, body.user_id)
    if user is None:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="User not found.",
        )
    try:
        link, _created = await oauth_link_svc.attach_link(
            db=db,
            user_id=body.user_id,
            provider=body.profile.provider,
            provider_account_id=body.profile.provider_account_id,
            email=body.profile.email,
            display_name=body.profile.name,
            avatar_url=body.profile.avatar_url,
        )
    except OAuthLinkConflict as exc:
        await audit(
            db=db,
            event_type=AuditEventTypeEnum.OAUTH_LINK_REJECTED_CONFLICT,
            user_id=body.user_id,
            request=request,
            details={"provider": exc.provider, "owning_user_id": str(exc.owning_user_id)},
        )
        await db.commit()
        raise ApiException(
            status_code=status.HTTP_409_CONFLICT,
            code="OAUTH_ACCOUNT_ALREADY_LINKED",
            message=(
                f"This {exc.provider} account is already linked to a different user."
            ),
        ) from exc

    await audit(
        db=db,
        event_type=AuditEventTypeEnum.OAUTH_LINK_ADDED,
        user_id=body.user_id,
        request=request,
        details={"provider": link.provider},
    )
    await db.commit()
    return OAuthLinkResponse(data=OAuthLinkDTO.model_validate(link))


@router.delete(
    "/oauth/links/{link_id}",
    status_code=status.HTTP_204_NO_CONTENT,
    responses={
        401: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        409: {"model": ErrorResponse},
    },
    summary="Unlink an OAuth provider (refuses to remove the last sign-in method)",
)
async def remove_oauth_link(
    link_id: uuid.UUID,
    request: Request,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> None:
    try:
        removed = await oauth_link_svc.unlink(db=db, user=current_user, link_id=link_id)
    except LastSignInMethodError as exc:
        raise ApiException(
            status_code=status.HTTP_409_CONFLICT,
            code="LAST_SIGN_IN_METHOD",
            message=(
                "You must set a password before unlinking your only sign-in method."
            ),
        ) from exc

    if not removed:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Linked account not found.",
        )

    await audit(
        db=db,
        event_type=AuditEventTypeEnum.OAUTH_LINK_REMOVED,
        user_id=current_user.id,
        request=request,
        details={"link_id": str(link_id)},
    )
    await db.commit()


@router.post(
    "/request-otp",
    response_model=OtpRequestedResponse,
    responses={
        400: {"model": ErrorResponse},
        403: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
        500: {"model": ErrorResponse},
    },
)
async def request_email_otp(
    body: RequestOtpBody,
    request: Request,
    redis: Redis = Depends(get_redis),
    _rate: None = Depends(rate_limit_otp_request),
) -> OtpRequestedResponse:
    """
    Request a one-time password (OTP) to be sent via email.

    - For **reset_password**: email must belong to an existing account.
    - For **login**: checks user existence; returns generic success if not found (prevents enumeration).
    - For **signup**: email must not already be registered; password is HIBP-checked and hashed before Redis storage.
    - Stores OTP in Redis with a 5-minute TTL.
    - Sends OTP to the given email address via SMTP.
    """
    from app.adapters.database import AsyncSessionLocal

    # Compute cooldown key early so all purpose-specific branches can safely use it.
    cooldown_key = f"auth:otp:cooldown:{body.purpose}:{body.email}"

    existing_user = None
    if body.purpose in {"reset_password", "signup", "login", "delete_account"}:
        async with AsyncSessionLocal() as db:
            result = await db.execute(
                select(User).where(func.lower(User.email) == body.email.lower())
            )
            existing_user = result.scalar_one_or_none()

            if body.purpose == "reset_password" and existing_user is None:
                # Return generic success to prevent email enumeration
                await redis.setex(cooldown_key, 60, "1")  # Prevent email enumeration
                return OtpRequestedResponse(
                    data=OtpRequested(
                        delivery="email",
                        expires_in_seconds=OTP_TTL_SECONDS,
                        otp=None,
                    )
                )

            if body.purpose == "delete_account" and existing_user is None:
                # Same anti-enumeration treatment as reset_password — never
                # tell a stranger whether an email is registered.
                await redis.setex(cooldown_key, 60, "1")
                return OtpRequestedResponse(
                    data=OtpRequested(
                        delivery="email",
                        expires_in_seconds=OTP_TTL_SECONDS,
                        otp=None,
                    )
                )

            if body.purpose == "signup" and existing_user is not None:
                raise ConflictException(
                    code="EMAIL_TAKEN",
                    message="Email already in use.",
                    field_errors={"email": "Email already in use."},
                )
            if body.purpose in {"login", "reset_password"} and existing_user is not None:
                _raise_if_account_banned(existing_user)

    # Per-email cooldown: same semantics as real OTP sends (incl. login probe for unknown email).
    # Enforced before expensive work; fake login success must still set cooldown to limit enumeration.
    if await redis.exists(cooldown_key):
        from app.exceptions import RateLimitException
        raise RateLimitException(
            message="Please wait 60 seconds before requesting a new OTP.",
        )

    if body.purpose == "login" and existing_user is None:
        # Generic success without email — cooldown already enforced and consumed below.
        await redis.setex(cooldown_key, 60, "1")
        return OtpRequestedResponse(
            data=OtpRequested(
                delivery="email",
                expires_in_seconds=OTP_TTL_SECONDS,
                otp=None,
            )
        )

    code = f"{secrets.randbelow(1_000_000):06d}"
    otp_key = f"auth:otp:{body.purpose}:{body.email}"

    # For signup: HIBP-check and hash the password before storing in Redis
    if body.purpose == "signup" and body.username:
        import json

        plaintext_password = body.password or ""
        if plaintext_password:
            is_breached, breach_count = await check_password_breach(plaintext_password)
            if is_breached:
                raise ApiException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    code="PASSWORD_BREACHED",
                    message="This password has been found in data breaches. Please choose a different password.",
                )
            from app.core.security import hash_password
            hashed_pw = hash_password(plaintext_password)
        else:
            hashed_pw = ""

        signup_data = {
            "username": body.username,
            "password": hashed_pw,
            "password_hashed": True,
            "name": body.name or body.email,
        }
        # Signup session lasts 10 minutes (longer than OTP TTL)
        await redis.setex(f"signup:pending:{body.email}", 600, json.dumps(signup_data))

    expires_in_seconds = OTP_TTL_SECONDS

    # Store hashed OTP so plaintext is never recoverable from Redis.
    from app.services.otp import hash_otp_code
    hashed_code = hash_otp_code(code)
    # OTP TTL: 5 minutes (300 s).  Cooldown: 60 s.
    await redis.setex(otp_key, expires_in_seconds, hashed_code)
    await redis.setex(cooldown_key, 60, "1")
    await clear_otp_attempts(redis, body.purpose, body.email)

    email_sent = False
    if _should_skip_otp_email_delivery_for_dev():
        logger.warning(
            "Skipping OTP email delivery because SMTP is not configured in debug runtime",
            extra={"purpose": body.purpose},
        )
    else:
        try:
            await asyncio.to_thread(send_otp_email, body.email, code, body.purpose)
            email_sent = True
        except Exception as exc:  # pragma: no cover - external I/O
            if _can_use_debug_otp_delivery_fallback():
                logger.warning(
                    "OTP email delivery failed in debug runtime; using response OTP echo",
                    extra={"purpose": body.purpose},
                    exc_info=True,
                )
            else:
                # Best-effort cleanup: remove the stored OTP so user can retry
                await redis.delete(otp_key)
                from app.exceptions import ServerException
                raise ServerException(
                    message="Failed to send OTP email. Please try again.",
                ) from exc

    log_event("auth", "otp_request", "ok", email_hash=hash_email(body.email))

    # Best-effort DB audit (hybrid mode): Redis remains source of truth for OTP check.
    # If DB write fails, OTP flow still works via Redis.
    try:
        from app.adapters.database import AsyncSessionLocal

        async with AsyncSessionLocal() as audit_db:
            await cleanup_expired_otps(audit_db, body.email, body.purpose)
            await create_otp_audit_record(
                audit_db,
                email=body.email,
                purpose=body.purpose,
                raw_code=code,
                expires_at=otp_expiry_time(expires_in_seconds),
            )
            await audit_db.commit()
    except Exception:
        logger.exception("Failed to persist OTP audit record", extra={"email": body.email, "purpose": body.purpose})

    return OtpRequestedResponse(
        data=OtpRequested(
            delivery="email",
            expires_in_seconds=expires_in_seconds,
            otp=code if _may_echo_debug_otp(request, email_sent=email_sent) else None,
        )
    )


@router.post(
    "/verify-otp",
    responses={
        200: {"model": DataResponse[AuthToken | MfaLoginRequired | OtpVerified]},
        400: {"model": ErrorResponse},
        403: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        500: {"model": ErrorResponse},
    },
)
async def verify_email_otp(
    body: VerifyOtpBody,
    request: Request,
    redis: Redis = Depends(get_redis),
    db: AsyncSession = Depends(get_db),
    _rate: None = Depends(rate_limit_otp_verify),
):
    """
    Verify an email OTP code.

    - **signup**: creates (or retrieves) the user and returns a JWT access token.
    - **reset_password**: verifies the code, stores a short-lived "verified" marker
      in Redis, and returns ``{ data: { email, next_step: "reset_password" } }``.
      The caller must then call POST /auth/reset-password within 5 minutes.
    """
    key = f"auth:otp:{body.purpose}:{body.email}"
    otp_record = await get_latest_active_otp(db, body.email, body.purpose)
    locked = otp_record is not None and otp_record.attempts_left <= 0
    # Reserve this attempt before reading or comparing the code so parallel
    # guesses cannot all pass a read-only gate.
    attempt = 0 if locked else await reserve_otp_attempt(redis, body.purpose, body.email)
    if locked or otp_attempt_over_limit(attempt):
        await redis.delete(key)
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="OTP_LOCKED",
            message="Too many incorrect OTP attempts. Please request a new code.",
        )

    # Peek (not consume yet) — we need the stored hash to validate before deleting
    stored_hash = await redis.get(key)
    if stored_hash is None:
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="OTP_INVALID",
            message="OTP has expired. Please request a new code.",
        )

    if not otp_hash_matches(stored_hash, body.code):
        if attempt >= OTP_MAX_ATTEMPTS:
            await redis.delete(key)
        if otp_record is not None:
            remaining_attempts = await decrement_attempts(db, otp_record)
            await db.commit()
            if remaining_attempts <= 0:
                await redis.delete(key)
        log_event("auth", "otp_verify", "invalid", email_hash=hash_email(body.email))
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="OTP_INVALID",
            message="Incorrect OTP code.",
        )

    # Atomically consume the OTP — GETDEL prevents two concurrent requests from
    # both reading the valid hash before either deletes it (TOCTOU).
    consumed = await redis_getdel_compat(redis, key)
    if consumed is None:
        # Another concurrent request consumed the OTP first
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="OTP_INVALID",
            message="OTP has already been used. Please request a new code.",
        )
    if otp_record is not None:
        await mark_otp_consumed(db, otp_record)
    await clear_otp_attempts(redis, body.purpose, body.email)

    # ── reset_password: verify only — issue single-use reset ticket ─────────
    if body.purpose == "reset_password":
        result = await db.execute(select(User).where(func.lower(User.email) == body.email.lower()))
        user = result.scalar_one_or_none()
        if user is None:
            raise NotFoundException(
                resource="Email",
                message="No account found with this email.",
                code="ACCOUNT_NOT_FOUND_EMAIL",
            )
        _raise_if_account_banned(user)
        ticket = secrets.token_urlsafe(32)
        await redis.setex(_reset_ticket_key(ticket), OTP_TTL_SECONDS, body.email.lower())
        await db.commit()
        return OtpVerifiedResponse(
            data=OtpVerified(
                email=body.email,
                next_step="reset_password",
                reset_token=ticket,
            )
        )

    if body.purpose == "delete_account":
        result = await db.execute(
            select(User).where(func.lower(User.email) == body.email.lower())
        )
        user = result.scalar_one_or_none()
        if user is None:
            raise NotFoundException(
                resource="Email",
                message="No account found with this email.",
                code="ACCOUNT_NOT_FOUND_EMAIL",
            )
        _raise_if_account_banned(user)
        verified_key = f"auth:otp:delete_account_verified:{user.email}"
        await redis.setex(verified_key, OTP_TTL_SECONDS, "1")
        await db.commit()
        return OtpVerifiedResponse(
            data=OtpVerified(email=user.email, next_step="delete_account")
        )

    # ── login: verify OTP for existing user, honor TOTP if enabled ────────
    if body.purpose == "login":
        result = await db.execute(
            select(User)
            .options(selectinload(User.profile))
            .where(func.lower(User.email) == body.email.lower())
        )
        user = result.scalar_one_or_none()
        if user is None:
            raise UnauthorizedException(
                message="No account found with this email.",
                code="INVALID_CREDENTIALS",
            )
        _raise_if_account_banned(user)
        if user.email_verified_at is None:
            user.email_verified_at = datetime.now(timezone.utc)
        resp = await _mfa_challenge_or_token(
            db=db,
            redis=redis,
            user=user,
            request=request,
            log_scope="otp_verify",
        )
        if isinstance(resp.data, AuthToken):
            log_event("auth", "otp_verify", "ok", user_id=str(user.id))
        await db.commit()
        return resp

    # ── signup: create / fetch user and issue JWT ────────────────────────────

    # Read signup data from Redis (stored by request-otp)
    signup_key = f"signup:pending:{body.email}"
    signup_data_raw = await redis.get(signup_key)

    if signup_data_raw is None and body.purpose == "signup":
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="SESSION_EXPIRED",
            message="Registration session expired. Please register again.",
        )

    # Parse signup data from Redis
    signup_data: dict = {}
    if signup_data_raw:
        import json
        try:
            signup_data = json.loads(signup_data_raw)
        except json.JSONDecodeError:
            pass

    # Get username and password from Redis (not request body)
    username = signup_data.get("username")
    password = signup_data.get("password")
    password_hashed = signup_data.get("password_hashed", False)
    name = signup_data.get("name", body.email)

    synthetic_profile = OAuthProfile(
        provider="otp",
        provider_account_id=body.email,
        email=body.email,
        name=name,
        avatar_url=None,
    )
    try:
        user = await get_or_create_user_from_oauth(synthetic_profile, db)
    except IntegrityError:
        # Race condition: two simultaneous signups for the same email.
        # Rollback and fetch the now-existing user.
        await db.rollback()
        from sqlalchemy import select as _select
        result = await db.execute(
            _select(User)
            .options(selectinload(User.profile))
            .where(func.lower(User.email) == body.email.lower())
        )

        user = result.scalar_one()
    except UserPendingDeletion as exc:
        await db.rollback()
        await _raise_pending_deletion_for_id(db, exc.user_id)
        raise  # unreachable: the helper always raises
    except UserBanned as exc:
        await db.rollback()
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code="ACCOUNT_BANNED",
            message="Your account has been banned.",
            details={
                "user_id": str(exc.user_id),
                "banned_until": exc.banned_until.isoformat() if exc.banned_until else None,
            },
        ) from exc
    except Exception as exc:
        from app.exceptions import ServerException
        raise ServerException(
            message="Failed to create account. Please try again.",
        ) from exc

    # Set password (already bcrypt-hashed from request-otp step) and username.
    # `has_password=True` flips the OAuth-only protection off so account
    # deletion / unlink-last-method paths use the password identity check.
    if password:
        if password_hashed:
            user.hashed_password = password
        else:
            from app.core.security import hash_password
            user.hashed_password = hash_password(password)
        user.has_password = True

    # Mark email as verified since OTP confirms ownership
    if user.email_verified_at is None:
        user.email_verified_at = datetime.now(timezone.utc)

    if username:
        user.username = username.lower().strip()

    if name and name != body.email:
        user.display_name = name

    try:
        await db.flush()
    except IntegrityError as exc:
        await db.rollback()
        # Username collision: another user registered the same username between
        # OTP issuance and verification. Return a descriptive 409 rather than 500.
        if "username" in str(exc.orig).lower() or "users_username_key" in str(exc.orig).lower():
            raise ConflictException(
                code="USERNAME_TAKEN",
                message="Username already taken.",
                field_errors={"username": "Username already taken."},
            ) from exc
        raise ConflictException(
            code="CONFLICT",
            message="Data conflict. Please try again.",
        ) from exc

    token = await _issue_auth_token(db=db, user=user, request=request)
    await db.commit()
    if signup_data_raw:
        await redis.delete(signup_key)
    return AuthTokenResponse(data=token)


@router.post(
    "/reset-password",
    response_model=AuthLoginResponse,
    responses={
        400: {"model": ErrorResponse},
        403: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
        500: {"model": ErrorResponse},
    },
)
async def reset_password(
    body: ResetPasswordBody,
    request: Request,
    redis: Redis = Depends(get_redis),
    db: AsyncSession = Depends(get_db),
    _rate: None = Depends(rate_limit_password_reset),
) -> AuthLoginResponse:
    """
    Complete a password-reset flow.

    Requires the single-use reset_token returned by POST /auth/verify-otp with
    purpose='reset_password'. For MFA-enabled accounts, returns an MFA challenge
    and applies the new password only when POST /auth/login/mfa succeeds.
    """
    ticket_key = _reset_ticket_key(body.reset_token)
    stored_email = _decode_redis_str(await redis.get(ticket_key))
    if stored_email is None or stored_email.lower() != body.email.lower():
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="RESET_TOKEN_INVALID",
            message="Reset token is invalid or expired. Please verify your OTP again.",
        )

    from app.core.security import hash_password

    # HIBP check before allowing a potentially breached password to be set
    is_breached, _ = await check_password_breach(body.new_password)
    if is_breached:
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="PASSWORD_BREACHED",
            message="This password has been found in data breaches. Please choose a different password.",
        )

    result = await db.execute(
        select(User)
        .options(selectinload(User.profile))
        .where(func.lower(User.email) == body.email.lower())
    )
    user = result.scalar_one_or_none()
    if user is None:
        raise NotFoundException(
            resource="Email",
            message="No account found with this email.",
            code="ACCOUNT_NOT_FOUND_EMAIL",
        )
    _raise_if_account_banned(user)

    consumed_email = _decode_redis_str(await redis_getdel_compat(redis, ticket_key))
    if consumed_email is None or consumed_email.lower() != body.email.lower():
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="RESET_TOKEN_INVALID",
            message="Reset token is invalid or expired. Please verify your OTP again.",
        )

    new_hash = hash_password(body.new_password)
    if getattr(user, "mfa_enabled", False):
        return await _mfa_challenge_or_token(
            db=db,
            redis=redis,
            user=user,
            request=request,
            pending_password_hash=new_hash,
            log_scope="reset_password",
        )

    user.hashed_password = new_hash
    user.has_password = True
    # Access tokens issued before this moment stop working too, not only the refresh tokens.
    user.tokens_invalidated_at = datetime.now(timezone.utc)
    await revoke_refresh_tokens_for_user(db, user_id=user.id)
    token = await _issue_auth_token(db=db, user=user, request=request)
    await db.commit()
    return AuthLoginResponse(data=token)


@router.post(
    "/change-password",
    response_model=AuthTokenResponse,
    responses={
        400: {"model": ErrorResponse},
        401: {"model": ErrorResponse},
        422: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
    },
    summary="Change the signed-in user's password; other sessions are signed out.",
)
async def change_password(
    body: ChangePasswordBody,
    request: Request,
    credentials: HTTPAuthorizationCredentials | None = Depends(http_bearer),
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
    redis: Redis = Depends(get_redis),
    _rate: None = Depends(rate_limit_password_change),
) -> AuthTokenResponse:
    """
    Verifies the current password, rejects breached or unchanged passwords, then stores the new hash, revokes every
    access and refresh token of the account and returns a fresh token pair for this device.

    A wrong current password is 400 (not 401), so clients do not mistake it for an expired session. Accounts that
    only sign in with Google have no password yet: they get 400 PASSWORD_NOT_SET and set one through the reset flow.
    """
    from app.core.security import hash_password, verify_password

    user = (
        await db.execute(select(User).options(selectinload(User.profile)).where(User.id == current_user.id))
    ).scalar_one()
    if not user.hashed_password or not getattr(user, "has_password", True):
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="PASSWORD_NOT_SET",
            message="This account has no password yet. Use 'Forgot password' to set one.",
        )
    if not verify_password(body.current_password, user.hashed_password):
        await log_security_event(
            db,
            AuditEventTypeEnum.LOGIN_FAILED,
            user_id=user.id,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
            details={"reason": "change_password_wrong_current"},
        )
        await db.commit()
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="CURRENT_PASSWORD_INVALID",
            message="The current password is incorrect.",
        )
    if verify_password(body.new_password, user.hashed_password):
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="PASSWORD_UNCHANGED",
            message="The new password must differ from the current one.",
        )
    is_breached, _ = await check_password_breach(body.new_password)
    if is_breached:
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="PASSWORD_BREACHED",
            message="This password has been found in data breaches. Please choose a different password.",
        )

    user.hashed_password = hash_password(body.new_password)
    # Refresh tokens alone are not enough: other devices could keep using their access token until it expires.
    user.tokens_invalidated_at = datetime.now(timezone.utc)
    await revoke_refresh_tokens_for_user(db, user_id=user.id)
    await log_security_event(
        db,
        AuditEventTypeEnum.PASSWORD_CHANGED,
        user_id=user.id,
        ip_address=client_ip(request),
        user_agent=request.headers.get("user-agent"),
    )
    token = await _issue_auth_token(db=db, user=user, request=request)
    if credentials is not None:
        await revoke_token(credentials.credentials, redis)
    await db.commit()
    return AuthTokenResponse(data=token)


@router.post(
    "/check-password-breach",
    responses={410: {"model": ErrorResponse}},
    deprecated=True,
)
async def check_password_breach_endpoint() -> None:
    """
    Removed — use ``GET /auth/check-password-breach/range/{prefix}`` instead.
    """
    raise ApiException(
        status_code=status.HTTP_410_GONE,
        code="ENDPOINT_GONE",
        message="Endpoint gone — use GET /v1/auth/check-password-breach/range/{prefix} (HIBP k-anonymity).",
    )


@router.get(
    "/check-password-breach/range/{prefix}",
    response_class=PlainTextResponse,
    responses={
        200: {"content": {"text/plain": {}}},
        400: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
        502: {"model": ErrorResponse},
    },
)
async def check_password_breach_range_endpoint(
    prefix: str,
    _rate: None = Depends(rate_limit_pwned_check),
) -> PlainTextResponse:
    """
    Proxy to the HaveIBeenPwned range API for client-side k-anonymity.

    The browser computes ``SHA1(password).upper()`` locally, sends only the
    first 5 hex characters, and matches the suffix against the returned list
    in-process. This guarantees the plaintext password never leaves the
    browser, transits the BFF, or appears in a backend log.
    """
    import re
    import httpx

    if not re.fullmatch(r"[0-9A-Fa-f]{5}", prefix):
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="INVALID_PREFIX",
            message="Prefix must be exactly 5 hexadecimal characters.",
        )

    upstream_url = f"https://api.pwnedpasswords.com/range/{prefix.upper()}"
    try:
        async with httpx.AsyncClient(timeout=10.0) as client:
            upstream = await client.get(
                upstream_url,
                headers={"User-Agent": "HealthOS-Auth"},
            )
    except Exception:
        raise ApiException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            code="UPSTREAM_ERROR",
            message="HIBP service unavailable.",
        )

    if upstream.status_code != 200:
        raise ApiException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            code="UPSTREAM_ERROR",
            message="HIBP service returned an unexpected status.",
        )

    return PlainTextResponse(content=upstream.text)


@router.get(
    "/me",
    response_model=CurrentUserResponse,
    responses={401: {"model": ErrorResponse}},
)
async def get_me(
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> CurrentUserResponse:
    """Return the currently authenticated user."""
    roles, permissions = await _rbac_snapshot(db, current_user.id)
    return CurrentUserResponse(
        data=CurrentUser(
            id=str(current_user.id),
            email=current_user.email,
            username=current_user.username,
            display_name=current_user.display_name,
            avatar_url=serialize_avatar_url(current_user.id, current_user.profile.avatar_url)
            if current_user.profile is not None
            else None,
            onboarding_status=current_user.onboarding_status,
            onboarding_completed_at=current_user.onboarding_completed_at.isoformat()
            if current_user.onboarding_completed_at
            else None,
            roles=roles,
            permissions=permissions,
        )
    )


from fastapi.security import HTTPAuthorizationCredentials


@router.post(
    "/refresh",
    response_model=AuthTokenResponse,
    responses={401: {"model": ErrorResponse}, 403: {"model": ErrorResponse}},
)
async def refresh_access_token(
    body: RefreshTokenBody,
    request: Request,
    db: AsyncSession = Depends(get_db),
) -> AuthTokenResponse:
    try:
        user, next_refresh_token = await rotate_refresh_token(
            db,
            refresh_token=body.refresh_token,
            ip_address=client_ip(request),
            user_agent=request.headers.get("user-agent"),
        )
    except RefreshTokenUserBannedError as exc:
        await db.commit()
        raise ApiException(
            status_code=status.HTTP_403_FORBIDDEN,
            code=exc.code,
            message=exc.message,
        ) from exc
    except RefreshTokenReuseError as exc:
        await db.commit()
        raise UnauthorizedException(code=exc.code, message=exc.message)
    except RefreshTokenError as exc:
        await db.commit()
        raise UnauthorizedException(code=exc.code, message=exc.message)

    _raise_if_account_banned(user)
    access_token = create_user_access_token(user)
    roles, permissions = await _rbac_snapshot(db, user.id)
    token = AuthToken(
        access_token=access_token,
        refresh_token=next_refresh_token,
        user_id=str(user.id),
        email=user.email,
        username=user.username,
        display_name=user.display_name,
        avatar_url=serialize_avatar_url(user.id, user.profile.avatar_url) if user.profile is not None else None,
        onboarding_status=user.onboarding_status,
        roles=roles,
        permissions=permissions,
    )
    await db.commit()
    return AuthTokenResponse(data=token)


@router.post(
    "/logout",
    responses={200: {"model": dict}},
)
async def logout(
    body: LogoutBody | None = None,
    credentials: HTTPAuthorizationCredentials | None = Depends(http_bearer),
    redis: Redis = Depends(get_redis),
    db: AsyncSession = Depends(get_db),
) -> dict:
    """Revoke the current JWT by adding its jti to the Redis blacklist.

    Idempotent — returns 200 even if the token is already revoked or expired.
    Does not require a valid session (no get_current_user dependency) so retry
    after network failure still succeeds.
    """
    if body and body.refresh_token:
        await revoke_refresh_token(db, refresh_token=body.refresh_token)
    if credentials and credentials.credentials:
        await revoke_token(credentials.credentials, redis)
    await db.commit()
    return {"data": {"success": True}}
