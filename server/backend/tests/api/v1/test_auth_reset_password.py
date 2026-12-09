from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest

from app.api.v1.endpoints import auth as auth_endpoints
from app.exceptions import ApiException, NotFoundException
from app.main import app
from app.schemas.auth import AuthToken, MfaLoginRequired, ResetPasswordBody


class _FakeResult:
    def __init__(self, value):
        self._value = value

    def scalar_one_or_none(self):
        return self._value


class _FakeDb:
    def __init__(self, user):
        self.user = user
        self.commits = 0

    async def execute(self, _stmt):
        return _FakeResult(self.user)

    async def commit(self):
        self.commits += 1


class _FakeRedis:
    def __init__(self):
        self.values: dict[str, str] = {}
        self.ttls: dict[str, int] = {}

    async def get(self, key: str):
        return self.values.get(key)

    async def getdel(self, key: str):
        self.ttls.pop(key, None)
        return self.values.pop(key, None)

    async def setex(self, key: str, ttl: int, value: str):
        self.values[key] = value
        self.ttls[key] = ttl

    async def delete(self, key: str):
        self.ttls.pop(key, None)
        self.values.pop(key, None)

    async def ttl(self, key: str):
        return self.ttls.get(key, -1)


DEFAULT_TICKET = "reset-ticket-abcdef1234567890"


def _body(
    email: str = "reset@example.com",
    reset_token: str = DEFAULT_TICKET,
) -> ResetPasswordBody:
    return ResetPasswordBody(
        email=email,
        new_password="NewStrongPass!234",
        reset_token=reset_token,
    )


def _request():
    return SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={"user-agent": "pytest"})


def _user(email: str = "reset@example.com", *, mfa_enabled: bool = False):
    return SimpleNamespace(
        id=uuid.uuid4(),
        email=email,
        username="reset_user",
        display_name="Reset User",
        profile=SimpleNamespace(avatar_url=None),
        hashed_password="old-hash",
        has_password=True,
        banned_at=None,
        banned_until=None,
        mfa_enabled=mfa_enabled,
        mfa_secret="totp-secret" if mfa_enabled else None,
        mfa_recovery_codes=["recovery"] if mfa_enabled else None,
    )


def _token(user) -> AuthToken:
    return AuthToken(
        access_token="access-token",
        refresh_token="refresh-token",
        user_id=str(user.id),
        email=user.email,
        username=user.username,
        display_name=user.display_name,
    )


def _seed_ticket(redis: _FakeRedis, email: str = "reset@example.com", ticket: str = DEFAULT_TICKET) -> str:
    key = auth_endpoints._reset_ticket_key(ticket)
    redis.values[key] = email.lower()
    return key


@pytest.mark.asyncio
async def test_reset_password_breached_password_keeps_ticket(monkeypatch):
    redis = _FakeRedis()
    ticket_key = _seed_ticket(redis)

    async def _breached(_password):
        return True, 42

    monkeypatch.setattr(auth_endpoints, "check_password_breach", _breached)

    with pytest.raises(ApiException) as exc_info:
        await auth_endpoints.reset_password(
            body=_body(),
            request=_request(),
            redis=redis,
            db=_FakeDb(_user()),
            _rate=None,
        )

    assert exc_info.value.detail["code"] == "PASSWORD_BREACHED"
    assert redis.values[ticket_key] == "reset@example.com"


@pytest.mark.asyncio
async def test_reset_password_missing_user_keeps_ticket(monkeypatch):
    redis = _FakeRedis()
    ticket_key = _seed_ticket(redis, email="missing@example.com")

    async def _not_breached(_password):
        return False, 0

    monkeypatch.setattr(auth_endpoints, "check_password_breach", _not_breached)

    with pytest.raises(NotFoundException):
        await auth_endpoints.reset_password(
            body=_body("missing@example.com"),
            request=_request(),
            redis=redis,
            db=_FakeDb(None),
            _rate=None,
        )

    assert redis.values[ticket_key] == "missing@example.com"


@pytest.mark.asyncio
async def test_reset_password_rejects_missing_or_mismatched_ticket(monkeypatch):
    redis = _FakeRedis()
    _seed_ticket(redis, email="victim@example.com")

    with pytest.raises(ApiException) as missing_exc:
        await auth_endpoints.reset_password(
            body=_body("victim@example.com", reset_token="unknown-ticket-0000000000"),
            request=_request(),
            redis=redis,
            db=_FakeDb(_user("victim@example.com")),
            _rate=None,
        )
    assert missing_exc.value.detail["code"] == "RESET_TOKEN_INVALID"

    with pytest.raises(ApiException) as mismatch_exc:
        await auth_endpoints.reset_password(
            body=_body("attacker@example.com", reset_token=DEFAULT_TICKET),
            request=_request(),
            redis=redis,
            db=_FakeDb(_user("attacker@example.com")),
            _rate=None,
        )
    assert mismatch_exc.value.detail["code"] == "RESET_TOKEN_INVALID"
    assert auth_endpoints._reset_ticket_key(DEFAULT_TICKET) in redis.values


@pytest.mark.asyncio
async def test_reset_password_success_consumes_ticket_and_blocks_replay(monkeypatch):
    user = _user()
    db = _FakeDb(user)
    redis = _FakeRedis()
    ticket_key = _seed_ticket(redis)
    revoked: list[uuid.UUID] = []

    async def _not_breached(_password):
        return False, 0

    async def _issue_token(*, db, user, request):
        return _token(user)

    async def _revoke_tokens(_db, *, user_id):
        revoked.append(user_id)

    monkeypatch.setattr(auth_endpoints, "check_password_breach", _not_breached)
    monkeypatch.setattr(auth_endpoints, "_issue_auth_token", _issue_token)
    monkeypatch.setattr(auth_endpoints, "revoke_refresh_tokens_for_user", _revoke_tokens)
    monkeypatch.setattr("app.core.security.hash_password", lambda _password: "new-hash")

    response = await auth_endpoints.reset_password(
        body=_body(),
        request=_request(),
        redis=redis,
        db=db,
        _rate=None,
    )

    assert response.data.access_token == "access-token"
    assert ticket_key not in redis.values
    assert user.hashed_password == "new-hash"
    assert user.has_password is True
    assert revoked == [user.id]
    assert db.commits == 1

    with pytest.raises(ApiException) as exc_info:
        await auth_endpoints.reset_password(
            body=_body(),
            request=_request(),
            redis=redis,
            db=db,
            _rate=None,
        )
    assert exc_info.value.detail["code"] == "RESET_TOKEN_INVALID"


@pytest.mark.asyncio
async def test_reset_password_with_mfa_defers_password_change_and_revocation(monkeypatch):
    user = _user(mfa_enabled=True)
    db = _FakeDb(user)
    redis = _FakeRedis()
    _seed_ticket(redis)
    revoked: list[uuid.UUID] = []

    async def _not_breached(_password):
        return False, 0

    async def _revoke_tokens(_db, *, user_id):
        revoked.append(user_id)

    monkeypatch.setattr(auth_endpoints, "check_password_breach", _not_breached)
    monkeypatch.setattr(auth_endpoints, "revoke_refresh_tokens_for_user", _revoke_tokens)
    monkeypatch.setattr("app.core.security.hash_password", lambda _password: "pending-new-hash")

    response = await auth_endpoints.reset_password(
        body=_body(),
        request=_request(),
        redis=redis,
        db=db,
        _rate=None,
    )

    assert isinstance(response.data, MfaLoginRequired)
    assert response.data.mfa_required is True
    assert user.hashed_password == "old-hash"
    assert revoked == []
    assert db.commits == 0
    challenge_raw = redis.values[auth_endpoints._mfa_login_challenge_key(response.data.challenge_id)]
    assert "pending-new-hash" in challenge_raw


def test_verify_otp_openapi_includes_reset_token():
    schema = app.openapi()
    otp_verified = schema["components"]["schemas"]["OtpVerified"]
    assert "reset_token" in otp_verified["properties"]
    verify_200 = schema["paths"]["/v1/auth/verify-otp"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]
    assert "OtpVerified" in str(verify_200)
