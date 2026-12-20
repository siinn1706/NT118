"""OTP verification: constant-time compare and a Redis wrong-code cap that
holds even when the EmailOtp audit row could not be written."""
from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest
from fastapi import HTTPException

from app.api.v1.endpoints import auth as auth_ep
from app.api.v1.endpoints import users as users_ep
from app.schemas.auth import VerifyOtpBody
from app.services import otp as otp_svc
from app.services.otp import OTP_MAX_ATTEMPTS, hash_otp_code, otp_attempts_key

EMAIL = "otp-user@example.com"


class _Redis:
    def __init__(self) -> None:
        self.values: dict[str, str] = {}
        self.expiries: dict[str, int] = {}

    async def get(self, key: str):
        return self.values.get(key)

    async def getdel(self, key: str):
        return self.values.pop(key, None)

    async def setex(self, key: str, ttl: int, value: str) -> None:
        self.values[key] = value
        self.expiries[key] = ttl

    async def delete(self, key: str) -> int:
        return int(self.values.pop(key, None) is not None)

    async def exists(self, key: str) -> int:
        return int(key in self.values)

    async def incr(self, key: str) -> int:
        value = int(self.values.get(key, "0")) + 1
        self.values[key] = str(value)
        return value

    async def expire(self, key: str, ttl: int) -> bool:
        self.expiries[key] = ttl
        return True


class _Db:
    def __init__(self, user=None) -> None:
        self.user = user
        self.commits = 0

    async def execute(self, _stmt):
        user = self.user

        class _Result:
            def scalar_one_or_none(self_inner):
                return user

        return _Result()

    async def flush(self):
        return None

    async def commit(self):
        self.commits += 1


def _request():
    return SimpleNamespace(headers={}, client=SimpleNamespace(host="203.0.113.5"))


async def _no_audit_row(*_args, **_kwargs):
    # Simulates the best-effort EmailOtp audit write having failed: only Redis
    # knows about the code.
    return None


def test_otp_hash_matches_is_exact_and_type_tolerant():
    stored = hash_otp_code("123456")
    assert otp_svc.otp_hash_matches(stored, "123456")
    assert otp_svc.otp_hash_matches(stored.encode(), "123456")
    assert not otp_svc.otp_hash_matches(stored, "123457")
    assert not otp_svc.otp_hash_matches(None, "123456")


@pytest.mark.asyncio
async def test_wrong_codes_lock_the_otp_without_an_audit_row(monkeypatch):
    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    otp_key = f"auth:otp:reset_password:{EMAIL}"
    redis.values[otp_key] = hash_otp_code("123456")

    for attempt in range(1, OTP_MAX_ATTEMPTS + 1):
        with pytest.raises(HTTPException) as exc_info:
            await auth_ep.verify_email_otp(
                body=VerifyOtpBody(email=EMAIL, purpose="reset_password", code="000000"),
                request=_request(),
                redis=redis,
                db=_Db(),
            )
        assert exc_info.value.detail["code"] == "OTP_INVALID"
        assert redis.values[otp_attempts_key("reset_password", EMAIL)] == str(attempt)

    assert otp_key not in redis.values
    assert redis.expiries[otp_attempts_key("reset_password", EMAIL)] == otp_svc.OTP_TTL_SECONDS

    # Even if a code were re-planted, the counter keeps the purpose locked.
    redis.values[otp_key] = hash_otp_code("123456")
    with pytest.raises(HTTPException) as locked:
        await auth_ep.verify_email_otp(
            body=VerifyOtpBody(email=EMAIL, purpose="reset_password", code="123456"),
            request=_request(),
            redis=redis,
            db=_Db(),
        )
    assert locked.value.detail["code"] == "OTP_LOCKED"
    assert otp_key not in redis.values


@pytest.mark.asyncio
async def test_attempt_counter_is_case_insensitive_on_email(monkeypatch):
    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    redis.values[otp_attempts_key("login", EMAIL)] = str(OTP_MAX_ATTEMPTS)

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep.verify_email_otp(
            body=VerifyOtpBody(email=EMAIL.upper(), purpose="login", code="123456"),
            request=_request(),
            redis=redis,
            db=_Db(),
        )
    assert exc_info.value.detail["code"] == "OTP_LOCKED"


@pytest.mark.asyncio
async def test_successful_verification_clears_the_counter(monkeypatch):
    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    redis.values[f"auth:otp:reset_password:{EMAIL}"] = hash_otp_code("123456")
    redis.values[otp_attempts_key("reset_password", EMAIL)] = "2"
    user = SimpleNamespace(id=uuid.uuid4(), email=EMAIL, banned_at=None, banned_until=None)

    response = await auth_ep.verify_email_otp(
        body=VerifyOtpBody(email=EMAIL, purpose="reset_password", code="123456"),
        request=_request(),
        redis=redis,
        db=_Db(user),
    )

    assert response.data.next_step == "reset_password"
    assert otp_attempts_key("reset_password", EMAIL) not in redis.values


@pytest.mark.asyncio
async def test_issuing_a_new_code_clears_the_counter():
    redis = _Redis()
    redis.values[otp_attempts_key("login", EMAIL)] = str(OTP_MAX_ATTEMPTS)

    await otp_svc.clear_otp_attempts(redis, "login", EMAIL.upper())

    assert otp_attempts_key("login", EMAIL) not in redis.values


@pytest.mark.asyncio
async def test_request_otp_resets_wrong_code_counter(monkeypatch):
    import app.adapters.database as db_module

    class _Session:
        async def __aenter__(self):
            return _Db(SimpleNamespace(id=uuid.uuid4(), email=EMAIL, banned_at=None, banned_until=None))

        async def __aexit__(self, *exc):
            return False

    monkeypatch.setattr(db_module, "AsyncSessionLocal", lambda: _Session())
    monkeypatch.setattr(auth_ep, "_should_skip_otp_email_delivery_for_dev", lambda: True)
    monkeypatch.setattr(auth_ep, "cleanup_expired_otps", _no_audit_row)
    monkeypatch.setattr(auth_ep, "create_otp_audit_record", _no_audit_row)
    redis = _Redis()
    redis.values[otp_attempts_key("login", EMAIL)] = str(OTP_MAX_ATTEMPTS)

    await auth_ep.request_email_otp(
        body=auth_ep.RequestOtpBody(email=EMAIL, purpose="login"),
        request=_request(),
        redis=redis,
    )

    assert otp_attempts_key("login", EMAIL) not in redis.values
    assert f"auth:otp:login:{EMAIL}" in redis.values


@pytest.mark.asyncio
async def test_delete_account_otp_locks_after_max_wrong_codes(monkeypatch):
    record = SimpleNamespace(
        id=uuid.uuid4(), code_hash=hash_otp_code("123456"), attempts_left=99, consumed_at=None
    )

    async def _record(*_args, **_kwargs):
        return record

    async def _decrement(_db, rec):
        rec.attempts_left -= 1
        return rec.attempts_left

    monkeypatch.setattr(users_ep, "get_latest_active_otp", _record)
    monkeypatch.setattr(users_ep, "decrement_attempts", _decrement)
    redis = _Redis()
    user = SimpleNamespace(id=uuid.uuid4(), email=EMAIL, has_password=False)
    body = users_ep.DeleteAccountBody(confirmation_email=EMAIL, otp_code="000000")

    codes = []
    for _ in range(OTP_MAX_ATTEMPTS + 1):
        with pytest.raises(HTTPException) as exc_info:
            await users_ep.soft_delete_account(
                body=body, request=_request(), credentials=None,
                current_user=user, db=_Db(), redis=redis,
            )
        codes.append(exc_info.value.detail["code"])

    assert codes[: OTP_MAX_ATTEMPTS - 1] == ["OTP_INVALID"] * (OTP_MAX_ATTEMPTS - 1)
    assert codes[OTP_MAX_ATTEMPTS - 1:] == ["OTP_LOCKED", "OTP_LOCKED"]

    # The correct code no longer works until a new OTP is requested.
    with pytest.raises(HTTPException) as still_locked:
        await users_ep.soft_delete_account(
            body=users_ep.DeleteAccountBody(confirmation_email=EMAIL, otp_code="123456"),
            request=_request(), credentials=None, current_user=user, db=_Db(), redis=redis,
        )
    assert still_locked.value.detail["code"] == "OTP_LOCKED"


@pytest.mark.asyncio
async def test_parallel_guesses_cannot_exceed_the_attempt_cap(monkeypatch):
    """Every request reserves its attempt before the code is compared, so a
    burst of concurrent guesses gets at most OTP_MAX_ATTEMPTS comparisons."""
    import asyncio

    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    otp_key = f"auth:otp:reset_password:{EMAIL}"
    redis.values[otp_key] = hash_otp_code("123456")
    compared: list[str] = []
    real_matches = auth_ep.otp_hash_matches

    async def _slow_get(key: str):
        # Yield so every request is in flight before any comparison finishes.
        await asyncio.sleep(0)
        return redis.values.get(key)

    def _counting_matches(stored, code):
        compared.append(code)
        return real_matches(stored, code)

    redis.get = _slow_get
    monkeypatch.setattr(auth_ep, "otp_hash_matches", _counting_matches)

    async def _guess(i: int):
        with pytest.raises(HTTPException) as exc_info:
            await auth_ep.verify_email_otp(
                body=VerifyOtpBody(email=EMAIL, purpose="reset_password", code=f"{i:06d}"),
                request=_request(),
                redis=redis,
                db=_Db(),
            )
        return exc_info.value.detail["code"]

    codes = await asyncio.gather(*(_guess(i) for i in range(1, 21)))

    assert len(compared) <= OTP_MAX_ATTEMPTS
    assert codes.count("OTP_LOCKED") >= 20 - OTP_MAX_ATTEMPTS
    assert set(codes) <= {"OTP_INVALID", "OTP_LOCKED"}


@pytest.mark.asyncio
async def test_correct_code_on_the_last_allowed_attempt_succeeds(monkeypatch):
    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    redis.values[f"auth:otp:reset_password:{EMAIL}"] = hash_otp_code("123456")
    redis.values[otp_attempts_key("reset_password", EMAIL)] = str(OTP_MAX_ATTEMPTS - 1)
    user = SimpleNamespace(id=uuid.uuid4(), email=EMAIL, banned_at=None, banned_until=None)

    response = await auth_ep.verify_email_otp(
        body=VerifyOtpBody(email=EMAIL, purpose="reset_password", code="123456"),
        request=_request(),
        redis=redis,
        db=_Db(user),
    )

    assert response.data.next_step == "reset_password"
    assert otp_attempts_key("reset_password", EMAIL) not in redis.values


@pytest.mark.asyncio
async def test_corrupted_attempt_counter_fails_closed(monkeypatch):
    from redis.exceptions import ResponseError

    monkeypatch.setattr(auth_ep, "get_latest_active_otp", _no_audit_row)
    redis = _Redis()
    redis.values[f"auth:otp:login:{EMAIL}"] = hash_otp_code("123456")

    async def _broken_incr(_key: str) -> int:
        raise ResponseError("value is not an integer or out of range")

    redis.incr = _broken_incr

    with pytest.raises(HTTPException) as exc_info:
        await auth_ep.verify_email_otp(
            body=VerifyOtpBody(email=EMAIL, purpose="login", code="123456"),
            request=_request(),
            redis=redis,
            db=_Db(),
        )
    assert exc_info.value.detail["code"] == "OTP_LOCKED"


@pytest.mark.asyncio
async def test_parallel_delete_account_guesses_cannot_exceed_the_attempt_cap(monkeypatch):
    import asyncio

    record = SimpleNamespace(
        id=uuid.uuid4(), code_hash=hash_otp_code("123456"), attempts_left=99, consumed_at=None
    )
    compared: list[str] = []
    real_matches = users_ep.otp_hash_matches

    async def _record(*_args, **_kwargs):
        await asyncio.sleep(0)
        return record

    async def _decrement(_db, rec):
        rec.attempts_left -= 1
        return rec.attempts_left

    def _counting_matches(stored, code):
        compared.append(code)
        return real_matches(stored, code)

    monkeypatch.setattr(users_ep, "get_latest_active_otp", _record)
    monkeypatch.setattr(users_ep, "decrement_attempts", _decrement)
    monkeypatch.setattr(users_ep, "otp_hash_matches", _counting_matches)
    redis = _Redis()
    user = SimpleNamespace(id=uuid.uuid4(), email=EMAIL, has_password=False)

    async def _guess(i: int):
        with pytest.raises(HTTPException) as exc_info:
            await users_ep.soft_delete_account(
                body=users_ep.DeleteAccountBody(confirmation_email=EMAIL, otp_code=f"{i:06d}"),
                request=_request(), credentials=None, current_user=user, db=_Db(), redis=redis,
            )
        return exc_info.value.status_code, exc_info.value.detail["code"]

    results = await asyncio.gather(*(_guess(i) for i in range(1, 21)))

    assert len(compared) <= OTP_MAX_ATTEMPTS
    assert all(status_code == 422 for status_code, _ in results)
    assert [code for _, code in results].count("OTP_LOCKED") >= 20 - OTP_MAX_ATTEMPTS
