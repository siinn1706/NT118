"""Redis-backed idempotency replay store.

Implements the api-conventions.md `Idempotency-Key` contract:
  * Mutating routes accept an optional `Idempotency-Key` header (UUID v4).
  * The first request executes; the response envelope is cached for 24h.
  * Replays within the window return the **same** envelope (same status code).

The high-level helper is `acquire_or_wait()` — it does the only correct
sequence: SETNX-acquire, and on contention POLL the slot until either the
peer stores its envelope or the in-flight TTL expires (in which case we
treat the slot as orphaned and return CONFLICT to the caller).

`try_acquire` / `replay` / `store` / `release` remain available as
lower-level primitives for callers that need bespoke flow.

Scope is a per-route bucket (e.g. `"meals.create"`) so two unrelated POSTs
can share the same client-supplied key without colliding.

Callers may bind a key to a request fingerprint (see `fingerprint_payload`).
The fingerprint is stored next to the cached envelope, and a later request
that reuses the key with a different fingerprint resolves to MISMATCH instead
of silently replaying the first response for a different payload.
"""
from __future__ import annotations

import asyncio
import enum
import hashlib
import json
import logging
import uuid
from dataclasses import dataclass
from typing import Any, Optional

from redis.asyncio import Redis

logger = logging.getLogger(__name__)

DEFAULT_TTL_S = 24 * 3600  # 24 hours per api-conventions.md
PENDING_TTL_S = 60         # marker for in-flight requests; replaced on store()
PENDING_SENTINEL = "__pending__"

# Polling cadence used by `acquire_or_wait` while another worker is in flight.
_POLL_INTERVAL_S = 0.1
_DEFAULT_WAIT_S = 5.0


class IdempotencyOutcome(enum.Enum):
    """High-level result of `acquire_or_wait`."""

    OWN = "own"          # caller should perform the work then call `store`
    REPLAY = "replay"    # cached envelope returned (return it verbatim)
    CONFLICT = "conflict"  # peer is still in flight past the wait timeout
    MISMATCH = "mismatch"  # key already used for a request with a different fingerprint


@dataclass
class IdempotencyResult:
    outcome: IdempotencyOutcome
    payload: Optional[dict[str, Any]] = None  # set when outcome == REPLAY


# Stored entries that carry a fingerprint wrap the envelope in these fields.
# Entries without them (no fingerprint supplied) are the bare envelope.
_FINGERPRINT_FIELD = "__idem_fingerprint__"
_ENVELOPE_FIELD = "__idem_envelope__"


def _key(key: str, scope: str, user_id: uuid.UUID) -> str:
    return f"idem:{scope}:{user_id}:{key}"


def fingerprint_payload(value: Any) -> str:
    """Stable SHA-256 of a JSON-compatible request payload.

    Keys are sorted so semantically equal JSON bodies hash the same regardless
    of field order; non-JSON scalars (datetimes, UUIDs) are stringified.
    """
    canonical = json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, default=str)
    # JSON may decode to an unpaired surrogate; "surrogatepass" hashes it instead of raising, and leaves the hash of
    # every valid body unchanged, so keys stored before this change still match.
    return hashlib.sha256(canonical.encode("utf-8", errors="surrogatepass")).hexdigest()


def build_scoped_ingest_key(
    user_id: uuid.UUID,
    device_id: uuid.UUID,
    raw_body: bytes,
) -> str:
    """Content-addressed idempotency key for health-connect ingest.

    Scoped to (user, device, body) so two users supplying the same
    Idempotency-Key header value cannot cross-replay each other's data,
    and re-posting a different body with the same header produces a fresh
    slot rather than replaying the old result.

    The SHA-256 digest is truncated to 32 hex chars (128 bits of collision
    resistance) to keep the Redis key at a manageable length.
    """
    body_digest = hashlib.sha256(raw_body).hexdigest()[:32]
    return f"{user_id}:{device_id}:{body_digest}"


async def try_acquire(redis: Redis, key: str, scope: str, *, user_id: uuid.UUID) -> bool:
    """Atomically claim the idempotency slot.

    Returns True if this is the first time we've seen this key for this scope
    and user (caller should run the work and then call `store`). Returns False
    if the slot is already taken — caller should call `replay` to fetch the
    cached envelope (or, if still pending, decide whether to wait or 409).
    """
    storage_key = _key(key, scope, user_id)
    set_result = await redis.set(storage_key, PENDING_SENTINEL, nx=True, ex=PENDING_TTL_S)
    return bool(set_result)


async def _load(
    redis: Redis,
    key: str,
    scope: str,
    *,
    user_id: uuid.UUID,
) -> Optional[tuple[dict[str, Any], Optional[str]]]:
    """Return `(envelope, fingerprint)` for a stored entry, or None if not yet stored."""
    raw = await redis.get(_key(key, scope, user_id))
    if raw is None or raw == PENDING_SENTINEL:
        return None
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        logger.warning("Corrupted idempotency entry for %s/%s/%s; discarding", scope, user_id, key)
        return None
    if isinstance(data, dict) and _ENVELOPE_FIELD in data:
        fingerprint = data.get(_FINGERPRINT_FIELD)
        return data[_ENVELOPE_FIELD], fingerprint if isinstance(fingerprint, str) else None
    return data, None


async def replay(
    redis: Redis,
    key: str,
    scope: str,
    *,
    user_id: uuid.UUID,
) -> Optional[dict[str, Any]]:
    """Return the previously stored envelope, or None if not yet stored."""
    loaded = await _load(redis, key, scope, user_id=user_id)
    return loaded[0] if loaded is not None else None


async def store(
    redis: Redis,
    key: str,
    scope: str,
    payload: dict[str, Any],
    *,
    user_id: uuid.UUID,
    ttl_s: int = DEFAULT_TTL_S,
    fingerprint: Optional[str] = None,
) -> None:
    """Persist the response envelope under the idempotency key for `ttl_s`.

    When `fingerprint` is given it is stored with the envelope so later
    requests reusing the key with a different payload resolve to MISMATCH.
    """
    value: Any = payload
    if fingerprint is not None:
        value = {_FINGERPRINT_FIELD: fingerprint, _ENVELOPE_FIELD: payload}
    await redis.set(_key(key, scope, user_id), json.dumps(value), ex=ttl_s)


async def release(redis: Redis, key: str, scope: str, *, user_id: uuid.UUID) -> None:
    """Drop a pending claim (e.g. when the work failed and we want a retry)."""
    await redis.delete(_key(key, scope, user_id))


async def acquire_or_wait(
    redis: Redis,
    key: str,
    scope: str,
    *,
    user_id: uuid.UUID,
    wait_s: float = _DEFAULT_WAIT_S,
    poll_interval_s: float = _POLL_INTERVAL_S,
    fingerprint: Optional[str] = None,
) -> IdempotencyResult:
    """Race-free idempotency entry point.

    Resolves the three possible states in one call:
      * OWN     — this caller acquired the slot; perform the work, then
                  call `store(redis, key, scope, envelope, user_id=...)`.
      * REPLAY  — a previous successful response is in the cache; return
                  `result.payload` verbatim.
      * CONFLICT — another caller has been holding the slot for longer than
                  `wait_s` (slow upstream, or crashed worker that never
                  cleared the marker). Surface 409 to the caller; the
                  pending TTL on the slot will expire on its own.
      * MISMATCH — `fingerprint` was given and the stored response belongs to
                  a request with a different fingerprint. Surface 422; the
                  original response is never replayed for a different payload.
    """
    def _resolve(loaded: tuple[dict[str, Any], Optional[str]]) -> IdempotencyResult:
        envelope, stored_fingerprint = loaded
        if fingerprint is not None and stored_fingerprint is not None and stored_fingerprint != fingerprint:
            return IdempotencyResult(IdempotencyOutcome.MISMATCH)
        return IdempotencyResult(IdempotencyOutcome.REPLAY, payload=envelope)

    # 1. Already-stored response? Return it.
    loaded = await _load(redis, key, scope, user_id=user_id)
    if loaded is not None:
        return _resolve(loaded)

    # 2. Try to acquire the slot ourselves.
    if await try_acquire(redis, key, scope, user_id=user_id):
        return IdempotencyResult(IdempotencyOutcome.OWN)

    # 3. Slot is taken — poll until the peer stores its envelope or we time out.
    deadline = asyncio.get_event_loop().time() + wait_s
    while asyncio.get_event_loop().time() < deadline:
        await asyncio.sleep(poll_interval_s)
        loaded = await _load(redis, key, scope, user_id=user_id)
        if loaded is not None:
            return _resolve(loaded)

    return IdempotencyResult(IdempotencyOutcome.CONFLICT)
