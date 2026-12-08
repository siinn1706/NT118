"""Tests for atomic SOS rate-limit slots and TTL guarantees."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from redis.asyncio import from_url as redis_from_url

from app.adapters.redis_client import _resolve_redis_url
from app.services import emergency_sos as sos_svc
from tests.api.v1.test_emergency_sos_endpoint import FakeRedis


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
