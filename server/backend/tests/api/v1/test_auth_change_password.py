from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest

from app.api.v1.endpoints import auth as auth_endpoints
from app.core.security import hash_password, verify_password
from app.exceptions import ApiException
from app.schemas.auth import AuthToken, ChangePasswordBody

CURRENT = "OldStrongPass!234"
NEW = "NewStrongPass!567"


class _FakeResult:
    def __init__(self, value):
        self._value = value

    def scalar_one(self):
        return self._value


class _FakeDb:
    def __init__(self, user):
        self.user = user
        self.commits = 0

    async def execute(self, _stmt):
        return _FakeResult(self.user)

    async def commit(self):
        self.commits += 1


def _user(*, has_password: bool = True):
    return SimpleNamespace(
        id=uuid.uuid4(),
        email="change@example.com",
        hashed_password=hash_password(CURRENT) if has_password else None,
        has_password=has_password,
        profile=SimpleNamespace(avatar_url=None),
    )


def _request():
    return SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={"user-agent": "pytest"})


@pytest.fixture
def calls(monkeypatch):
    seen: dict[str, list] = {"revoked_refresh": [], "revoked_access": [], "events": []}

    async def fake_breach(_password):
        return False, 0

    async def fake_log(_db, event_type, **_kwargs):
        seen["events"].append(event_type)

    async def fake_revoke_refresh(_db, *, user_id):
        seen["revoked_refresh"].append(user_id)

    async def fake_revoke_access(token, _redis):
        seen["revoked_access"].append(token)

    async def fake_issue(*, db, user, request, mfa_passed=False):
        return AuthToken(access_token="new-access", refresh_token="new-refresh", user_id=str(user.id), email=user.email, display_name="Change")

    monkeypatch.setattr(auth_endpoints, "check_password_breach", fake_breach)
    monkeypatch.setattr(auth_endpoints, "log_security_event", fake_log)
    monkeypatch.setattr(auth_endpoints, "revoke_refresh_tokens_for_user", fake_revoke_refresh)
    monkeypatch.setattr(auth_endpoints, "revoke_token", fake_revoke_access)
    monkeypatch.setattr(auth_endpoints, "_issue_auth_token", fake_issue)
    return seen


async def _change(user, current=CURRENT, new=NEW):
    return await auth_endpoints.change_password(
        body=ChangePasswordBody(current_password=current, new_password=new),
        request=_request(),
        credentials=SimpleNamespace(credentials="old-access"),
        current_user=SimpleNamespace(id=user.id),
        db=_FakeDb(user),
        redis=object(),
        _rate=None,
    )


@pytest.mark.asyncio
async def test_change_password_stores_the_new_hash_and_signs_other_sessions_out(calls):
    user = _user()

    response = await _change(user)

    assert verify_password(NEW, user.hashed_password)
    assert calls["revoked_refresh"] == [user.id]
    assert calls["revoked_access"] == ["old-access"]
    assert response.data.access_token == "new-access"


@pytest.mark.asyncio
async def test_wrong_current_password_is_400_not_401(calls):
    user = _user()

    with pytest.raises(ApiException) as exc:
        await _change(user, current="WrongPass!999")

    assert exc.value.status_code == 400
    assert exc.value.detail["code"] == "CURRENT_PASSWORD_INVALID"
    assert verify_password(CURRENT, user.hashed_password)
    assert calls["revoked_refresh"] == []


@pytest.mark.asyncio
async def test_same_password_is_rejected(calls):
    with pytest.raises(ApiException) as exc:
        await _change(_user(), new=CURRENT)

    assert exc.value.detail["code"] == "PASSWORD_UNCHANGED"


@pytest.mark.asyncio
async def test_account_without_password_is_told_to_use_reset(calls):
    with pytest.raises(ApiException) as exc:
        await _change(_user(has_password=False))

    assert exc.value.detail["code"] == "PASSWORD_NOT_SET"
