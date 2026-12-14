"""sleep_schedule on /v1/preferences/me (no live Postgres required)."""
import uuid
from typing import Any

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError

from app.adapters.database import get_db
from app.core.security import get_current_user
from app.main import app
from app.models.core import UserPreference
from app.schemas.preferences import UserPreferenceUpdate


class _Result:
    def __init__(self, pref: Any):
        self._pref = pref

    def scalar_one_or_none(self):
        return self._pref


class _FakeSession:
    def __init__(self, pref: UserPreference | None = None):
        self.pref = pref

    async def execute(self, _stmt: object):
        return _Result(self.pref)

    def add(self, obj: UserPreference) -> None:
        self.pref = obj

    async def commit(self) -> None:
        return None

    async def refresh(self, _obj: UserPreference) -> None:
        return None


@pytest_asyncio.fixture
async def client():
    user = type("User", (), {"id": uuid.uuid4()})()
    app.dependency_overrides[get_current_user] = lambda: user
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as c:
        yield c
    app.dependency_overrides.clear()


def _use_session(session: _FakeSession) -> None:
    async def override_db():
        yield session

    app.dependency_overrides[get_db] = override_db


@pytest.mark.asyncio
async def test_get_returns_null_without_schedule(client):
    _use_session(_FakeSession())
    res = await client.get("/v1/preferences/me")
    assert res.json()["data"]["sleep_schedule"] is None


@pytest.mark.asyncio
async def test_patch_writes_then_partially_updates(client):
    session = _FakeSession()
    _use_session(session)
    res = await client.patch(
        "/v1/preferences/me", json={"sleep_schedule": {"bedtime": "23:30", "wake_time": "06:45"}}
    )
    assert res.status_code == 200
    assert res.json()["data"]["sleep_schedule"] == {"bedtime": "23:30", "wake_time": "06:45"}

    res = await client.patch("/v1/preferences/me", json={"sleep_schedule": {"wake_time": "07:00"}})
    assert res.json()["data"]["sleep_schedule"] == {"bedtime": "23:30", "wake_time": "07:00"}


@pytest.mark.asyncio
async def test_first_patch_needs_both_times(client):
    _use_session(_FakeSession())
    res = await client.patch("/v1/preferences/me", json={"sleep_schedule": {"bedtime": "23:30"}})
    assert res.status_code == 422


@pytest.mark.parametrize("bad", ["24:00", "7:5", "23:60", "abc", "23-30"])
def test_rejects_bad_time_format(bad):
    with pytest.raises(ValidationError):
        UserPreferenceUpdate(sleep_schedule={"bedtime": bad})
