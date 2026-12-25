"""Soft-deleted accounts: sign-in flows hand out a single-use restore ticket,
never a session, and only the restore endpoint accepts that ticket."""
from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException
from fastapi.security import HTTPAuthorizationCredentials
from jose import JWTError

from app.api.v1.endpoints import auth as auth_ep
from app.api.v1.endpoints import users as users_ep
from app.core import security
from app.core.security import (
    JWT_BLACKLIST_PREFIX,
    create_access_token,
    create_restore_ticket,
    decode_token_with_type,
    get_current_user_for_restore,
)
from app.services import refresh_tokens
from app.services.refresh_tokens import RefreshTokenError
from tests.api.v1.test_auth_refresh import _make_grace_fixture


def _deleted_user(*, mfa_enabled: bool = False, purge_in: timedelta = timedelta(days=29)) -> SimpleNamespace:
    now = datetime.now(timezone.utc)
    return SimpleNamespace(
        id=uuid.uuid4(),
        email="pending@example.com",
        username="pending",
        display_name="Pending User",
        onboarding_status="completed",
        profile=SimpleNamespace(avatar_url=None),
        deleted_at=now - timedelta(days=1),
        purge_at=now + purge_in,
        deletion_reason=None,
        mfa_enabled=mfa_enabled,
        banned_at=None,
        banned_until=None,
        tokens_invalidated_at=now - timedelta(days=1, seconds=5),
        hashed_password="old-hash",
        has_password=True,
    )


class _Db:
    def __init__(self, user=None) -> None:
        self.user = user
        self.commit = AsyncMock()
        self.rollback = AsyncMock()
        self.flush = AsyncMock()

    async def execute(self, _stmt):
        user = self.user

        class _Result:
            def scalar_one_or_none(self_inner):
                return user

        return _Result()


class _Redis:
    def __init__(self) -> None:
        self.values: dict[str, str] = {}

    async def exists(self, key: str) -> int:
        return int(key in self.values)

    async def setex(self, key: str, _ttl: int, value: str) -> None:
        self.values[key] = value

    async def set(self, key: str, value: str, *, ex: int | None = None, nx: bool = False):
        if nx and key in self.values:
            return None
        self.values[key] = value
        return True

    async def delete(self, key):
        self.values.pop(key, None)

    async def get(self, key: str):
        return self.values.get(key)

    async def getdel(self, key: str):
        return self.values.pop(key, None)


def _creds(token: str) -> HTTPAuthorizationCredentials:
    return HTTPAuthorizationCredentials(scheme="Bearer", credentials=token)


# ── restore ticket shape ─────────────────────────────────────────────────────

def test_restore_ticket_is_rejected_by_access_endpoints():
    ticket = create_restore_ticket(uuid.uuid4())
    claims = decode_token_with_type(ticket, expected_type="restore_ticket")
    assert claims["typ"] == "restore_ticket"
    assert claims["jti"]
    assert claims["exp"] - claims["iat"] <= 15 * 60
    with pytest.raises(JWTError):
        decode_token_with_type(ticket, expected_type="access")


# ── session issuance gate ────────────────────────────────────────────────────

@pytest.mark.asyncio
async def test_pending_deletion_gets_restore_ticket_instead_of_session(monkeypatch):
    issued = AsyncMock()
    monkeypatch.setattr(auth_ep, "issue_refresh_token", issued)
    user = _deleted_user()
    db = _Db(user)

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep._issue_auth_token(db=db, user=user, request=None)

    detail = exc_info.value.detail
    assert exc_info.value.status_code == 403
    assert detail["code"] == "ACCOUNT_PENDING_DELETION"
    ticket = detail["details"]["restore_ticket"]
    assert decode_token_with_type(ticket, expected_type="restore_ticket")["sub"] == str(user.id)
    assert detail["details"]["purge_at"] == user.purge_at.isoformat()
    issued.assert_not_awaited()
    db.commit.assert_awaited()


@pytest.mark.asyncio
async def test_mfa_account_gets_no_restore_ticket_before_mfa(monkeypatch):
    monkeypatch.setattr(auth_ep, "issue_refresh_token", AsyncMock())
    user = _deleted_user(mfa_enabled=True)

    with pytest.raises(HTTPException) as before_mfa:
        await auth_ep._issue_auth_token(db=_Db(user), user=user, request=None)
    assert "restore_ticket" not in before_mfa.value.detail["details"]
    assert before_mfa.value.detail["details"]["restore_requires_mfa"] is True

    with pytest.raises(HTTPException) as after_mfa:
        await auth_ep._issue_auth_token(db=_Db(user), user=user, request=None, mfa_passed=True)
    assert after_mfa.value.detail["details"]["restore_ticket"]


@pytest.mark.asyncio
async def test_password_login_challenges_mfa_before_any_restore_ticket():
    user = _deleted_user(mfa_enabled=True)
    redis = _Redis()

    response = await auth_ep._mfa_challenge_or_token(
        db=_Db(user), redis=redis, user=user, request=SimpleNamespace(headers={}, client=None),
    )

    assert response.data.challenge_id
    assert not hasattr(response.data, "access_token")


@pytest.mark.asyncio
async def test_closed_restore_window_reports_account_deleted(monkeypatch):
    monkeypatch.setattr(auth_ep, "issue_refresh_token", AsyncMock())
    user = _deleted_user(purge_in=timedelta(seconds=-1))

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep._issue_auth_token(db=_Db(user), user=user, request=None)

    assert exc_info.value.detail["code"] == "ACCOUNT_DELETED"
    assert exc_info.value.detail["details"] is None


@pytest.mark.asyncio
async def test_reset_password_keeps_new_password_for_pending_deletion(monkeypatch):
    monkeypatch.setattr(auth_ep, "check_password_breach", AsyncMock(return_value=(False, 0)))
    monkeypatch.setattr(auth_ep, "revoke_refresh_tokens_for_user", AsyncMock())
    monkeypatch.setattr(auth_ep, "issue_refresh_token", AsyncMock())
    user = _deleted_user()
    db = _Db(user)
    redis = _Redis()
    reset_token = "r" * 32
    await redis.setex(auth_ep._reset_ticket_key(reset_token), 300, user.email)

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep.reset_password(
            body=auth_ep.ResetPasswordBody(
                email=user.email, new_password="Correct-Horse-Battery-9", reset_token=reset_token
            ),
            request=SimpleNamespace(headers={}, client=None),
            redis=redis,
            db=db,
        )

    assert exc_info.value.detail["code"] == "ACCOUNT_PENDING_DELETION"
    assert user.hashed_password != "old-hash"
    db.commit.assert_awaited()
    assert exc_info.value.detail["details"]["restore_ticket"]


# ── refresh rotation ─────────────────────────────────────────────────────────

@pytest.mark.asyncio
async def test_refresh_rotation_refused_for_pending_deletion_standard_branch(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])
    db, _old, successor, _old_plain, succ_plain = _make_grace_fixture(clock)
    db.user.deleted_at = t0

    with pytest.raises(RefreshTokenError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=succ_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
        )
    assert successor.revoked_at is not None


@pytest.mark.asyncio
async def test_refresh_rotation_refused_for_pending_deletion_grace_branch(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])
    db, _old, _successor, old_plain, _succ = _make_grace_fixture(clock)
    db.user.deleted_at = t0
    clock[0] = t0 + timedelta(seconds=10)

    with pytest.raises(RefreshTokenError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
        )
    assert db.added == []


def test_refresh_session_created_before_token_cutoff_is_refused():
    now = datetime.now(timezone.utc)
    user = SimpleNamespace(deleted_at=None, tokens_invalidated_at=now)
    old = SimpleNamespace(created_at=now - timedelta(minutes=1))
    fresh = SimpleNamespace(created_at=now + timedelta(seconds=1))
    assert refresh_tokens._account_refuses_refresh(user, old)
    assert not refresh_tokens._account_refuses_refresh(user, fresh)


# ── restore endpoint ─────────────────────────────────────────────────────────

@pytest.mark.asyncio
async def test_restore_ticket_restores_once_then_is_burned(monkeypatch):
    user = _deleted_user()
    db = _Db(user)
    redis = _Redis()
    monkeypatch.setattr(users_ep, "audit", AsyncMock())
    ticket = create_restore_ticket(user.id)

    caller = await get_current_user_for_restore(credentials=_creds(ticket), db=db, redis=redis)
    response = await users_ep.restore_account(
        request=SimpleNamespace(headers={}, client=None), caller=caller, db=db, redis=redis
    )

    assert response == {"data": {"status": "active"}}
    assert user.deleted_at is None and user.purge_at is None
    jti = decode_token_with_type(ticket, expected_type="restore_ticket")["jti"]
    assert f"{JWT_BLACKLIST_PREFIX}{jti}" in redis.values
    db.commit.assert_awaited_once()

    with pytest.raises(HTTPException) as second:
        await get_current_user_for_restore(credentials=_creds(ticket), db=db, redis=redis)
    assert second.value.status_code == 401
    assert second.value.detail["code"] == "AUTH_TOKEN_REVOKED"


@pytest.mark.asyncio
async def test_restore_refuses_access_token_from_before_deletion():
    user = _deleted_user()
    stale = create_access_token(str(user.id))
    user.tokens_invalidated_at = datetime.now(timezone.utc) + timedelta(seconds=5)

    with pytest.raises(HTTPException) as exc_info:
        await get_current_user_for_restore(credentials=_creds(stale), db=_Db(user), redis=_Redis())

    assert exc_info.value.detail["code"] == "AUTH_TOKEN_REVOKED"


@pytest.mark.asyncio
async def test_restore_rejects_other_token_types():
    ws_ticket = security.create_ws_ticket(str(uuid.uuid4()))
    with pytest.raises(HTTPException) as exc_info:
        await get_current_user_for_restore(credentials=_creds(ws_ticket), db=_Db(None), redis=_Redis())
    assert exc_info.value.detail["code"] == "AUTH_INVALID_TOKEN"


@pytest.mark.asyncio
async def test_restore_after_purge_deadline_is_refused(monkeypatch):
    user = _deleted_user(purge_in=timedelta(seconds=-1))
    db = _Db(user)
    redis = _Redis()
    monkeypatch.setattr(users_ep, "audit", AsyncMock())
    caller = await get_current_user_for_restore(
        credentials=_creds(create_restore_ticket(user.id)), db=db, redis=redis
    )

    with pytest.raises(HTTPException) as exc_info:
        await users_ep.restore_account(
            request=SimpleNamespace(headers={}, client=None), caller=caller, db=db, redis=redis
        )

    assert exc_info.value.detail["code"] == "ACCOUNT_DELETED"
    assert user.deleted_at is not None
    db.commit.assert_not_awaited()


@pytest.mark.asyncio
async def test_concurrent_restores_with_one_ticket_restore_only_once(monkeypatch):
    user = _deleted_user()
    db = _Db(user)
    redis = _Redis()
    audit_mock = AsyncMock()
    monkeypatch.setattr(users_ep, "audit", audit_mock)
    ticket = create_restore_ticket(user.id)

    # Both requests pass the blacklist check before either burns the ticket.
    first = await get_current_user_for_restore(credentials=_creds(ticket), db=db, redis=redis)
    second = await get_current_user_for_restore(credentials=_creds(ticket), db=db, redis=redis)

    response = await users_ep.restore_account(
        request=SimpleNamespace(headers={}, client=None), caller=first, db=db, redis=redis
    )
    assert response == {"data": {"status": "active"}}

    # In a real race both requests load the user before either commits, so the
    # second still sees a pending deletion; reproduce that interleaving.
    user.deleted_at = datetime.now(timezone.utc)
    with pytest.raises(HTTPException) as replay:
        await users_ep.restore_account(
            request=SimpleNamespace(headers={}, client=None), caller=second, db=db, redis=redis
        )
    assert replay.value.status_code == 401
    assert replay.value.detail["code"] == "AUTH_TOKEN_REVOKED"
    audit_mock.assert_awaited_once()
    db.commit.assert_awaited_once()


@pytest.mark.asyncio
async def test_mfa_login_for_pending_deletion_records_no_login_success(monkeypatch):
    import json

    from app.models.audit import AuditEventTypeEnum
    from app.schemas.auth import MfaLoginVerifyBody
    from app.services import auth as auth_svc

    user = _deleted_user(mfa_enabled=True)
    user.mfa_secret = "secret"
    user.mfa_recovery_codes = None
    db = _Db(user)
    redis = _Redis()
    challenge_id = "challenge-1"
    redis.values[auth_ep._mfa_login_challenge_key(challenge_id)] = json.dumps(
        {"user_id": str(user.id), "attempts_left": 3}
    )
    events: list[object] = []

    async def _record_event(_db, event_type, **_kwargs):
        events.append(event_type)

    monkeypatch.setattr(auth_ep, "log_security_event", _record_event)
    monkeypatch.setattr(auth_ep.totp_service, "verify", lambda *_args: True)
    monkeypatch.setattr(auth_svc, "reset_failed_login_attempts", AsyncMock())
    monkeypatch.setattr(auth_ep, "issue_refresh_token", AsyncMock())

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep.login_with_mfa(
            body=MfaLoginVerifyBody(challenge_id=challenge_id, code="123456"),
            request=SimpleNamespace(headers={}, client=SimpleNamespace(host="203.0.113.7")),
            db=db,
            redis=redis,
        )

    assert exc_info.value.status_code == 403
    assert exc_info.value.detail["code"] == "ACCOUNT_PENDING_DELETION"
    assert exc_info.value.detail["details"]["restore_ticket"]
    assert AuditEventTypeEnum.MFA_VERIFIED in events
    assert AuditEventTypeEnum.LOGIN_SUCCESS not in events
