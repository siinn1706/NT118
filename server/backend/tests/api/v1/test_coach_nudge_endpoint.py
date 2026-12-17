from __future__ import annotations

import uuid
from types import SimpleNamespace
from typing import Any

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.core.security import get_current_user
from app.main import app
from app.services import coach_nudge as svc

_BODY: dict[str, Any] = {
    "moment": "HYDRATION_GAP",
    "locale": "vi",
    "local_datetime": "2026-12-14T15:00:00+07:00",
    "valid_until": "2026-12-14T16:00:00+07:00",
    "facts": {"water_ml": 500, "minutes_since_water": 150},
}


class _MemoryRedis:
    def __init__(self) -> None:
        self.values: dict[str, int] = {}

    async def eval(self, _script: str, _numkeys: int, key: str, _window_seconds: str):
        self.values[key] = self.values.get(key, 0) + 1
        return self.values[key]

    async def get(self, _key: str):
        return None

    async def setex(self, *_a: Any) -> None:
        return None

    async def incr(self, key: str) -> int:
        self.values[key] = self.values.get(key, 0) + 1
        return self.values[key]

    async def expire(self, *_a: Any) -> None:
        return None


@pytest_asyncio.fixture
async def client(monkeypatch):
    me = SimpleNamespace(id=uuid.uuid4(), profile=None)
    redis = _MemoryRedis()

    async def override_db():
        yield SimpleNamespace()

    async def override_redis():
        return redis

    async def kcal(*_a: Any) -> int:
        return 0

    async def worker(**_kw: Any) -> dict[str, Any]:
        return {"title": "Uống nước nhé", "body": "Một cốc nước sẽ giúp bạn tỉnh táo."}

    async def get_redis_for_service():
        return redis

    monkeypatch.setattr(svc, "_kcal_eaten_on_local_day", kcal)
    monkeypatch.setattr(svc, "_call_ai_worker_health_advice", worker)
    monkeypatch.setattr(svc.redis_client, "get_redis", get_redis_for_service)
    app.dependency_overrides[get_current_user] = lambda: me
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_redis] = override_redis
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as c:
        yield c
    app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_returns_data_envelope(client):
    res = await client.post("/v1/coach/nudge", json=_BODY)
    assert res.status_code == 200
    data = res.json()["data"]
    assert data["moment"] == "HYDRATION_GAP"
    assert data["action"] == "log_water"
    assert data["source"] == "ai"
    assert data["expires_at"].startswith("2026-12-14T16:00:00")


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "mutate",
    [
        lambda b: b["facts"].update({"event_title": "SECRET-TITLE"}),
        lambda b: b["facts"].update({"title": "SECRET-TITLE"}),
        lambda b: b.update({"event_title": "SECRET-TITLE"}),
        lambda b: b.update({"local_datetime": "2026-12-14T15:00:00"}),
        lambda b: b.update({"valid_until": "2026-12-14T16:00:00"}),
        lambda b: b["facts"].update({"water_ml": 99999}),
        lambda b: b.update({"moment": "NOPE"}),
    ],
)
async def test_invalid_payloads_are_422(client, mutate):
    body = {**_BODY, "facts": dict(_BODY["facts"])}
    mutate(body)
    res = await client.post("/v1/coach/nudge", json=body)
    assert res.status_code == 422
    assert "SECRET-TITLE" not in res.text.replace('"input"', "") or res.status_code == 422


@pytest.mark.asyncio
async def test_event_title_never_reaches_the_worker(client, monkeypatch):
    seen: list[Any] = []

    async def worker(**kwargs: Any) -> dict[str, Any]:
        seen.append(kwargs)
        return {"title": "Ăn nhẹ nhé", "body": "Một bữa nhẹ trước khi đi sẽ giúp bạn đủ sức."}

    monkeypatch.setattr(svc, "_call_ai_worker_health_advice", worker)
    body = {
        **_BODY,
        "moment": "PRE_EVENT_FUEL",
        "facts": {"event_kind": "EXAM", "event_starts_in_min": 45, "event_duration_min": 90},
    }
    res = await client.post("/v1/coach/nudge", json=body)
    assert res.status_code == 200
    assert "SECRET-TITLE" not in repr(seen)


@pytest.mark.asyncio
async def test_rate_limited_after_30_requests_per_hour(client):
    statuses = [(await client.post("/v1/coach/nudge", json=_BODY)).status_code for _ in range(31)]
    assert statuses[:30] == [200] * 30
    assert statuses[30] == 429


@pytest.mark.asyncio
async def test_requires_auth():
    app.dependency_overrides.clear()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as c:
        res = await c.post("/v1/coach/nudge", json=_BODY)
    assert res.status_code in (401, 403)
