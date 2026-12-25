from __future__ import annotations

from types import SimpleNamespace

import pytest
from fastapi import Response

from app.api.v1.endpoints import emergency_public as ep_mod
from app.exceptions import ApiException


class _FakeRedis:
    def __init__(self):
        self.counts: dict[str, int] = {}

    async def incr(self, key: str) -> int:
        self.counts[key] = self.counts.get(key, 0) + 1
        return self.counts[key]

    async def expire(self, _key: str, _ttl: int) -> None:
        return None

    async def ttl(self, _key: str) -> int:
        return 300

    async def eval(self, _script: str, _numkeys: int, key: str, _window: str) -> int:
        self.counts[key] = self.counts.get(key, 0) + 1
        return self.counts[key]


def _make_request(peer: str | None, headers: dict[str, str] | None = None):
    return SimpleNamespace(
        client=SimpleNamespace(host=peer) if peer is not None else None,
        headers={k.lower(): v for k, v in (headers or {}).items()},
    )


@pytest.mark.asyncio
async def test_public_card_rate_limit_keys_on_cf_ip_behind_trusted_proxy(monkeypatch):
    redis = _FakeRedis()

    async def _missing_token(_db, *, plaintext_token: str):
        return None

    monkeypatch.setattr(ep_mod.emergency_svc, "lookup_active_token", _missing_token)

    for visitor in ("198.51.100.10", "198.51.100.20"):
        req = _make_request("172.18.0.4", {"CF-Connecting-IP": visitor})
        with pytest.raises(ApiException) as exc_info:
            await ep_mod.get_public_emergency_card(
                token="a" * 24,
                request=req,
                response=Response(),
                db=SimpleNamespace(),
                redis=redis,
            )
        assert exc_info.value.status_code == 410

    assert "rl:emerg:public:198.51.100.0/24" in redis.counts
    assert len(redis.counts) == 1  # both visitors in same /24 -> try distinct /24 below

    req_other = _make_request("172.18.0.4", {"CF-Connecting-IP": "203.0.113.5"})
    with pytest.raises(ApiException):
        await ep_mod.get_public_emergency_card(
            token="a" * 24,
            request=req_other,
            response=Response(),
            db=SimpleNamespace(),
            redis=redis,
        )
    assert "rl:emerg:public:203.0.113.0/24" in redis.counts


@pytest.mark.asyncio
async def test_public_card_ignores_spoofed_xff_from_untrusted_peer(monkeypatch):
    redis = _FakeRedis()

    async def _missing_token(_db, *, plaintext_token: str):
        return None

    monkeypatch.setattr(ep_mod.emergency_svc, "lookup_active_token", _missing_token)

    req = _make_request(
        "203.0.113.99",
        {"X-Forwarded-For": "198.51.100.5", "CF-Connecting-IP": "198.51.100.6"},
    )
    with pytest.raises(ApiException):
        await ep_mod.get_public_emergency_card(
            token="a" * 24,
            request=req,
            response=Response(),
            db=SimpleNamespace(),
            redis=redis,
        )

    assert list(redis.counts.keys()) == ["rl:emerg:public:203.0.113.0/24"]


@pytest.mark.asyncio
async def test_public_card_missing_client_ip_returns_400():
    with pytest.raises(ApiException) as exc_info:
        await ep_mod.get_public_emergency_card(
            token="a" * 24,
            request=_make_request(None),
            response=Response(),
            db=SimpleNamespace(),
            redis=_FakeRedis(),
        )
    assert exc_info.value.status_code == 400
    assert exc_info.value.detail["code"] == "MISSING_CLIENT_IP"


@pytest.mark.asyncio
async def test_public_card_rate_limit_tells_the_caller_when_to_retry(monkeypatch):
    async def _missing_token(_db, *, plaintext_token: str):
        return None

    monkeypatch.setattr(ep_mod.emergency_svc, "lookup_active_token", _missing_token)
    redis = _FakeRedis()
    redis.counts["rl:emerg:public:198.51.100.0/24"] = ep_mod._RATE_LIMIT_MAX

    with pytest.raises(ApiException) as exc_info:
        await ep_mod.get_public_emergency_card(
            token="a" * 24,
            request=_make_request("172.18.0.4", {"CF-Connecting-IP": "198.51.100.10"}),
            response=Response(),
            db=SimpleNamespace(),
            redis=redis,
        )

    assert exc_info.value.status_code == 429
    assert exc_info.value.headers == {"Retry-After": "300"}
    assert exc_info.value.detail["details"] == {"retry_after_s": 300}
