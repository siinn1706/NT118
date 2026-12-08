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


def _next_burst_window(redis: FakeRedis, user_id: uuid.UUID) -> None:
    """Let the 10-minute burst window lapse without touching the daily bucket."""
    redis.values.pop(sos_svc._RATE_KEY.format(user_id=user_id), None)
    redis.ttls.pop(sos_svc._RATE_KEY.format(user_id=user_id), None)


@pytest.mark.asyncio
async def test_per_user_daily_cap_counts_alerts_and_rolls_back_burst(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_alert_cap", 4)
    monkeypatch.setattr(settings, "sos_global_hourly_alert_cap", 200)

    for sent in range(4):
        if sent == sos_svc.RATE_LIMIT_MAX:
            _next_burst_window(redis, uid)
        await sos_svc.take_rate_slot(redis, uid, has_recipients=True)

    burst_key = sos_svc._RATE_KEY.format(user_id=uid)
    daily_key = sos_svc._USER_DAILY_KEY.format(user_id=uid)
    assert redis.values[burst_key] == 1
    assert redis.values[daily_key] == 4
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 4

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, uid, has_recipients=True)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.DAILY_WINDOW_S
    # The rejection did not consume a burst slot or touch the other buckets.
    assert redis.values[burst_key] == 1
    assert redis.values[daily_key] == 4
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 4


@pytest.mark.asyncio
async def test_alert_without_email_recipients_skips_daily_and_global_caps(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_alert_cap", 1)

    await sos_svc.take_rate_slot(redis, uid)
    assert sos_svc._USER_DAILY_KEY.format(user_id=uid) not in redis.values
    assert sos_svc._GLOBAL_HOURLY_KEY not in redis.values


@pytest.mark.asyncio
async def test_global_hourly_cap_blocks_repeat_alerts_and_rolls_back_user_buckets(monkeypatch):
    redis = FakeRedis()
    user_a = uuid.uuid4()
    user_b = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_alert_cap", 10)
    monkeypatch.setattr(settings, "sos_global_hourly_alert_cap", 2)

    await sos_svc.take_rate_slot(redis, user_a, has_recipients=True)
    await sos_svc.take_rate_slot(redis, user_b, has_recipients=True)
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 2

    with pytest.raises(sos_svc.SosRateLimited) as exc_info:
        await sos_svc.take_rate_slot(redis, user_a, has_recipients=True)
    assert 0 < exc_info.value.retry_after_s <= sos_svc.GLOBAL_HOURLY_WINDOW_S

    # user_a's burst and daily buckets were rolled back to the first alert only.
    assert redis.values[sos_svc._RATE_KEY.format(user_id=user_a)] == 1
    assert redis.values[sos_svc._USER_DAILY_KEY.format(user_id=user_a)] == 1
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 2


@pytest.mark.asyncio
async def test_first_alert_of_the_day_passes_when_global_cap_is_reached(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    monkeypatch.setattr(settings, "sos_daily_alert_cap", 10)
    monkeypatch.setattr(settings, "sos_global_hourly_alert_cap", 50)
    # Other accounts have already used the whole global hour.
    redis.values[sos_svc._GLOBAL_HOURLY_KEY] = 50
    redis.ttls[sos_svc._GLOBAL_HOURLY_KEY] = sos_svc.GLOBAL_HOURLY_WINDOW_S

    await sos_svc.take_rate_slot(redis, uid, has_recipients=True)
    assert redis.values[sos_svc._USER_DAILY_KEY.format(user_id=uid)] == 1
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 51

    # The same user's next alert is subject to the global cap again.
    with pytest.raises(sos_svc.SosRateLimited):
        await sos_svc.take_rate_slot(redis, uid, has_recipients=True)
    assert redis.values[sos_svc._USER_DAILY_KEY.format(user_id=uid)] == 1

    # Releasing the first alert returns its global unit too.
    await sos_svc.release_rate_slot(redis, uid, has_recipients=True)
    assert sos_svc._USER_DAILY_KEY.format(user_id=uid) not in redis.values
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 50


@pytest.mark.asyncio
async def test_first_alert_bypasses_full_global_cap_in_redis(live_redis, monkeypatch):
    redis, created_keys = live_redis
    uid = uuid.uuid4()
    global_key = f"{sos_svc._GLOBAL_HOURLY_KEY}:test:{uuid.uuid4().hex}"
    monkeypatch.setattr(sos_svc, "_GLOBAL_HOURLY_KEY", global_key)
    monkeypatch.setattr(settings, "sos_global_hourly_alert_cap", 1)
    created_keys += [
        global_key,
        sos_svc._RATE_KEY.format(user_id=uid),
        sos_svc._USER_DAILY_KEY.format(user_id=uid),
    ]
    await redis.set(global_key, 1, ex=sos_svc.GLOBAL_HOURLY_WINDOW_S)

    await sos_svc.take_rate_slot(redis, uid, has_recipients=True)
    assert int(await redis.get(global_key)) == 2
    assert 0 < await redis.ttl(global_key) <= sos_svc.GLOBAL_HOURLY_WINDOW_S

    with pytest.raises(sos_svc.SosRateLimited):
        await sos_svc.take_rate_slot(redis, uid, has_recipients=True)
    assert int(await redis.get(global_key)) == 2
    assert int(await redis.get(sos_svc._USER_DAILY_KEY.format(user_id=uid))) == 1


def _five_contact_owner(uid: uuid.UUID):
    user = type("User", (), {"id": uid, "username": "an", "display_name": "An", "email": "an@example.com"})()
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
    return user, profile


@pytest.mark.asyncio
async def test_five_contact_user_gets_daily_cap_of_alerts_then_retry_after(monkeypatch):
    redis = FakeRedis()
    uid = uuid.uuid4()
    user, profile = _five_contact_owner(uid)
    sent: list[str] = []

    monkeypatch.setattr(settings, "sos_daily_alert_cap", 10)
    monkeypatch.setattr(settings, "sos_global_hourly_alert_cap", 50)
    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "test-password")
    monkeypatch.setattr(sos_svc.email_client, "send_email", lambda to, *a, **kw: sent.append(to))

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
            for n in range(10):
                if n and n % sos_svc.RATE_LIMIT_MAX == 0:
                    _next_burst_window(redis, uid)
                res = await c.post("/v1/emergency/sos", json=sos_body(f"evt-daily-{n:04d}"))
                assert res.status_code == 200, n
                assert res.json()["data"]["emailed"] == 5

            _next_burst_window(redis, uid)
            capped = await c.post("/v1/emergency/sos", json=sos_body("evt-daily-0010"))
            assert capped.status_code == 429
            assert capped.headers["Retry-After"] == str(sos_svc.DAILY_WINDOW_S)
            assert f"retry_after_s={sos_svc.DAILY_WINDOW_S}" in str(capped.json())
    finally:
        app.dependency_overrides.clear()

    assert len(sent) == 50
