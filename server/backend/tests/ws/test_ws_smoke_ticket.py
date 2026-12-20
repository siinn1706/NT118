"""GET /v1/ws/smoke-ticket: secret gate, isolated subject, and ticket shape."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.api.v1.endpoints import ws_smoke_ticket as smoke_ep
from app.core.security import decode_token_with_type
from app.main import app

STRONG_SECRET = "smoke-" + "Z" * 40
SMOKE_USER_ID = str(uuid.uuid4())


@pytest_asyncio.fixture
async def client(monkeypatch):
    monkeypatch.setattr(smoke_ep.settings, "ws_smoke_secret", STRONG_SECRET)
    monkeypatch.setattr(smoke_ep.settings, "ws_smoke_user_id", SMOKE_USER_ID)

    async def not_ai_bot(_user_id):
        return False

    monkeypatch.setattr(smoke_ep, "_is_ai_bot", not_ai_bot)
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as c:
        yield c


@pytest.mark.asyncio
async def test_route_is_mounted_once_under_v1(client):
    paths = {route.path for route in app.routes}
    assert "/v1/ws/smoke-ticket" in paths
    assert "/v1/api/v1/ws/smoke-ticket" not in paths


@pytest.mark.asyncio
async def test_valid_secret_mints_ticket_for_isolated_smoke_user(client):
    res = await client.get("/v1/ws/smoke-ticket", headers={"X-Smoke-Secret": STRONG_SECRET})
    assert res.status_code == 200
    claims = decode_token_with_type(res.json()["ticket"], expected_type="ws_ticket", allow_legacy_access=False)
    assert claims["sub"] == SMOKE_USER_ID
    assert claims["sub"] != "00000000-0000-0000-0000-000000000000"
    assert claims["exp"] - claims["iat"] <= 30


@pytest.mark.asyncio
async def test_wrong_secret_is_rejected(client):
    res = await client.get("/v1/ws/smoke-ticket", headers={"X-Smoke-Secret": STRONG_SECRET + "x"})
    assert res.status_code == 403


@pytest.mark.asyncio
async def test_missing_header_is_rejected(client):
    res = await client.get("/v1/ws/smoke-ticket")
    assert res.status_code in (403, 422)


@pytest.mark.asyncio
async def test_weak_configured_secret_disables_endpoint(client, monkeypatch):
    weak = "short-secret"
    monkeypatch.setattr(smoke_ep.settings, "ws_smoke_secret", weak)
    res = await client.get("/v1/ws/smoke-ticket", headers={"X-Smoke-Secret": weak})
    assert res.status_code == 403


@pytest.mark.asyncio
@pytest.mark.parametrize("user_id", ["", "not-a-uuid"])
async def test_missing_smoke_user_disables_endpoint(client, monkeypatch, user_id):
    monkeypatch.setattr(smoke_ep.settings, "ws_smoke_user_id", user_id)
    res = await client.get("/v1/ws/smoke-ticket", headers={"X-Smoke-Secret": STRONG_SECRET})
    assert res.status_code == 403


@pytest.mark.asyncio
async def test_ai_bot_is_never_a_smoke_subject(client, monkeypatch):
    async def is_ai_bot(_user_id):
        return True

    monkeypatch.setattr(smoke_ep, "_is_ai_bot", is_ai_bot)
    res = await client.get("/v1/ws/smoke-ticket", headers={"X-Smoke-Secret": STRONG_SECRET})
    assert res.status_code == 403
