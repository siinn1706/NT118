"""GET /v1/health-goals through the real app, with the service stubbed."""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.adapters.database import get_db
from app.core.security import get_current_user
from app.main import app
from app.services.health_goal import HealthGoalService

pytestmark = pytest.mark.asyncio


@pytest_asyncio.fixture
async def client():
    app.dependency_overrides[get_current_user] = lambda: SimpleNamespace(id=uuid.uuid4())
    app.dependency_overrides[get_db] = lambda: None
    try:
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as http:
            yield http
    finally:
        app.dependency_overrides.clear()


def _stored(monkeypatch, goal):
    async def get_by_user(self, db, user_id):
        return goal

    monkeypatch.setattr(HealthGoalService, "get_by_user", get_by_user)


async def test_user_without_a_goal_gets_null(client, monkeypatch):
    _stored(monkeypatch, None)
    response = await client.get("/v1/health-goals")
    assert response.status_code == 200
    assert response.json() == {"data": None}


async def test_stored_goal_is_returned(client, monkeypatch):
    now = datetime.datetime.now(datetime.timezone.utc)
    goal = SimpleNamespace(
        id=uuid.uuid4(), user_id=uuid.uuid4(), target_weight_kg=60.0, deadline=None, created_at=now, updated_at=now
    )
    _stored(monkeypatch, goal)
    response = await client.get("/v1/health-goals")
    assert response.status_code == 200
    assert response.json()["data"]["target_weight_kg"] == 60.0
