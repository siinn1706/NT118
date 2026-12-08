"""Tests for atomic SOS rate-limit slots and TTL guarantees."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from redis.asyncio import from_url as redis_from_url

from app.adapters.database import get_db
from app.adapters.redis_client import _resolve_redis_url, get_redis
from app.api.v1.endpoints import emergency_sos as sos_endpoint
from app.core.config import settings
from app.core.security import get_current_user
from app.main import app
from app.services import emergency_sos as sos_svc
from tests.api.v1.test_emergency_sos_endpoint import FakeDb, FakeRedis, sos_body


@pytest_asyncio.fixture
async def live_redis():
    url = _resolve_redis_url()
    client = redis_from_url(url, decode_responses=True, socket_timeout=1.0, socket_connect_timeout=1.0)
    try:
        await client.ping()
    except Exception as exc:  # pragma: no cover
        await client.aclose()
        pytest.fail(f"Redis unavailable at {url}: {exc}")

    created_keys: list[str] = []
    try:
        yield client, created_keys
    finally:
        if created_keys:
            await client.delete(*created_keys)
        await client.aclose()


@pytest.mark.asyncio
async def test_take_and_release_rate_slot_on_fake_redis_preserves_ttl():
    redis = FakeRedis()
    uid = uuid.uuid4()
    key = sos_svc._RATE_KEY.format(user_id=uid)

    for _ in range(sos_svc.RATE_LIMIT_MAX):
        await sos_svc.take_rate_slot(redis, uid)

    assert redis.values[key] == sos_svc.RATE_LIMIT_MAX
    assert 0 < redis.ttls[key] <= sos_svc.RATE_LIMIT_WINDOW_S

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, uid)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.RATE_LIMIT_WINDOW_S
    assert redis.values[key] == sos_svc.RATE_LIMIT_MAX

    await sos_svc.release_rate_slot(redis, uid)
    assert redis.values[key] == sos_svc.RATE_LIMIT_MAX - 1
    assert 0 < redis.ttls[key] <= sos_svc.RATE_LIMIT_WINDOW_S

    # Releasing when missing must never create a negative or TTL-less key.
    missing_uid = uuid.uuid4()
    missing_key = sos_svc._RATE_KEY.format(user_id=missing_uid)
    await sos_svc.release_rate_slot(redis, missing_uid)
    assert missing_key not in redis.values
    assert missing_key not in redis.ttls


@pytest.mark.asyncio
async def test_atomic_rate_slot_always_carries_ttl_in_redis(live_redis):
    redis, created_keys = live_redis
    uid = uuid.uuid4()
    key = sos_svc._RATE_KEY.format(user_id=uid)
    created_keys.append(key)

    for _ in range(sos_svc.RATE_LIMIT_MAX):
        await sos_svc.take_rate_slot(redis, uid)

    ttl = await redis.ttl(key)
    assert 0 < ttl <= sos_svc.RATE_LIMIT_WINDOW_S
    assert int(await redis.get(key)) == sos_svc.RATE_LIMIT_MAX

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, uid)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.RATE_LIMIT_WINDOW_S
    assert int(await redis.get(key)) == sos_svc.RATE_LIMIT_MAX
    assert 0 < await redis.ttl(key) <= sos_svc.RATE_LIMIT_WINDOW_S


@pytest.mark.asyncio
async def test_atomic_rate_slot_heals_missing_ttl_and_release_never_recreates(live_redis):
    redis, created_keys = live_redis
    uid = uuid.uuid4()
    key = sos_svc._RATE_KEY.format(user_id=uid)
    created_keys.append(key)

    # Simulate a legacy key that lost its expiry (TTL == -1).
    await redis.set(key, 1)
    assert await redis.ttl(key) == -1

    await sos_svc.take_rate_slot(redis, uid)
    assert int(await redis.get(key)) == 2
    assert 0 < await redis.ttl(key) <= sos_svc.RATE_LIMIT_WINDOW_S

    # Release down to zero deletes the key cleanly rather than leaving 0/-1 behind.
    await sos_svc.release_rate_slot(redis, uid)
    await sos_svc.release_rate_slot(redis, uid)
    assert await redis.exists(key) == 0

    # Releasing an expired/missing key must not recreate it.
    await sos_svc.release_rate_slot(redis, uid)
    assert await redis.exists(key) == 0


@pytest.mark.asyncio
async def test_per_user_daily_email_cap_blocks_and_rolls_back_burst(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_email_cap", 10)
    monkeypatch.setattr(settings, "sos_global_hourly_email_cap", 200)

    # Two alerts of 5 recipients each consume the 10/day email cap.
    await sos_svc.take_rate_slot(redis, uid, email_count=5)
    await sos_svc.take_rate_slot(redis, uid, email_count=5)

    burst_key = sos_svc._RATE_KEY.format(user_id=uid)
    daily_key = sos_svc._USER_DAILY_KEY.format(user_id=uid)
    assert redis.values[burst_key] == 2
    assert redis.values[daily_key] == 10
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 10

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, uid, email_count=1)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.DAILY_WINDOW_S
    # Burst slot was rolled back so the rejection did not consume a burst slot.
    assert redis.values[burst_key] == 2
    assert redis.values[daily_key] == 10
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 10


@pytest.mark.asyncio
async def test_global_hourly_cap_blocks_across_users_and_rolls_back_user_buckets(monkeypatch):
    redis = FakeRedis()
    user_a = uuid.uuid4()
    user_b = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_email_cap", 10)
    monkeypatch.setattr(settings, "sos_global_hourly_email_cap", 7)

    await sos_svc.take_rate_slot(redis, user_a, email_count=5)

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, user_b, email_count=3)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.GLOBAL_HOURLY_WINDOW_S

    # user_b's burst and daily buckets were rolled back cleanly.
    assert sos_svc._RATE_KEY.format(user_id=user_b) not in redis.values
    assert sos_svc._USER_DAILY_KEY.format(user_id=user_b) not in redis.values
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 5


@pytest.mark.asyncio
async def test_endpoint_enforces_daily_cap_and_sets_retry_after_header(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    me = uuid.UUID(str(uid))
    user = type("User", (), {"id": me, "username": "an", "display_name": "An", "email": "an@example.com"})()
    profile = type(
        "Profile",
        (),
        {
            "full_name": "An",
            "emergency_contacts": [
                {"name": f"C{i}", "phone": "0900", "email": f"c{i}@example.com"}
                for i in range(5)
            ],
        },
    )()

    monkeypatch.setattr(settings, "sos_daily_email_cap", 6)
    monkeypatch.setattr(settings, "sos_global_hourly_email_cap", 200)
    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "test-password")
    monkeypatch.setattr(sos_svc.email_client, "send_email", lambda *a, **kw: None)

    async def fake_audit(**_kwargs):
        return None

    monkeypatch.setattr(sos_endpoint, "audit", fake_audit)

    async def override_user():
        return user

    async def override_db():
        yield FakeDb(profile)

    app.dependency_overrides[get_current_user] = override_user
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_redis] = lambda: redis
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as c:
            first = await c.post("/v1/emergency/sos", json=sos_body("evt-daily-0001"))
            assert first.status_code == 200

            second = await c.post("/v1/emergency/sos", json=sos_body("evt-daily-0002"))
            assert second.status_code == 429
            assert second.headers["Retry-After"] == str(sos_svc.DAILY_WINDOW_S)
            assert f"retry_after_s={sos_svc.DAILY_WINDOW_S}" in str(second.json())
    finally:
        app.dependency_overrides.clear()

