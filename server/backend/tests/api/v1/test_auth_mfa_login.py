import json
from types import SimpleNamespace
import uuid

import pytest

from app.api.v1.endpoints import auth as auth_endpoints
from app.schemas.auth import AuthToken, LoginBody, MfaLoginRequired, MfaLoginVerifyBody, VerifyOtpBody


class _FakeResult:
    def __init__(self, value):
        self._value = value

    def scalar_one_or_none(self):
        return self._value


class _FakeDb:
    def __init__(self, user):
        self._user = user
        self.commits = 0
        self.flushes = 0

    async def execute(self, _stmt):
        return _FakeResult(self._user)

    async def flush(self):
        self.flushes += 1

    async def commit(self):
        self.commits += 1


class _FakeRedis:
    def __init__(self):
        self.values: dict[str, str] = {}
        self.ttls: dict[str, int] = {}

    async def setex(self, key: str, ttl: int, value: str):
        self.values[key] = value
        self.ttls[key] = ttl

    async def get(self, key: str):
        return self.values.get(key)

    async def getdel(self, key: str):
        self.ttls.pop(key, None)
        return self.values.pop(key, None)

    async def delete(self, key: str):
        self.values.pop(key, None)
        self.ttls.pop(key, None)

    async def ttl(self, key: str):
        return self.ttls.get(key, -1)

    async def incr(self, key: str) -> int:
        value = int(self.values.get(key, "0")) + 1
        self.values[key] = str(value)
        return value

    async def expire(self, key: str, ttl: int) -> bool:
        self.ttls[key] = ttl
        return True

    async def eval(self, _script: str, _numkeys: int, key: str, ttl_arg: str):
        raw = self.values.get(key)
        if not raw:
            return -1
        data = json.loads(raw)
        attempts = int(data.get("attempts_left", 0)) - 1
        if attempts <= 0:
            self.values.pop(key, None)
            self.ttls.pop(key, None)
            return 0
        data["attempts_left"] = attempts
        self.values[key] = json.dumps(data)
        if self.ttls.get(key, -1) <= 0:
            self.ttls[key] = int(ttl_arg)
        return attempts


def _fake_request():
    return SimpleNamespace(
        client=SimpleNamespace(host="127.0.0.1"),
        headers={"user-agent": "pytest"},
    )


def _fake_user(*, mfa_enabled: bool = True):
    return SimpleNamespace(
        id=uuid.uuid4(),
        email="user@example.com",
        username="user",
        display_name="Test User",
        onboarding_status="pending",
        profile=SimpleNamespace(avatar_url=None),
        hashed_password="hashed",
        has_password=True,
        banned_at=None,
        banned_until=None,
        email_verified_at=None,
        deleted_at=None,
        purge_at=None,
        mfa_enabled=mfa_enabled,
        mfa_secret="totp-secret" if mfa_enabled else None,
        mfa_recovery_codes=["recovery"],
    )


@pytest.mark.asyncio
async def test_login_with_password_returns_mfa_challenge(monkeypatch):
    user = _fake_user(mfa_enabled=True)
    redis = _FakeRedis()
    db = _FakeDb(user)
    reset_calls: list[bool] = []

    async def _get_user_by_identifier(_db, _identifier):
        return user

    async def _check_account_lockout(_user):
        return False

    async def _record_failed_login(_db, _user):
        return None

    async def _reset_failed_login_attempts(_db, _user):
        reset_calls.append(True)

    async def _log_security_event(*_args, **_kwargs):
        return None

    monkeypatch.setattr(auth_endpoints, "get_user_by_identifier", _get_user_by_identifier)
    monkeypatch.setattr(auth_endpoints, "log_security_event", _log_security_event)
    monkeypatch.setattr("app.core.security.verify_password", lambda _plain, _hashed: True)
    monkeypatch.setattr("app.services.auth.check_account_lockout", _check_account_lockout)
    monkeypatch.setattr("app.services.auth.record_failed_login", _record_failed_login)
    monkeypatch.setattr("app.services.auth.reset_failed_login_attempts", _reset_failed_login_attempts)

    response = await auth_endpoints.login_with_password(
        body=LoginBody(identifier="user@example.com", password="correct-password"),
        request=_fake_request(),
        db=db,
        redis=redis,
        _rate=None,
    )

    assert response.data.mfa_required is True
    assert response.data.challenge_id
    challenge_key = auth_endpoints._mfa_login_challenge_key(response.data.challenge_id)
    assert challenge_key in redis.values
    assert reset_calls == []


@pytest.mark.asyncio
async def test_verify_otp_login_returns_mfa_challenge_for_mfa_user(monkeypatch):
    user = _fake_user(mfa_enabled=True)
    db = _FakeDb(user)
    redis = _FakeRedis()
    from app.services.otp import hash_otp_code

    otp_key = f"auth:otp:login:{user.email}"
    redis.values[otp_key] = hash_otp_code("123456")

    async def _latest(_db, _email, _purpose):
        return None

    monkeypatch.setattr(auth_endpoints, "get_latest_active_otp", _latest)

    response = await auth_endpoints.verify_email_otp(
        body=VerifyOtpBody(email=user.email, code="123456", purpose="login"),
        request=_fake_request(),
        redis=redis,
        db=db,
        _rate=None,
    )

    assert isinstance(response.data, MfaLoginRequired)
    assert response.data.mfa_required is True
    assert auth_endpoints._mfa_login_challenge_key(response.data.challenge_id) in redis.values
    assert db.commits == 1


@pytest.mark.asyncio
async def test_login_with_mfa_rejects_missing_challenge(monkeypatch):
    redis = _FakeRedis()
    db = _FakeDb(_fake_user())

    with pytest.raises(Exception) as exc_info:
        await auth_endpoints.login_with_mfa(
            body=MfaLoginVerifyBody(challenge_id="missing", code="123456"),
            request=_fake_request(),
            db=db,
            redis=redis,
        )

    assert getattr(exc_info.value, "detail", {}).get("code") == "MFA_CHALLENGE_INVALID"


@pytest.mark.asyncio
async def test_login_with_mfa_success_issues_tokens(monkeypatch):
    user = _fake_user()
    db = _FakeDb(user)
    redis = _FakeRedis()
    challenge_id = "challenge-123"
    await redis.setex(
        auth_endpoints._mfa_login_challenge_key(challenge_id),
        auth_endpoints.MFA_LOGIN_CHALLENGE_TTL_SECONDS,
        f'{{"user_id":"{user.id}","attempts_left":5}}',
    )
    reset_calls: list[bool] = []

    async def _reset_failed_login_attempts(_db, _user):
        reset_calls.append(True)

    async def _record_failed_login(_db, _user):
        return None

    async def _log_security_event(*_args, **_kwargs):
        return None

    async def _issue_auth_token(**_kwargs):
        return AuthToken(
            access_token="access-token",
            refresh_token="refresh-token",
            user_id=str(user.id),
            email=user.email,
            username=user.username,
            display_name=user.display_name,
            avatar_url=None,
            onboarding_status=user.onboarding_status,
        )

    monkeypatch.setattr("app.services.auth.reset_failed_login_attempts", _reset_failed_login_attempts)
    monkeypatch.setattr("app.services.auth.record_failed_login", _record_failed_login)
    monkeypatch.setattr(auth_endpoints, "log_security_event", _log_security_event)
    monkeypatch.setattr(auth_endpoints, "_issue_auth_token", _issue_auth_token)
    monkeypatch.setattr(auth_endpoints.totp_service, "verify_recovery_code", lambda _c, _codes: (False, _codes))
    monkeypatch.setattr(auth_endpoints.totp_service, "verify", lambda _s, _c: True)

    response = await auth_endpoints.login_with_mfa(
        body=MfaLoginVerifyBody(challenge_id=challenge_id, code="123456"),
        request=_fake_request(),
        db=db,
        redis=redis,
    )

    assert response.data.access_token == "access-token"
    assert response.data.refresh_token == "refresh-token"
    assert reset_calls == [True]
    assert auth_endpoints._mfa_login_challenge_key(challenge_id) not in redis.values


@pytest.mark.asyncio
async def test_login_with_mfa_applies_pending_reset_hash_only_on_valid_totp(monkeypatch):
    user = _fake_user()
    db = _FakeDb(user)
    redis = _FakeRedis()
    challenge_id = "reset-mfa-123"
    challenge_key = auth_endpoints._mfa_login_challenge_key(challenge_id)
    await redis.setex(
        challenge_key,
        auth_endpoints.MFA_LOGIN_CHALLENGE_TTL_SECONDS,
        json.dumps({
            "user_id": str(user.id),
            "attempts_left": 5,
            "pending_password_hash": "new-reset-hash",
        }),
    )
    events: list[str] = []

    async def _reset_failed_login_attempts(_db, _user):
        events.append("reset_failed")

    async def _record_failed_login(_db, _user):
        events.append("record_failed")

    async def _log_security_event(*_args, **_kwargs):
        return None

    async def _revoke_tokens(_db, *, user_id):
        events.append(f"revoke:{user_id}")

    async def _issue_auth_token(**_kwargs):
        events.append("issue")
        return AuthToken(
            access_token="access-token",
            refresh_token="refresh-token",
            user_id=str(user.id),
            email=user.email,
            username=user.username,
            display_name=user.display_name,
        )

    monkeypatch.setattr("app.services.auth.reset_failed_login_attempts", _reset_failed_login_attempts)
    monkeypatch.setattr("app.services.auth.record_failed_login", _record_failed_login)
    monkeypatch.setattr(auth_endpoints, "log_security_event", _log_security_event)
    monkeypatch.setattr(auth_endpoints, "revoke_refresh_tokens_for_user", _revoke_tokens)
    monkeypatch.setattr(auth_endpoints, "_issue_auth_token", _issue_auth_token)
    monkeypatch.setattr(auth_endpoints.totp_service, "verify_recovery_code", lambda _c, _codes: (False, _codes))

    # First, invalid TOTP must keep password unchanged and preserve pending_password_hash.
    monkeypatch.setattr(auth_endpoints.totp_service, "verify", lambda _s, _c: False)
    with pytest.raises(Exception) as bad_exc:
        await auth_endpoints.login_with_mfa(
            body=MfaLoginVerifyBody(challenge_id=challenge_id, code="000000"),
            request=_fake_request(),
            db=db,
            redis=redis,
            _rate=None,
        )
    assert getattr(bad_exc.value, "detail", {}).get("code") == "INVALID_TOTP_CODE"
    assert user.hashed_password == "hashed"
    assert json.loads(redis.values[challenge_key])["pending_password_hash"] == "new-reset-hash"

    # Then, valid TOTP applies the password, revokes old tokens, then issues new tokens.
    monkeypatch.setattr(auth_endpoints.totp_service, "verify", lambda _s, _c: True)
    response = await auth_endpoints.login_with_mfa(
        body=MfaLoginVerifyBody(challenge_id=challenge_id, code="123456"),
        request=_fake_request(),
        db=db,
        redis=redis,
        _rate=None,
    )
    assert response.data.access_token == "access-token"
    assert user.hashed_password == "new-reset-hash"
    assert events.index(f"revoke:{user.id}") < events.index("issue")
    assert challenge_key not in redis.values


@pytest.fixture
def mfa_codes(monkeypatch):
    """`/login/mfa` where only "123456" is right; nothing is written to a database."""

    async def _nothing(*_args, **_kwargs):
        return None

    async def _issue_auth_token(**kwargs):
        user = kwargs["user"]
        return AuthToken(
            access_token="access-token",
            refresh_token="refresh-token",
            user_id=str(user.id),
            email=user.email,
            username=user.username,
            display_name=user.display_name,
        )

    monkeypatch.setattr("app.services.auth.reset_failed_login_attempts", _nothing)
    monkeypatch.setattr("app.services.auth.record_failed_login", _nothing)
    monkeypatch.setattr(auth_endpoints, "log_security_event", _nothing)
    monkeypatch.setattr(auth_endpoints, "_issue_auth_token", _issue_auth_token)
    monkeypatch.setattr(auth_endpoints.totp_service, "verify_recovery_code", lambda _c, codes: (False, codes))
    monkeypatch.setattr(auth_endpoints.totp_service, "verify", lambda _s, code: code == "123456")

    user = _fake_user()
    redis = _FakeRedis()

    async def new_challenge() -> str:
        response = await auth_endpoints._mfa_challenge_or_token(
            db=_FakeDb(user), redis=redis, user=user, request=_fake_request()
        )
        return response.data.challenge_id

    async def answer(challenge_id: str, code: str) -> str:
        try:
            await auth_endpoints.login_with_mfa(
                body=MfaLoginVerifyBody(challenge_id=challenge_id, code=code),
                request=_fake_request(),
                db=_FakeDb(user),
                redis=redis,
                _rate=None,
            )
        except auth_endpoints.UnauthorizedException as exc:
            return exc.detail["code"]
        return "ok"

    return SimpleNamespace(new_challenge=new_challenge, answer=answer, redis=redis, user=user)


@pytest.mark.asyncio
async def test_last_wrong_code_ends_the_challenge(mfa_codes):
    challenge = await mfa_codes.new_challenge()

    answers = [await mfa_codes.answer(challenge, "000000") for _ in range(5)]

    assert answers == ["INVALID_TOTP_CODE"] * 4 + ["MFA_CHALLENGE_LOCKED"]


@pytest.mark.asyncio
async def test_wrong_codes_count_across_challenges(mfa_codes):
    first, second, spare = [await mfa_codes.new_challenge() for _ in range(3)]
    for challenge in (first, first, first, second, second):
        last = await mfa_codes.answer(challenge, "000000")

    assert last == "MFA_CHALLENGE_LOCKED"
    assert await mfa_codes.answer(spare, "123456") == "ACCOUNT_LOCKED"
    with pytest.raises(auth_endpoints.UnauthorizedException) as exc_info:
        await mfa_codes.new_challenge()
    assert exc_info.value.detail["code"] == "ACCOUNT_LOCKED"
    assert mfa_codes.redis.ttls[auth_endpoints._mfa_login_failures_key(mfa_codes.user.id)] == 3600


@pytest.mark.asyncio
async def test_right_code_clears_the_wrong_ones(mfa_codes):
    challenge = await mfa_codes.new_challenge()
    await mfa_codes.answer(challenge, "000000")

    assert await mfa_codes.answer(challenge, "123456") == "ok"
    assert auth_endpoints._mfa_login_failures_key(mfa_codes.user.id) not in mfa_codes.redis.values
