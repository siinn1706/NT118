from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
import uuid

import pytest

from app.api.v1.endpoints import auth as auth_endpoints
from app.models.core import RefreshTokenSession
from app.services import refresh_tokens
from app.services.refresh_tokens import RefreshTokenError, RefreshTokenReuseError


class _FakeDb:
    def __init__(self):
        self.commits = 0

    async def commit(self):
        self.commits += 1


def _fake_request():
    return SimpleNamespace(
        client=SimpleNamespace(host="127.0.0.1"),
        headers={"user-agent": "pytest"},
    )


@pytest.mark.asyncio
async def test_refresh_access_token_returns_rotated_bundle(monkeypatch):
    user = SimpleNamespace(
        id=uuid.uuid4(),
        email="user@example.com",
        username="user",
        display_name="Test User",
        onboarding_status="pending",
        profile=SimpleNamespace(avatar_url=None),
    )
    db = _FakeDb()

    async def _rotate_refresh_token(*_args, **_kwargs):
        return user, "next-refresh-token"

    monkeypatch.setattr(auth_endpoints, "rotate_refresh_token", _rotate_refresh_token)
    monkeypatch.setattr(auth_endpoints, "create_user_access_token", lambda _user: "new-access-token")
    monkeypatch.setattr(
        auth_endpoints,
        "_rbac_snapshot",
        lambda _db, _user_id: _async_value((["admin"], ["admin.access"])),
    )

    response = await auth_endpoints.refresh_access_token(
        body=SimpleNamespace(refresh_token="old-refresh-token"),
        request=_fake_request(),
        db=db,
    )

    assert response.data.access_token == "new-access-token"
    assert response.data.refresh_token == "next-refresh-token"
    assert response.data.roles == ["admin"]
    assert response.data.permissions == ["admin.access"]
    assert db.commits == 1


@pytest.mark.asyncio
async def test_refresh_access_token_rejects_invalid_refresh_token(monkeypatch):
    db = _FakeDb()

    async def _rotate_refresh_token(*_args, **_kwargs):
        raise RefreshTokenError()

    monkeypatch.setattr(auth_endpoints, "rotate_refresh_token", _rotate_refresh_token)

    with pytest.raises(Exception) as exc_info:
        await auth_endpoints.refresh_access_token(
            body=SimpleNamespace(refresh_token="invalid"),
            request=_fake_request(),
            db=db,
        )

    assert getattr(exc_info.value, "detail", {}).get("code") == "INVALID_REFRESH_TOKEN"
    assert db.commits == 1


async def _async_value(value):
    return value


class _FakeScalarResult:
    def __init__(self, value):
        self._value = value

    def scalar_one_or_none(self):
        return self._value


class _GraceFakeDb:
    def __init__(self, sessions: dict[uuid.UUID, RefreshTokenSession], user):
        self.sessions = sessions
        self.user = user
        self.added: list[RefreshTokenSession] = []
        self.family_revoked_at: datetime | None = None

    async def execute(self, stmt):
        sql = str(stmt)
        if "UPDATE refresh_token_sessions" in sql:
            for s in self.sessions.values():
                if s.revoked_at is None:
                    s.revoked_at = refresh_tokens._utc_now()
            return _FakeScalarResult(None)
        if "FROM users" in sql:
            return _FakeScalarResult(self.user)
        # Lookup by token_hash or id
        params = stmt.compile().params
        for val in params.values():
            for s in self.sessions.values():
                if s.token_hash == val or s.id == val:
                    return _FakeScalarResult(s)
        return _FakeScalarResult(None)

    def add(self, row: RefreshTokenSession):
        if row.id is None:
            row.id = uuid.uuid4()
        self.sessions[row.id] = row
        self.added.append(row)

    async def flush(self):
        return None


def _make_grace_fixture(clock_box: list[datetime], *, successor_revoked: bool = False):
    user = SimpleNamespace(
        id=uuid.uuid4(),
        email="u@example.com",
        username="u",
        display_name="U",
        banned_at=None,
        banned_until=None,
    )
    family_id = uuid.uuid4()
    successor_id = uuid.uuid4()
    old_id = uuid.uuid4()
    old_plain = "old-refresh-token"
    succ_plain = "successor-refresh-token"
    t0 = clock_box[0]

    successor = RefreshTokenSession(
        id=successor_id,
        user_id=user.id,
        token_hash=refresh_tokens.hash_refresh_token(succ_plain),
        family_id=family_id,
        expires_at=t0 + timedelta(days=30),
        revoked_at=t0 if successor_revoked else None,
        replaced_by_id=None,
        ip_address="127.0.0.1",
        user_agent="HealthOS/1.0",
        grace_used=False,
    )
    old_session = RefreshTokenSession(
        id=old_id,
        user_id=user.id,
        token_hash=refresh_tokens.hash_refresh_token(old_plain),
        family_id=family_id,
        expires_at=t0 + timedelta(days=30),
        revoked_at=t0,
        replaced_by_id=successor_id,
        ip_address="127.0.0.1",
        user_agent="HealthOS/1.0",
        grace_used=False,
    )
    db = _GraceFakeDb({old_id: old_session, successor_id: successor}, user)
    return db, old_session, successor, old_plain, succ_plain


@pytest.mark.asyncio
async def test_rotate_refresh_token_grace_replay_within_30s_keeps_successor_valid(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])

    db, old_session, successor, old_plain, succ_plain = _make_grace_fixture(clock)

    clock[0] = t0 + timedelta(seconds=15)
    user, sibling_plain = await refresh_tokens.rotate_refresh_token(
        db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
    )
    assert user.email == "u@example.com"
    assert sibling_plain != old_plain
    assert old_session.grace_used is True
    assert successor.revoked_at is None

    # Successor remains valid and rotates normally.
    _, next_from_succ = await refresh_tokens.rotate_refresh_token(
        db, refresh_token=succ_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
    )
    assert next_from_succ

    # Second replay of the already-grace-used token revokes the entire family.
    with pytest.raises(RefreshTokenReuseError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
        )
    assert all(s.revoked_at is not None for s in db.sessions.values())


@pytest.mark.asyncio
async def test_rotate_refresh_token_replay_after_31s_revokes_family(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])

    db, _, successor, old_plain, _ = _make_grace_fixture(clock)
    clock[0] = t0 + timedelta(seconds=31)

    with pytest.raises(RefreshTokenReuseError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
        )
    assert successor.revoked_at is not None


@pytest.mark.asyncio
async def test_rotate_refresh_token_replay_with_different_user_agent_revokes_family(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])

    db, _, successor, old_plain, _ = _make_grace_fixture(clock)
    clock[0] = t0 + timedelta(seconds=5)

    with pytest.raises(RefreshTokenReuseError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="EvilBrowser/9.0"
        )
    assert successor.revoked_at is not None


@pytest.mark.asyncio
async def test_rotate_refresh_token_replay_when_successor_revoked_revokes_family(monkeypatch):
    t0 = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)
    clock = [t0]
    monkeypatch.setattr(refresh_tokens, "_utc_now", lambda: clock[0])

    db, _, _, old_plain, _ = _make_grace_fixture(clock, successor_revoked=True)
    clock[0] = t0 + timedelta(seconds=5)

    with pytest.raises(RefreshTokenReuseError):
        await refresh_tokens.rotate_refresh_token(
            db, refresh_token=old_plain, ip_address="127.0.0.1", user_agent="HealthOS/1.0"
        )
