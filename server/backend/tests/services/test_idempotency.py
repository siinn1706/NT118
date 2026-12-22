"""Unit tests for the Redis idempotency replay store (B7 review P0-1)."""
from __future__ import annotations

import asyncio
import uuid

import pytest

from app.services.idempotency import (
    IdempotencyOutcome,
    PENDING_SENTINEL,
    acquire_or_wait,
    fingerprint_payload,
    replay,
    store,
    try_acquire,
)


class _FakeRedis:
    """Minimal in-memory Redis fake supporting the calls the helper makes."""

    def __init__(self):
        self.values: dict[str, str] = {}

    async def get(self, key: str):
        return self.values.get(key)

    async def set(self, key: str, value: str, *, nx: bool = False, ex: int | None = None):
        if nx and key in self.values:
            return None
        self.values[key] = value
        return True

    async def delete(self, key: str) -> int:
        return 1 if self.values.pop(key, None) is not None else 0


@pytest.mark.asyncio
async def test_acquire_or_wait_returns_own_for_first_caller():
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    result = await acquire_or_wait(redis, "key-1", "meals.create", user_id=user_id)
    assert result.outcome is IdempotencyOutcome.OWN
    assert result.payload is None
    assert redis.values[f"idem:meals.create:{user_id}:key-1"] == PENDING_SENTINEL


@pytest.mark.asyncio
async def test_acquire_or_wait_returns_replay_when_envelope_already_stored():
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    envelope = {"data": {"id": "abc"}}
    await store(redis, "key-1", "meals.create", envelope, user_id=user_id)
    result = await acquire_or_wait(redis, "key-1", "meals.create", user_id=user_id)
    assert result.outcome is IdempotencyOutcome.REPLAY
    assert result.payload == envelope


@pytest.mark.asyncio
async def test_acquire_or_wait_isolates_different_users_with_same_key():
    redis = _FakeRedis()
    user_a = uuid.uuid4()
    user_b = uuid.uuid4()
    await store(redis, "shared-key", "meals.create", {"data": {"owner": "a"}}, user_id=user_a)

    result_b = await acquire_or_wait(redis, "shared-key", "meals.create", user_id=user_b)
    assert result_b.outcome is IdempotencyOutcome.OWN
    assert result_b.payload is None
    assert f"idem:meals.create:{user_a}:shared-key" in redis.values
    assert f"idem:meals.create:{user_b}:shared-key" in redis.values


@pytest.mark.asyncio
async def test_acquire_or_wait_two_concurrent_callers_one_owns_other_replays():
    """The TOCTOU race the previous code had: both callers used to proceed.
    With `acquire_or_wait`, only the OWN caller does the work; the second
    caller waits and gets the cached envelope back."""
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    envelope = {"data": {"id": "deadbeef"}}

    async def worker_a():
        result = await acquire_or_wait(redis, "race-key", "meals.create", user_id=user_id)
        if result.outcome is IdempotencyOutcome.OWN:
            # Simulate doing the work then storing the envelope.
            await asyncio.sleep(0.05)
            await store(redis, "race-key", "meals.create", envelope, user_id=user_id)
        return result.outcome

    async def worker_b():
        # Slight delay so worker_a wins the SETNX; then b polls for the result.
        await asyncio.sleep(0.01)
        result = await acquire_or_wait(redis, "race-key", "meals.create", user_id=user_id)
        return result

    a_outcome, b_result = await asyncio.gather(worker_a(), worker_b())
    assert a_outcome is IdempotencyOutcome.OWN
    assert b_result.outcome is IdempotencyOutcome.REPLAY
    assert b_result.payload == envelope


@pytest.mark.asyncio
async def test_acquire_or_wait_returns_conflict_when_peer_never_completes():
    """Peer crashed mid-request — the slot stays at the pending sentinel.
    After `wait_s`, we surface CONFLICT so the caller can return 409 instead
    of hanging the user's request indefinitely."""
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    # Pre-set the slot to pending — simulates a peer that already won SETNX.
    await try_acquire(redis, "stuck-key", "meals.create", user_id=user_id)
    result = await acquire_or_wait(
        redis,
        "stuck-key",
        "meals.create",
        user_id=user_id,
        wait_s=0.1,
        poll_interval_s=0.02,
    )
    assert result.outcome is IdempotencyOutcome.CONFLICT


@pytest.mark.asyncio
async def test_replay_skips_pending_sentinel():
    """`replay` must not return the in-flight sentinel as a real envelope."""
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    await try_acquire(redis, "k", "scope", user_id=user_id)
    assert await replay(redis, "k", "scope", user_id=user_id) is None


# ── fix 7: scoped ingest idempotency key ────────────────────────────


def test_build_scoped_ingest_key_is_deterministic():
    """Same (user, device, body) always produces the same key."""
    import uuid as _uuid
    from app.services.idempotency import build_scoped_ingest_key

    u = _uuid.uuid4()
    d = _uuid.uuid4()
    body = b'{"records":[]}'
    k1 = build_scoped_ingest_key(u, d, body)
    k2 = build_scoped_ingest_key(u, d, body)
    assert k1 == k2
    assert str(u) in k1
    assert str(d) in k1


def test_build_scoped_ingest_key_differs_by_user():
    """Different users must not share an idempotency slot even for identical bodies."""
    import uuid as _uuid
    from app.services.idempotency import build_scoped_ingest_key

    device = _uuid.uuid4()
    body = b'{"records":[]}'
    k_a = build_scoped_ingest_key(_uuid.uuid4(), device, body)
    k_b = build_scoped_ingest_key(_uuid.uuid4(), device, body)
    assert k_a != k_b


def test_build_scoped_ingest_key_differs_by_device():
    """Different devices for the same user must not share a slot."""
    import uuid as _uuid
    from app.services.idempotency import build_scoped_ingest_key

    user = _uuid.uuid4()
    body = b'{"records":[]}'
    k1 = build_scoped_ingest_key(user, _uuid.uuid4(), body)
    k2 = build_scoped_ingest_key(user, _uuid.uuid4(), body)
    assert k1 != k2


def test_build_scoped_ingest_key_differs_by_body():
    """Different bodies must produce different slots — changing content is
    not a replay of the previous call."""
    import uuid as _uuid
    from app.services.idempotency import build_scoped_ingest_key

    user = _uuid.uuid4()
    device = _uuid.uuid4()
    k1 = build_scoped_ingest_key(user, device, b'{"records":[]}')
    k2 = build_scoped_ingest_key(user, device, b'{"records":[{"external_id":"x"}]}')
    assert k1 != k2


@pytest.mark.asyncio
async def test_acquire_or_wait_replays_same_fingerprint():
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    envelope = {"data": {"id": "abc"}}
    fp = fingerprint_payload({"name": "Pho", "logged_at": "2026-05-28T06:30:00+00:00"})
    await store(redis, "key-1", "meals.create", envelope, user_id=user_id, fingerprint=fp)

    same_body_reordered = fingerprint_payload({"logged_at": "2026-05-28T06:30:00+00:00", "name": "Pho"})
    result = await acquire_or_wait(
        redis, "key-1", "meals.create", user_id=user_id, fingerprint=same_body_reordered
    )

    assert result.outcome is IdempotencyOutcome.REPLAY
    assert result.payload == envelope
    assert await replay(redis, "key-1", "meals.create", user_id=user_id) == envelope


@pytest.mark.asyncio
async def test_acquire_or_wait_rejects_key_reused_with_different_fingerprint():
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    await store(
        redis,
        "key-1",
        "meals.create",
        {"data": {"id": "abc"}},
        user_id=user_id,
        fingerprint=fingerprint_payload({"name": "Pho"}),
    )

    result = await acquire_or_wait(
        redis, "key-1", "meals.create", user_id=user_id, fingerprint=fingerprint_payload({"name": "Bun bo"})
    )

    assert result.outcome is IdempotencyOutcome.MISMATCH
    assert result.payload is None


@pytest.mark.asyncio
async def test_acquire_or_wait_detects_mismatch_after_waiting_on_peer():
    redis = _FakeRedis()
    user_id = uuid.uuid4()
    assert await try_acquire(redis, "key-1", "meals.create", user_id=user_id)

    async def _peer_finishes():
        await asyncio.sleep(0.02)
        await store(
            redis,
            "key-1",
            "meals.create",
            {"data": {"id": "abc"}},
            user_id=user_id,
            fingerprint=fingerprint_payload({"name": "Pho"}),
        )

    peer = asyncio.create_task(_peer_finishes())
    result = await acquire_or_wait(
        redis,
        "key-1",
        "meals.create",
        user_id=user_id,
        fingerprint=fingerprint_payload({"name": "Bun bo"}),
        wait_s=1.0,
        poll_interval_s=0.01,
    )
    await peer

    assert result.outcome is IdempotencyOutcome.MISMATCH
