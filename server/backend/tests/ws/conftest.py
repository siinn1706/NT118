"""Shared WS test fixtures.

The first-frame auth fails closed when the ticket revocation store is
unreachable, so WS tests must not depend on a local Redis. This autouse
fixture swaps in an in-memory store; tests that need a revoked ticket or an
outage mutate ``ws_revocation_store`` directly.
"""
from __future__ import annotations

import pytest

from app.ws import auth_first_frame


class FakeRevocationStore:
    def __init__(self) -> None:
        self.revoked: set[str] = set()
        self.error: BaseException | None = None
        self.ttls: dict[str, int | None] = {}

    async def exists(self, key: str) -> int:
        if self.error is not None:
            raise self.error
        return int(key in self.revoked)

    async def set(self, key: str, value: str, *, ex: int | None = None, nx: bool = False) -> bool | None:
        """Mirror redis-py SET: with ``nx`` it returns None when the key exists."""
        if self.error is not None:
            raise self.error
        if nx and key in self.revoked:
            return None
        self.revoked.add(key)
        self.ttls[key] = ex
        return True


@pytest.fixture(autouse=True)
def ws_revocation_store(monkeypatch: pytest.MonkeyPatch) -> FakeRevocationStore:
    store = FakeRevocationStore()

    async def _get_store():
        return store

    monkeypatch.setattr(auth_first_frame, "get_redis", _get_store)
    return store
