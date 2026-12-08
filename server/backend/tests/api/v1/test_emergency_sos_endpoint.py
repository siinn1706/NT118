"""Endpoint tests for POST /v1/emergency/sos (no live Postgres, Redis or SMTP)."""
from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.api.v1.endpoints import emergency_sos as sos_endpoint
from app.core.config import settings
from app.core.security import get_current_user
from app.main import app
from app.services import emergency_profile as emergency_svc
from app.services import emergency_sos as sos_svc

CARD_TOKEN = "t" * 43


class FakeRedis:
    """The few Redis calls the endpoint makes, kept in a dict.

    `ttls` holds the remaining window of keys that have one; a key missing from
    it has no TTL, like a Redis key that would never expire. The Lua scripts are
    replayed in Python with the same steps, which is safe because Redis runs
    each script atomically.
    """

    def __init__(self) -> None:
        self.values: dict[str, object] = {}
        self.ttls: dict[str, int] = {}

    def expire_now(self, key):
        self.values.pop(key, None)
        self.ttls.pop(key, None)

    async def get(self, key):
        return self.values.get(key)

    async def set(self, key, value, nx=False, xx=False, ex=None):
        if nx and key in self.values:
            return None
        if xx and key not in self.values:
            return None
        self.values[key] = value
        if ex is not None:
            self.ttls[key] = ex
        else:
            self.ttls.pop(key, None)
        return True

    async def delete(self, key):
        self.ttls.pop(key, None)
        return 1 if self.values.pop(key, None) is not None else 0

    def _ttl(self, key):
        if key not in self.values:
            return -2
        return self.ttls.get(key, -1)

    def _incrby(self, key, amount):
        self.values[key] = int(self.values.get(key, 0)) + amount
        return self.values[key]

    async def eval(self, script, numkeys, *args):
        keys, argv = list(args[:numkeys]), list(args[numkeys:])
        if script == sos_svc._TAKE_SLOT_LUA:
            key = keys[0]
            count = self._incrby(key, 1)
            if count == 1 or self._ttl(key) < 0:
                self.ttls[key] = int(argv[0])
            if count > int(argv[1]):
                self._incrby(key, -1)
                return -self._ttl(key)
            return count
        if script == sos_svc._RELEASE_LUA:
            for key in keys:
                if key in self.values:
                    self._incrby(key, -int(argv[0]))
            return 0
        if script == sos_svc._TAKE_EMAIL_BUDGET_LUA:
            want = int(argv[0])
            user_left = int(argv[1]) - int(self.values.get(keys[0], 0))
            global_left = int(argv[3]) - int(self.values.get(keys[1], 0))
            grant = max(0, min(want, user_left, global_left))
            if grant > 0:
                for key, window in ((keys[0], argv[2]), (keys[1], argv[4])):
                    self._incrby(key, grant)
                    if self._ttl(key) < 0:
                        self.ttls[key] = int(window)
            return grant
        raise AssertionError("unexpected Lua script")


class FakeResult:
    def __init__(self, value):
        self.value = value

    def scalar_one_or_none(self):
        return self.value


class FakeDb:
    def __init__(self, profile):
        self.profile = profile

    async def execute(self, _statement):
        return FakeResult(self.profile)


@pytest.fixture
def me():
    return SimpleNamespace(id=uuid.uuid4(), username="an", display_name="An", email="an@example.com")


@pytest.fixture
def profile():
    return SimpleNamespace(
        full_name="Nguyễn Văn An",
        emergency_contacts=[
            {"name": "Mẹ", "phone": "0901000001", "relationship": "mother", "email": "me@example.com"},
            {"name": "Bố", "phone": "0901000002", "relationship": "father"},
            {"name": "Chị", "phone": "0901000003", "relationship": "sister", "email": "chi@example.com"},
        ],
    )


@pytest.fixture
def sent(monkeypatch):
    emails: list[tuple[str, str, str]] = []

    def fake_send_email(to_email, subject, text_body, html_body=None, attachments=None):
        emails.append((to_email, subject, text_body))

    monkeypatch.setattr(sos_svc.email_client, "send_email", fake_send_email)
    return emails


@pytest.fixture
def audits(monkeypatch):
    events: list[dict] = []

    async def fake_audit(**kwargs):
        events.append(kwargs)

    monkeypatch.setattr(sos_endpoint, "audit", fake_audit)
    return events


@pytest.fixture
def redis():
    return FakeRedis()


@pytest_asyncio.fixture
async def client(me, profile, redis, sent, audits):
    async def override_user():
        return me

    async def override_db():
        yield FakeDb(profile)

    async def override_redis():
        return redis

    app.dependency_overrides[get_current_user] = override_user
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_redis] = override_redis
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        yield c
    app.dependency_overrides.clear()


def sos_body(event_id: str = "evt-0001-abcd", **extra) -> dict:
    body = {
        "trigger": "fall",
        "lat": 10.870123,
        "lng": 106.803456,
        "accuracy_m": 12.4,
        "occurred_at": "2026-12-07T05:30:00Z",
        "client_event_id": event_id,
    }
    body.update(extra)
    return body


@pytest.mark.asyncio
async def test_sos_requires_auth():
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        res = await c.post("/v1/emergency/sos", json=sos_body())
    assert res.status_code == 401


@pytest.mark.asyncio
async def test_sos_emails_contacts_that_have_an_email(client, sent, audits):
    res = await client.post("/v1/emergency/sos", json=sos_body())

    assert res.status_code == 200
    assert res.json()["data"] == {"emailed": 2, "skipped_no_email": 1}
    assert [to for to, _, _ in sent] == ["me@example.com", "chi@example.com"]
    _, subject, text = sent[0]
    assert subject == "[SOS] Nguyễn Văn An cần hỗ trợ"
    assert "12:30 ngày 07/12/2026" in text
    assert "https://maps.google.com/?q=10.870123,106.803456" in text
    assert "sai số khoảng 12 m" in text
    assert "phát hiện một cú ngã" in text
    assert len(audits) == 1
    assert audits[0]["details"] == {
        "trigger": "fall",
        "emailed": 2,
        "skipped_no_email": 1,
        "capped_emails": 0,
        "has_location": True,
    }


@pytest.mark.asyncio
async def test_sos_without_location_says_so(client, sent):
    body = sos_body(trigger="manual")
    del body["lat"], body["lng"], body["accuracy_m"]

    res = await client.post("/v1/emergency/sos", json=body)

    assert res.status_code == 200
    text = sent[0][2]
    assert "chưa lấy được vị trí" in text
    assert "maps.google.com" not in text
    assert "bấm nút SOS" in text


@pytest.mark.asyncio
async def test_sos_with_no_contacts_sends_nothing(client, profile, sent, audits):
    profile.emergency_contacts = None

    res = await client.post("/v1/emergency/sos", json=sos_body())

    assert res.status_code == 200
    assert res.json()["data"] == {"emailed": 0, "skipped_no_email": 0}
    assert sent == []
    assert len(audits) == 1


@pytest.mark.asyncio
async def test_sos_retry_of_the_same_event_does_not_email_twice(client, sent, audits):
    first = await client.post("/v1/emergency/sos", json=sos_body("evt-retry-0001"))
    second = await client.post("/v1/emergency/sos", json=sos_body("evt-retry-0001"))

    assert first.status_code == second.status_code == 200
    assert second.json()["data"] == first.json()["data"]
    assert len(sent) == 2
    assert len(audits) == 1


@pytest.mark.asyncio
async def test_sos_rate_limit_allows_three_new_alerts_per_window(client, sent):
    for i in range(3):
        res = await client.post("/v1/emergency/sos", json=sos_body(f"evt-rate-000{i}"))
        assert res.status_code == 200

    res = await client.post("/v1/emergency/sos", json=sos_body("evt-rate-0009"))

    assert res.status_code == 429
    error = res.json()
    assert "RATE_LIMITED" in str(error)
    assert f"retry_after_s={sos_svc.RATE_LIMIT_WINDOW_S}" in str(error)
    assert len(sent) == 6
    # A retry of an alert that already went out still gets its result.
    retry = await client.post("/v1/emergency/sos", json=sos_body("evt-rate-0000"))
    assert retry.status_code == 200


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "override",
    [
        {"trigger": "panic"},
        {"lat": 91},
        {"lng": -181},
        {"client_event_id": "short"},
        {"client_event_id": "has spaces in it"},
    ],
)
async def test_sos_validates_body(client, override, sent):
    res = await client.post("/v1/emergency/sos", json=sos_body(**override))
    assert res.status_code == 422
    assert sent == []


@pytest.mark.asyncio
async def test_sos_quotes_the_card_url_only_for_an_active_token_of_the_caller(
    client, me, sent, monkeypatch
):
    owner = {"user_id": me.id}

    async def fake_lookup(_db, *, plaintext_token):
        if plaintext_token != CARD_TOKEN:
            return None
        return SimpleNamespace(user_id=owner["user_id"])

    monkeypatch.setattr(emergency_svc, "lookup_active_token", fake_lookup)
    card_url = f"{settings.app_url.rstrip('/')}/e/{CARD_TOKEN}"

    await client.post("/v1/emergency/sos", json=sos_body("evt-card-0001", card_url=card_url))
    assert f"Thẻ y tế khẩn cấp: {card_url}" in sent[-1][2]

    await client.post(
        "/v1/emergency/sos",
        json=sos_body("evt-card-0002", card_url=f"https://evil.example/e/{CARD_TOKEN}"),
    )
    assert "Thẻ y tế" not in sent[-1][2]

    owner["user_id"] = uuid.uuid4()
    await client.post("/v1/emergency/sos", json=sos_body("evt-card-0003", card_url=card_url))
    assert "Thẻ y tế" not in sent[-1][2]


def test_html_body_escapes_the_owner_name():
    body = sos_svc.SosAlertRequest.model_validate(sos_body())
    email = sos_svc.compose_email("<script>x</script>", body, None)
    assert "<script>" not in email.html_body
    assert "&lt;script&gt;" in email.html_body


@pytest.mark.asyncio
async def test_sos_failure_after_claim_lets_the_retry_send_the_alert(client, me, sent, monkeypatch, redis):
    calls = {"n": 0}

    async def flaky_audit(**kwargs):
        calls["n"] += 1
        if calls["n"] == 1:
            raise RuntimeError("database unavailable")

    monkeypatch.setattr(sos_endpoint, "audit", flaky_audit)

    with pytest.raises(RuntimeError):
        await client.post("/v1/emergency/sos", json=sos_body("evt-fail-0001"))
    assert sent == []

    retry = await client.post("/v1/emergency/sos", json=sos_body("evt-fail-0001"))

    assert retry.status_code == 200
    assert len(sent) == 2
    # The failed attempt gave its rate slot and its email budget back.
    assert redis.values[sos_svc._RATE_KEY.format(user_id=me.id)] == 1
    assert redis.values[sos_svc._USER_EMAIL_KEY.format(user_id=me.id)] == 2


@pytest.mark.asyncio
async def test_sos_rate_limited_event_is_not_remembered(client, sent):
    for i in range(3):
        await client.post("/v1/emergency/sos", json=sos_body(f"evt-lock-000{i}"))
    limited = await client.post("/v1/emergency/sos", json=sos_body("evt-lock-0009"))
    assert limited.status_code == 429

    again = await client.post("/v1/emergency/sos", json=sos_body("evt-lock-0009"))

    assert again.status_code == 429


@pytest.mark.asyncio
async def test_sos_writes_to_at_most_five_contacts(client, profile, sent):
    profile.emergency_contacts = [
        {"name": f"C{i}", "phone": "0900", "relationship": "friend", "email": f"c{i}@example.com"}
        for i in range(12)
    ]

    res = await client.post("/v1/emergency/sos", json=sos_body())

    assert res.json()["data"]["emailed"] == sos_svc.MAX_RECIPIENTS == 5
    assert len(sent) == 5


def test_line_breaks_in_the_name_stay_out_of_the_subject():
    body = sos_svc.SosAlertRequest.model_validate(sos_body())
    email = sos_svc.compose_email("An" + chr(13) + chr(10) + "Bcc: x@example.com", body, None)
    assert chr(10) not in email.subject and chr(13) not in email.subject
    assert email.subject == "[SOS] An Bcc: x@example.com cần hỗ trợ"


@pytest.mark.asyncio
async def test_sos_rate_counter_always_keeps_its_window(client, me, redis, sent):
    rate_key = sos_svc._RATE_KEY.format(user_id=me.id)
    # A counter left without a TTL (an older non-atomic version could leave one)
    # gets its window back on the next alert instead of blocking SOS forever.
    redis.values[rate_key] = sos_svc.RATE_LIMIT_MAX

    limited = await client.post("/v1/emergency/sos", json=sos_body("evt-ttl-0001"))

    assert limited.status_code == 429
    assert redis.ttls[rate_key] == sos_svc.RATE_LIMIT_WINDOW_S

    redis.expire_now(rate_key)
    res = await client.post("/v1/emergency/sos", json=sos_body("evt-ttl-0002"))

    assert res.status_code == 200
    assert redis.values[rate_key] == 1
    assert redis.ttls[rate_key] == sos_svc.RATE_LIMIT_WINDOW_S


@pytest.mark.asyncio
async def test_released_slot_after_window_expired_does_not_recreate_the_counter(me, redis):
    rate_key = sos_svc._RATE_KEY.format(user_id=me.id)
    await sos_svc.take_rate_slot(redis, me.id)
    redis.expire_now(rate_key)

    await sos_svc.release_rate_slot(redis, me.id)

    assert rate_key not in redis.values


@pytest.mark.asyncio
async def test_sos_daily_email_cap_per_user_still_succeeds_with_fewer_emails(
    client, me, redis, sent, audits, monkeypatch
):
    monkeypatch.setattr(settings, "sos_email_daily_cap_per_user", 3)

    first = await client.post("/v1/emergency/sos", json=sos_body("evt-cap-0001"))
    second = await client.post("/v1/emergency/sos", json=sos_body("evt-cap-0002"))
    third = await client.post("/v1/emergency/sos", json=sos_body("evt-cap-0003"))

    assert first.json()["data"] == {"emailed": 2, "skipped_no_email": 1}
    assert second.status_code == 200
    assert second.json()["data"] == {"emailed": 1, "skipped_no_email": 1}
    assert third.status_code == 200
    assert third.json()["data"] == {"emailed": 0, "skipped_no_email": 1}
    assert len(sent) == 3
    assert [a["details"]["capped_emails"] for a in audits] == [0, 1, 2]
    user_key = sos_svc._USER_EMAIL_KEY.format(user_id=me.id)
    assert redis.ttls[user_key] == sos_svc.USER_EMAIL_WINDOW_S
    # A retry replays the capped counts rather than the provisional ones.
    retry = await client.post("/v1/emergency/sos", json=sos_body("evt-cap-0002"))
    assert retry.json()["data"] == {"emailed": 1, "skipped_no_email": 1}
    assert len(sent) == 3


@pytest.mark.asyncio
async def test_sos_global_hourly_email_cap_applies_across_users(client, redis, sent, monkeypatch):
    monkeypatch.setattr(settings, "sos_email_hourly_cap_global", 3)
    redis.values[sos_svc._GLOBAL_EMAIL_KEY] = 2
    redis.ttls[sos_svc._GLOBAL_EMAIL_KEY] = 1200

    res = await client.post("/v1/emergency/sos", json=sos_body("evt-glob-0001"))

    assert res.status_code == 200
    assert res.json()["data"]["emailed"] == 1
    assert [to for to, _, _ in sent] == ["me@example.com"]
    assert redis.values[sos_svc._GLOBAL_EMAIL_KEY] == 3
