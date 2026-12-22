"""Password checks of a signed-in user against live Postgres and Redis: two real sessions, real tokens."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete

from app.adapters.database import AsyncSessionLocal, engine
from app.adapters.redis_client import close_redis
from app.api.v1.endpoints import auth as auth_endpoints
from app.core.security import hash_password
from app.main import app
from app.models import health_goal  # noqa: F401
from app.models.core import User

pytestmark = pytest.mark.asyncio

CURRENT = "OldStrongPass!234"
NEW = "NewStrongPass!567"


@pytest_asyncio.fixture
async def email(monkeypatch):
    async def not_breached(_password):
        return False, 0

    monkeypatch.setattr(auth_endpoints, "check_password_breach", not_breached)
    uid = uuid.uuid4()
    address = f"pw-{uid.hex[:10]}@example.com"
    async with AsyncSessionLocal() as db:
        db.add(
            User(
                id=uid,
                email=address,
                username=f"pw_{uid.hex[:10]}",
                display_name="Password",
                hashed_password=hash_password(CURRENT),
            )
        )
        await db.commit()
    try:
        yield address
    finally:
        async with AsyncSessionLocal() as db:
            await db.execute(delete(User).where(User.id == uid))
            await db.commit()
        await close_redis()
        await engine.dispose()


@pytest_asyncio.fixture
async def client():
    # A random source address keeps the per-IP login limit from carrying over between runs.
    host = f"10.{uuid.uuid4().int % 250}.{uuid.uuid4().int % 250}.7"
    async with AsyncClient(transport=ASGITransport(app=app, client=(host, 1)), base_url="http://test") as http:
        yield http


async def _sign_in(client: AsyncClient, email: str) -> dict:
    response = await client.post("/v1/auth/login", json={"identifier": email, "password": CURRENT})
    assert response.status_code == 200, response.json().get("error")
    return response.json()["data"]


def _bearer(session: dict) -> dict[str, str]:
    return {"Authorization": f"Bearer {session['access_token']}"}


async def _me(client: AsyncClient, session: dict) -> int:
    return (await client.get("/v1/users/me", headers=_bearer(session))).status_code


async def _refresh(client: AsyncClient, session: dict) -> int:
    body = {"refresh_token": session["refresh_token"]}
    return (await client.post("/v1/auth/refresh", json=body)).status_code


async def test_changing_the_password_ends_other_sessions_at_once(client, email):
    mine, other = await _sign_in(client, email), await _sign_in(client, email)
    assert await _me(client, other) == 200
    # The cutoff has one-second resolution, like the `iat` claim it is compared with.
    await _wait_for_next_second()

    response = await client.post(
        "/v1/auth/change-password",
        json={"current_password": CURRENT, "new_password": NEW},
        headers=_bearer(mine),
    )

    assert response.status_code == 200
    renewed = response.json()["data"]
    assert await _me(client, other) == 401
    assert await _refresh(client, other) == 401
    assert await _me(client, mine) == 401
    assert await _me(client, renewed) == 200
    assert await _refresh(client, renewed) == 200


async def test_account_deletion_limits_password_guesses(client, email):
    session = await _sign_in(client, email)
    statuses = [
        (
            await client.request(
                "DELETE",
                "/v1/users/me",
                json={"confirmation_email": email, "password": "WrongPass!999"},
                headers=_bearer(session),
            )
        ).status_code
        for _ in range(6)
    ]
    assert statuses == [422] * 5 + [429]
    assert await _me(client, session) == 200


async def _wait_for_next_second() -> None:
    import asyncio
    import time

    await asyncio.sleep(1.05 - time.time() % 1)
