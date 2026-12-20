from __future__ import annotations

import datetime
import itertools
import uuid
from typing import Any

import pytest

from app.schemas.coach import CoachFacts, CoachMoment, CoachNudgeRequest
from app.services import coach_nudge as svc

_TZ = datetime.timezone(datetime.timedelta(hours=7))
_NOW = datetime.datetime(2026, 12, 14, 18, 0, tzinfo=_TZ)


class _FakeRedis:
    def __init__(self, *, fail: bool = False) -> None:
        self.store: dict[str, str] = {}
        self.counts: dict[str, int] = {}
        self.fail = fail

    async def get(self, key: str):
        if self.fail:
            raise ConnectionError("redis down")
        return self.store.get(key)

    async def setex(self, key: str, _ttl: int, value: str) -> None:
        if self.fail:
            raise ConnectionError("redis down")
        self.store[key] = value

    async def incr(self, key: str) -> int:
        if self.fail:
            raise ConnectionError("redis down")
        self.counts[key] = self.counts.get(key, 0) + 1
        return self.counts[key]

    async def expire(self, *_a: Any) -> None:
        return None

    async def eval(self, _script: str, _numkeys: int, key: str, *_args: Any) -> int:
        if self.fail:
            raise ConnectionError("redis down")
        self.counts[key] = self.counts.get(key, 0) + 1
        return self.counts[key]


class _EmptyDb:
    async def execute(self, _stmt: Any):
        class _R:
            def scalars(self_inner):
                return self_inner

            def all(self_inner):
                return []

        return _R()


def _user():
    return type("User", (), {"id": uuid.uuid4(), "profile": None})()


def _request(moment=CoachMoment.MEAL_DINNER, **facts: Any) -> CoachNudgeRequest:
    return CoachNudgeRequest(
        moment=moment,
        local_datetime=_NOW,
        valid_until=_NOW + datetime.timedelta(minutes=90),
        facts=CoachFacts(**facts),
    )


@pytest.fixture
def redis(monkeypatch):
    fake = _FakeRedis()

    async def get_redis():
        return fake

    monkeypatch.setattr(svc.redis_client, "get_redis", get_redis)
    return fake


def _worker(monkeypatch, result: Any = None, exc: Exception | None = None) -> list[dict[str, Any]]:
    calls: list[dict[str, Any]] = []

    async def fake(**kwargs: Any) -> dict[str, Any]:
        calls.append(kwargs)
        if exc:
            raise exc
        return result

    monkeypatch.setattr(svc, "_call_ai_worker_health_advice", fake)
    return calls


@pytest.mark.asyncio
async def test_ai_copy_is_returned_and_cached(redis, monkeypatch):
    calls = _worker(monkeypatch, {"title": "Bữa tối nhẹ", "body": "Cá và rau là vừa đẹp."})
    user = _user()
    first = await svc.get_coach_nudge(db=_EmptyDb(), user=user, request=_request(kcal_left=600))
    second = await svc.get_coach_nudge(db=_EmptyDb(), user=user, request=_request(kcal_left=620))
    assert first.source == "ai" and second.source == "ai"
    assert first.expires_at == _NOW + datetime.timedelta(minutes=90)
    assert first.action == "log_meal"
    assert len(calls) == 1  # similar facts hit the cache


@pytest.mark.asyncio
async def test_surface_is_coach_and_no_free_text_in_evidence(redis, monkeypatch):
    calls = _worker(monkeypatch, {"title": "Uống nước", "body": "Một cốc nước nhé."})
    await svc.get_coach_nudge(
        db=_EmptyDb(),
        user=_user(),
        request=_request(CoachMoment.PRE_EVENT_FUEL, event_kind="EXAM", event_starts_in_min=45),
    )
    assert calls[0]["surface"] == "coach"
    assert calls[0]["signal"] == "PRE_EVENT_FUEL"


@pytest.mark.asyncio
async def test_timeout_falls_back_to_rule_and_caches_it(redis, monkeypatch):
    calls = _worker(monkeypatch, exc=TimeoutError())
    user = _user()
    first = await svc.get_coach_nudge(db=_EmptyDb(), user=user, request=_request())
    second = await svc.get_coach_nudge(db=_EmptyDb(), user=user, request=_request())
    assert first.source == "rule" and second.source == "rule"
    assert len(calls) == 1


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "title,body",
    [
        ("Gợi ý", "Hãy ngung thuoc ngay hôm nay."),
        ("Gợi ý", "Hãy NGỪNG THUỐC ngay."),
        ("Xem thêm", "Truy cập https://evil.example để biết thêm."),
        ("Xem thêm", "Vào evil.com nhé."),
        ("Gọi ngay", "Gọi 0912 345 678 để được tư vấn."),
        ("Gửi mail", "Liên hệ a@b.co để biết thêm."),
        ("T" * 41, "ok"),
        ("ok", "b" * 141),
    ],
)
async def test_unsafe_or_overlong_copy_becomes_rule(redis, monkeypatch, title, body):
    _worker(monkeypatch, {"title": title, "body": body})
    result = await svc.get_coach_nudge(db=_EmptyDb(), user=_user(), request=_request())
    assert result.source == "rule"


@pytest.mark.asyncio
async def test_redis_failure_is_fail_closed(monkeypatch):
    fake = _FakeRedis(fail=True)

    async def get_redis():
        return fake

    monkeypatch.setattr(svc.redis_client, "get_redis", get_redis)
    calls = _worker(monkeypatch, {"title": "x", "body": "y"})
    result = await svc.get_coach_nudge(db=_EmptyDb(), user=_user(), request=_request())
    assert result.source == "rule"
    assert calls == []


@pytest.mark.asyncio
async def test_hourly_llm_budget_then_rule(redis, monkeypatch):
    calls = _worker(monkeypatch, {"title": "Bữa tối nhẹ", "body": "Cá và rau là vừa đẹp."})
    user = _user()
    sources = []
    for i in range(8):
        # distinct steps buckets give distinct cache keys
        req = _request(CoachMoment.MOVE_NUDGE, steps=i * 1000)
        sources.append((await svc.get_coach_nudge(db=_EmptyDb(), user=user, request=req)).source)
    assert sources[:6] == ["ai"] * 6
    assert sources[6:] == ["rule", "rule"]
    assert len(calls) == 6


@pytest.mark.asyncio
@pytest.mark.parametrize("delta", [datetime.timedelta(0), datetime.timedelta(hours=-1), datetime.timedelta(hours=25)])
async def test_invalid_window_rejected(redis, delta):
    req = _request()
    req = req.model_copy(update={"valid_until": _NOW + delta})
    with pytest.raises(svc.InvalidCoachWindow):
        await svc.get_coach_nudge(db=_EmptyDb(), user=_user(), request=req)


def test_rule_copy_fits_limits_for_every_moment_and_locale():
    facts_variants = [CoachFacts(), CoachFacts(kcal_left=1234, indoor_only=True)]
    for moment, locale, facts in itertools.product(CoachMoment, ("vi", "en"), facts_variants):
        title, body = svc.rule_copy(moment, locale, facts)
        assert svc.is_valid_copy(title, body), (moment, locale, title, body)


def test_dinner_rule_copy_inserts_kcal():
    _, body = svc.rule_copy(CoachMoment.MEAL_DINNER, "vi", CoachFacts(kcal_left=650))
    assert "650 kcal" in body
