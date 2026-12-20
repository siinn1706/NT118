import pytest
from fastapi import status

from app.api.v1.endpoints.auth import check_password_breach_endpoint
from app.exceptions import ApiException


@pytest.mark.asyncio
async def test_check_password_breach_returns_410() -> None:
    with pytest.raises(ApiException) as exc_info:
        await check_password_breach_endpoint()

    exc = exc_info.value
    assert exc.status_code == status.HTTP_410_GONE
    assert exc.detail["code"] == "ENDPOINT_GONE"
    assert "range" in exc.detail["message"].lower()


class _CountingRedis:
    def __init__(self) -> None:
        self.values: dict[str, int] = {}

    async def eval(self, _script: str, _numkeys: int, key: str, *_args):
        self.values[key] = self.values.get(key, 0) + 1
        return self.values[key]


@pytest.mark.asyncio
async def test_pwned_range_proxy_is_rate_limited_per_client_ip(monkeypatch) -> None:
    from httpx import ASGITransport, AsyncClient

    from app.adapters.redis_client import get_redis
    from app.main import app

    class _Upstream:
        status_code = 200
        text = "0018A45C4D1DEF81644B54AB7F969B88D65:1"

    class _FakeHttpClient:
        def __init__(self, *args, **kwargs):
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *exc):
            return False

        async def get(self, *args, **kwargs):
            return _Upstream()

    import httpx

    monkeypatch.setattr(httpx, "AsyncClient", _FakeHttpClient)
    fake_redis = _CountingRedis()
    app.dependency_overrides[get_redis] = lambda: fake_redis
    try:
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
            statuses = [
                (await client.get("/v1/auth/check-password-breach/range/ABCDE")).status_code
                for _ in range(61)
            ]
    finally:
        app.dependency_overrides.pop(get_redis, None)

    assert statuses[:60] == [200] * 60
    assert statuses[60] == status.HTTP_429_TOO_MANY_REQUESTS
    assert any(key.startswith("rate:pwned_check:") for key in fake_redis.values)
