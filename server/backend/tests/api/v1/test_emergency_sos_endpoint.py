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
    """In-memory Redis fake covering SOS idempotency and atomic Lua quota calls."""

    def __init__(self) -> None:
        self.values: dict[str, object] = {}
        self.ttls: dict[str, int] = {}

    async def get(self, key):
        return self.values.get(key)

    async def set(self, key, value, nx=False, ex=None):
        if nx and key in self.values:
            return None
        self.values[key] = value
        if ex is not None:
            self.ttls[key] = int(ex)
        return True

    async def incr(self, key):
        self.values[key] = int(self.values.get(key, 0)) + 1
        return self.values[key]

    async def decr(self, key):
        self.values[key] = int(self.values.get(key, 0)) - 1
        return self.values[key]

    async def delete(self, key):
        self.ttls.pop(key, None)
        return 1 if self.values.pop(key, None) is not None else 0

    async def expire(self, key, seconds):
        if key in self.values:
            self.ttls[key] = int(seconds)
            return True
        return False

    async def ttl(self, key):
        if key not in self.values:
            return -2
        return self.ttls.get(key, -1)

    async def eval(self, script, numkeys, key, *args):
        assert numkeys == 1
        if "INCRBY" in script:
            limit, window, cost = int(args[0]), int(args[1]), int(args[2])
            current = int(self.values.get(key, 0))
            ttl = self.ttls.get(key, -1) if key in self.values else -2
            if current > 0 and ttl < 0:
                ttl = window
                self.ttls[key] = window
            if limit >= 0 and current + cost > limit:
                return [0, current, ttl if ttl > 0 else window]
            next_val = current + cost
            self.values[key] = next_val
            if next_val == cost or self.ttls.get(key, -1) < 0:
                self.ttls[key] = window
            return [1, next_val, self.ttls[key]]
        if "DECRBY" in script:
            cost = int(args[0])
            if key not in self.values:
                return 0
            current = int(self.values.get(key, 0))
            if current <= cost:
                self.values.pop(key, None)
                self.ttls.pop(key, None)
                return 0
            self.values[key] = current - cost
            return self.values[key]
        raise AssertionError(f"Unexpected Lua script: {script[:60]}")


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

    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "test-password")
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
    assert res.json()["data"] == {"emailed": 2, "skipped_no_email": 1, "delivery": "queued"}
    assert [to for to, _, _ in sent] == ["me@example.com", "chi@example.com"]
    _, subject, text = sent[0]
    assert subject == sos_svc.SOS_EMAIL_SUBJECT == "[SOS] Liên hệ khẩn cấp HealthOS cần hỗ trợ"
    assert "Nguyễn Văn An" not in subject
    assert "Nguyễn Văn An" in text
    assert "12:30 ngày 07/12/2026" in text
    assert "https://maps.google.com/?q=10.870123,106.803456" in text
    assert "sai số khoảng 12 m" in text
    assert "phát hiện một cú ngã" in text
    assert len(audits) == 1
    assert audits[0]["details"] == {
        "trigger": "fall",
        "delivery": "queued",
        "emailed": 2,
        "skipped_no_email": 1,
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
    assert res.json()["data"] == {"emailed": 0, "skipped_no_email": 0, "delivery": "queued"}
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
    assert res.headers["Retry-After"] == str(sos_svc.RATE_LIMIT_WINDOW_S)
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
    # The failed attempt gave all its rate slots back; the caps count the one alert, not its emails.
    burst_key = sos_svc._RATE_KEY.format(user_id=me.id)
    daily_key = sos_svc._USER_DAILY_KEY.format(user_id=me.id)
    assert redis.values[burst_key] == 1
    assert redis.values[daily_key] == 1
    assert redis.values[sos_svc._GLOBAL_HOURLY_KEY] == 1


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
    attacker_name = "An" + chr(13) + chr(10) + "Bcc: x@example.com — xem tại https://evil.example <script>"
    email = sos_svc.compose_email(attacker_name, body, None)
    assert chr(10) not in email.subject and chr(13) not in email.subject
    assert email.subject == "[SOS] Liên hệ khẩn cấp HealthOS cần hỗ trợ"
    assert "evil.example" not in email.subject
    assert "Bcc:" not in email.subject
    assert "&lt;script&gt;" in email.html_body


@pytest.mark.asyncio
async def test_sos_records_unavailable_alert_without_claiming_when_smtp_unconfigured(
    client, me, sent, audits, monkeypatch, redis
):
    monkeypatch.setattr(settings, "smtp_host", None)
    monkeypatch.setattr(settings, "smtp_user", None)
    monkeypatch.setattr(settings, "smtp_password", None)

    res = await client.post("/v1/emergency/sos", json=sos_body("evt-nosmtp-0001"))

    assert res.status_code == 200
    assert res.json()["data"] == {
        "emailed": 0,
        "skipped_no_email": 1,
        "delivery": "unavailable",
    }
    assert sent == []
    assert [event["details"] for event in audits] == [
        {
            "trigger": "fall",
            "delivery": "unavailable",
            "emailed": 0,
            "skipped_no_email": 1,
            "has_location": True,
        }
    ]
    assert audits[0]["user_id"] == me.id
    # Real idempotency claim and real SOS burst/daily/global rate keys must NOT be written.
    assert sos_svc.event_key(me.id, "evt-nosmtp-0001") not in redis.values
    assert f"rl:emerg:sos:{me.id}" not in redis.values

    # Replaying the same unavailable event does not write a second audit row.
    replay_unavail = await client.post("/v1/emergency/sos", json=sos_body("evt-nosmtp-0001"))
    assert replay_unavail.status_code == 200
    assert len(audits) == 1

    # Once SMTP is configured, retrying the same event sends normally.
    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "test-password")

    retry = await client.post("/v1/emergency/sos", json=sos_body("evt-nosmtp-0001"))

    assert retry.status_code == 200
    assert retry.json()["data"] == {
        "emailed": 2,
        "skipped_no_email": 1,
        "delivery": "queued",
    }
    assert len(sent) == 2
    assert [event["details"]["delivery"] for event in audits] == ["unavailable", "queued"]


@pytest.mark.asyncio
async def test_sos_unavailable_path_caps_audit_rows_per_user_without_429(client, audits, monkeypatch):
    monkeypatch.setattr(settings, "smtp_host", None)
    monkeypatch.setattr(settings, "smtp_user", None)
    monkeypatch.setattr(settings, "smtp_password", None)

    for i in range(sos_svc.UNAVAIL_RATE_MAX + 5):
        res = await client.post("/v1/emergency/sos", json=sos_body(f"evt-unavail-cap-{i}"))
        assert res.status_code == 200
        assert res.json()["data"]["delivery"] == "unavailable"

    assert len(audits) == sos_svc.UNAVAIL_RATE_MAX


def test_email_client_passes_timeout_and_splits_pre_vs_post_data(monkeypatch):
    from app.adapters import email_client

    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_port", 587)
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "secret")
    monkeypatch.setattr(settings, "smtp_use_tls", True)

    seen_timeouts: list[object] = []

    class _PreFailSmtp:
        def __init__(self, host, port, timeout=None):
            seen_timeouts.append(timeout)

        def __enter__(self):
            raise TimeoutError("connect timed out")

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(email_client.smtplib, "SMTP", _PreFailSmtp)
    with pytest.raises(email_client.SmtpPreDataError):
        email_client.send_email("a@example.com", "sub", "body")
    assert seen_timeouts == [email_client.SMTP_TIMEOUT_S]

    class _PostFailSmtp:
        def __init__(self, host, port, timeout=None):
            seen_timeouts.append(timeout)

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def starttls(self):
            return None

        def login(self, _u, _p):
            return None

        def send_message(self, _msg):
            raise OSError("broken pipe after DATA")

    monkeypatch.setattr(email_client.smtplib, "SMTP", _PostFailSmtp)
    with pytest.raises(email_client.SmtpPostDataError):
        email_client.send_email("a@example.com", "sub", "body")
    assert seen_timeouts == [email_client.SMTP_TIMEOUT_S, email_client.SMTP_TIMEOUT_S]


@pytest.mark.asyncio
async def test_sos_deliver_retries_only_pre_data_and_replay_stays_200(client, audits, monkeypatch):
    monkeypatch.setattr(settings, "smtp_host", "smtp.test")
    monkeypatch.setattr(settings, "smtp_user", "sos@test")
    monkeypatch.setattr(settings, "smtp_password", "test-password")

    sleeps: list[float] = []
    calls: dict[str, int] = {}

    def fake_send_email(to_email, subject, text_body, html_body=None, attachments=None):
        calls[to_email] = calls.get(to_email, 0) + 1
        if to_email == "me@example.com" and calls[to_email] == 1:
            raise sos_svc.email_client.SmtpPreDataError("transient connect")
        if to_email == "chi@example.com":
            raise sos_svc.email_client.SmtpPostDataError("disconnect after DATA")

    monkeypatch.setattr(sos_svc.time, "sleep", lambda s: sleeps.append(s))
    monkeypatch.setattr(sos_svc.email_client, "send_email", fake_send_email)

    first = await client.post("/v1/emergency/sos", json=sos_body("evt-retry-smtp-1"))
    assert first.status_code == 200
    assert first.json()["data"]["delivery"] == "queued"
    assert calls["me@example.com"] == 2
    assert calls["chi@example.com"] == 1
    assert sleeps == [2]

    replay = await client.post("/v1/emergency/sos", json=sos_body("evt-retry-smtp-1"))
    assert replay.status_code == 200
    assert replay.json()["data"]["delivery"] == "queued"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("failing", "state", "counts"),
    [
        ({}, "sent", (2, 0, 0)),
        ({"me@example.com": "pre", "chi@example.com": "pre"}, "failed", (0, 2, 0)),
        ({"chi@example.com": "pre"}, "unconfirmed", (1, 1, 0)),
        ({"me@example.com": "post", "chi@example.com": "post"}, "unconfirmed", (0, 0, 2)),
    ],
)
async def test_sos_delivery_report_tells_what_really_happened(
    client, audits, monkeypatch, failing, state, counts
):
    def fake_send_email(to_email, *_args, **_kwargs):
        if failing.get(to_email) == "pre":
            raise sos_svc.email_client.SmtpPreDataError("SMTPAuthenticationError")
        if failing.get(to_email) == "post":
            raise sos_svc.email_client.SmtpPostDataError("disconnect after DATA")

    monkeypatch.setattr(sos_svc.time, "sleep", lambda _s: None)
    monkeypatch.setattr(sos_svc.email_client, "send_email", fake_send_email)

    accepted = await client.post("/v1/emergency/sos", json=sos_body("evt-report-0001"))
    assert accepted.json()["data"]["delivery"] == "queued"
    res = await client.get("/v1/emergency/sos/evt-report-0001")

    assert res.status_code == 200
    sent_count, failed_count, maybe_count = counts
    assert res.json()["data"] == {
        "state": state,
        "sent": sent_count,
        "failed": failed_count,
        "maybe_sent": maybe_count,
    }


@pytest.mark.asyncio
async def test_sos_delivery_report_is_pending_until_the_emails_are_done(client, monkeypatch):
    async def still_sending(*_args, **_kwargs):
        return None

    monkeypatch.setattr(sos_svc, "deliver_and_report", still_sending)
    await client.post("/v1/emergency/sos", json=sos_body("evt-report-0002"))

    res = await client.get("/v1/emergency/sos/evt-report-0002")

    assert res.json()["data"]["state"] == "pending"


@pytest.mark.asyncio
async def test_sos_delivery_report_without_email_contacts_is_skipped(client, profile):
    profile.emergency_contacts = None
    await client.post("/v1/emergency/sos", json=sos_body("evt-report-0003"))

    res = await client.get("/v1/emergency/sos/evt-report-0003")

    assert res.json()["data"]["state"] == "skipped"


@pytest.mark.asyncio
async def test_sos_delivery_report_belongs_to_the_caller(client, me):
    await client.post("/v1/emergency/sos", json=sos_body("evt-report-0004"))
    me.id = uuid.uuid4()

    res = await client.get("/v1/emergency/sos/evt-report-0004")

    assert res.status_code == 404
