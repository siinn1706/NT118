"""People search and user lookup are throttled and need a real query.

Both routes read the user directory, so a one-letter query or an unthrottled
loop of exact-email probes would list who uses the app.
"""
from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.core.security import get_current_user
from app.main import app
from app.services import chat as chat_svc
from app.services import friends as friends_svc


class _MemoryRedis:
    def __init__(self) -> None:
        self.values: dict[str, int] = {}

    async def eval(self, _script: str, _numkeys: int, key: str, _window_seconds: str):
        self.values[key] = self.values.get(key, 0) + 1
        return self.values[key]


class _NoQuerySession:
    async def execute(self, _stmt):
        raise AssertionError("a too-short query must not reach the database")


@pytest_asyncio.fixture
async def client():
    me = SimpleNamespace(id=uuid.uuid4())
    redis = _MemoryRedis()

    async def override_db():
        yield SimpleNamespace()

    app.dependency_overrides[get_current_user] = lambda: me
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_redis] = lambda: redis
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        yield c
    app.dependency_overrides.clear()


@pytest.mark.asyncio
@pytest.mark.parametrize("q", ["a", "ab", " ab "])
async def test_short_friend_search_returns_no_results(client, q):
    res = await client.get("/v1/friends/search", params={"q": q})
    assert res.status_code == 200
    assert res.json()["data"] == []


@pytest.mark.asyncio
async def test_friend_search_is_rate_limited_per_user(client, monkeypatch):
    async def fake_search(*_args, **_kwargs):
        return []

    monkeypatch.setattr(friends_svc, "search_users", fake_search)
    statuses = [
        (await client.get("/v1/friends/search", params={"q": "lan"})).status_code
        for _ in range(31)
    ]
    assert statuses[:30] == [200] * 30
    assert statuses[30] == 429


@pytest.mark.asyncio
async def test_user_lookup_routes_share_one_rate_limit(client, monkeypatch):
    async def fake_lookup(*_args, **_kwargs):
        return []

    monkeypatch.setattr(chat_svc, "lookup_users", fake_lookup)
    statuses = []
    for i in range(31):
        path = "/v1/users/lookup" if i % 2 else "/v1/chat/users/search"
        statuses.append((await client.get(path, params={"q": "lan"})).status_code)
    assert statuses[:30] == [200] * 30
    assert statuses[30] == 429


@pytest.mark.asyncio
@pytest.mark.parametrize("q", ["a", " ab ", "  "])
async def test_short_friend_search_returns_nothing_without_querying(q):
    assert await friends_svc.search_users(_NoQuerySession(), uuid.uuid4(), q) == []


@pytest.mark.asyncio
@pytest.mark.parametrize("q", ["a", " ab ", "  "])
async def test_short_user_lookup_returns_nothing_without_querying(q):
    assert await chat_svc.lookup_users(_NoQuerySession(), q, uuid.uuid4()) == []
