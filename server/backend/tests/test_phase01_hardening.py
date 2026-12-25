"""Phase 1 hardening & security regression tests."""
from __future__ import annotations

import datetime
import threading
import uuid
from contextlib import contextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock
from zoneinfo import ZoneInfo

import pytest
from fastapi import HTTPException
from httpx import ASGITransport, AsyncClient
from sqlalchemy.exc import IntegrityError

from app.adapters import storage
from app.api.v1 import chat_rest
from app.api.v1.endpoints import (
    conversations as conversations_ep,
    dashboard as dashboard_ep,
    devices as devices_ep,
    health_metrics as health_metrics_ep,
    meals as meals_ep,
    preferences as preferences_ep,
    reports as reports_ep,
    users as users_ep,
)
from app.core.config import settings
from app.core.security import get_current_user
from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.exceptions import ApiException
from app.main import _metrics_guard, app
from app.models.core import ConversationTypeEnum, Meal, MealStatusEnum, MetricTypeEnum
from app.schemas.auth import (
    RequestOtpBody,
    ResetPasswordBody,
    UserProfileUpdate,
    VerifyOtpBody,
)
from app.schemas.chat import MarkReadBody, MessageDTO, SendMessageBody
from app.schemas.preferences import SleepScheduleUpdate, UserPreferenceUpdate
from app.services import coach_nudge, dashboard as dashboard_svc, dashboard_ai_advice, otp as otp_svc
from app.services.idempotency import IdempotencyOutcome, IdempotencyResult
from app.tasks import meal_analysis


# ── 1. Storage adapter endpoint_url + strict avatar/meal scoping ──────────────


def test_get_storage_client_always_passes_endpoint_url_when_ssl_enabled(monkeypatch):
    captured: dict = {}

    def fake_boto_client(service_name, **kwargs):
        captured["service_name"] = service_name
        captured.update(kwargs)
        return "client"

    monkeypatch.setattr(storage.boto3, "client", fake_boto_client)
    monkeypatch.setattr(storage.settings, "storage_endpoint", "https://minio.internal:9000")
    monkeypatch.setattr(storage.settings, "storage_use_ssl", True)

    result = storage.get_storage_client()

    assert result == "client"
    assert captured["endpoint_url"] == "https://minio.internal:9000"
    assert captured["use_ssl"] is True


def test_parse_owned_avatar_object_enforces_bucket_owner_and_key_regex(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    other = uuid.uuid4()
    file_id = uuid.uuid4()

    valid_url = f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.webp"
    assert storage.parse_owned_avatar_object(uid, valid_url) == (
        "meals",
        f"profile-avatars/{uid}/{file_id}.webp",
    )

    invalid_urls = [
        f"http://minio:9000/medical-docs/profile-avatars/{uid}/{file_id}.png",  # wrong bucket
        f"http://minio:9000/meals/profile-avatars/{other}/{file_id}.png",  # wrong user
        f"http://minio:9000/meals/profile-avatars/{uid}/../{other}/{file_id}.png",  # traversal
        f"http://minio:9000/meals/profile-avatars/{uid}\\{file_id}.png",  # backslash
        f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.png\x00.jpg",  # NUL byte
        f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.svg",  # disallowed ext
        f"http://minio:9000/meals/{uid}/{file_id}.png",  # wrong prefix
        "https://cdn.example.com/avatar.png",  # external URL
    ]
    for bad in invalid_urls:
        assert storage.parse_owned_avatar_object(uid, bad) is None, f"Should reject: {bad}"


def test_serialize_avatar_url_masks_minio_and_preserves_oauth(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    file_id = uuid.uuid4()

    minio_url = f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.jpg"
    serialized = storage.serialize_avatar_url(uid, minio_url)
    assert serialized is not None
    assert serialized.startswith(f"/v1/users/{uid}/avatar?v=")
    assert len(serialized.split("?v=")[1]) == 12

    # Unowned MinIO object is suppressed (never leaked).
    assert storage.serialize_avatar_url(uid, f"http://minio:9000/medical-docs/{uid}/secret.pdf") is None
    # External OAuth URL stays intact.
    oauth = "https://lh3.googleusercontent.com/a/avatar-123"
    assert storage.serialize_avatar_url(uid, oauth) == oauth
    # Loopback URL is suppressed.
    assert storage.serialize_avatar_url(uid, "http://127.0.0.1:9000/x.png") is None


def test_user_profile_update_avatar_url_validation(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    uid = uuid.uuid4()

    # Round-trip relative proxy URL is accepted.
    ok_proxy = UserProfileUpdate(avatar_url=f"/v1/users/{uid}/avatar?v=deadbeef1234")
    assert ok_proxy.avatar_url == f"/v1/users/{uid}/avatar?v=deadbeef1234"

    # External HTTPS URL is accepted.
    ok_ext = UserProfileUpdate(avatar_url="https://lh3.googleusercontent.com/a/photo.jpg")
    assert ok_ext.avatar_url == "https://lh3.googleusercontent.com/a/photo.jpg"

    # Storage endpoint and internal/loopback hosts are rejected.
    for bad in (
        "http://minio:9000/meals/profile-avatars/x/y.png",
        "http://localhost:9000/meals/x.png",
        "http://127.0.0.1:8000/secret",
        "http://169.254.169.254/latest/meta-data/",
        "http://10.0.0.5/internal.png",
        "http://[::1]:9000/x.png",
        "javascript:alert(1)",
    ):
        with pytest.raises(ValueError):
            UserProfileUpdate(avatar_url=bad)


@pytest.mark.asyncio
async def test_patch_me_preserves_backing_minio_avatar_on_proxy_roundtrip(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    file_id = uuid.uuid4()
    backing_url = f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.png"
    profile = SimpleNamespace(
        user_id=uid,
        full_name="Old Name",
        avatar_url=backing_url,
        gender=None,
        date_of_birth=None,
        blood_type=None,
        height_cm=None,
        weight_kg=None,
        phone=None,
        address=None,
        emergency_contacts=[],
        medical_info={},
    )
    user = SimpleNamespace(
        id=uid,
        email="u@example.com",
        username="user1",
        display_name="Old Name",
        onboarding_status="completed",
        onboarding_completed_at=None,
        created_at=None,
        profile=profile,
    )

    class _FakeRes:
        def __init__(self, obj):
            self._obj = obj

        def scalar_one_or_none(self):
            return self._obj

        def scalar_one(self):
            return self._obj

    class _FakeDb:
        def __init__(self):
            self.calls = 0

        async def execute(self, _stmt):
            self.calls += 1
            return _FakeRes(profile if self.calls == 1 else user)

        async def commit(self):
            return None

    proxy_url = storage.serialize_avatar_url(uid, backing_url)
    body = UserProfileUpdate(full_name="New Name", avatar_url=proxy_url)
    resp = await users_ep.update_current_user_profile(body=body, current_user=user, db=_FakeDb())

    assert profile.full_name == "New Name"
    assert profile.avatar_url == backing_url  # Backing MinIO URL preserved!
    assert resp.data.avatar_url == proxy_url

    # Referencing another user's proxy avatar URL must fail with 400.
    other_body = UserProfileUpdate(avatar_url=f"/v1/users/{uuid.uuid4()}/avatar?v=123456")
    with pytest.raises(ApiException) as exc:
        await users_ep.update_current_user_profile(body=other_body, current_user=user, db=_FakeDb())
    assert exc.value.status_code == 400


# ── 2. Authenticated proxy routes: avatar, meal image, PDF file ──────────────


@pytest.mark.asyncio
async def test_get_user_avatar_access_and_streaming(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    other_uid = uuid.uuid4()
    file_id = uuid.uuid4()
    backing = f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.png"
    target = SimpleNamespace(id=uid, profile=SimpleNamespace(avatar_url=backing))

    class _FakeRes:
        def __init__(self, obj):
            self._obj = obj

        def scalar_one_or_none(self):
            return self._obj

    class _FakeDb:
        def __init__(self, obj):
            self.obj = obj

        async def execute(self, _stmt):
            return _FakeRes(self.obj)

    monkeypatch.setattr(users_ep, "read_object_with_meta", lambda b, k: (b"PNGDATA", "image/png"))

    # Self -> 200
    resp = await users_ep.get_user_avatar(
        user_id=uid,
        current_user=SimpleNamespace(id=uid),
        db=_FakeDb(target),
    )
    assert resp.status_code == 200
    assert resp.body == b"PNGDATA"
    assert resp.media_type == "image/png"
    assert resp.headers["cache-control"] == "private, max-age=86400"

    # Non-admin looking up non-discoverable (DB returns None after discoverable_user_clause) -> 404
    monkeypatch.setattr(users_ep.rbac_svc, "has_role", AsyncMock(return_value=False))
    monkeypatch.setattr(users_ep.rbac_svc, "has_permission", AsyncMock(return_value=False))
    with pytest.raises(ApiException) as exc_404:
        await users_ep.get_user_avatar(
            user_id=uid,
            current_user=SimpleNamespace(id=other_uid),
            db=_FakeDb(None),
        )
    assert exc_404.value.status_code == 404

    # Admin looking up soft-deleted/banned target (query omits discoverable_user_clause) -> 200
    monkeypatch.setattr(users_ep.rbac_svc, "has_role", AsyncMock(return_value=True))
    admin_resp = await users_ep.get_user_avatar(
        user_id=uid,
        current_user=SimpleNamespace(id=other_uid),
        db=_FakeDb(target),
    )
    assert admin_resp.status_code == 200
    assert admin_resp.body == b"PNGDATA"

    # Traversal / wrong bucket stored URL -> 404 even for self
    bad_target = SimpleNamespace(
        id=uid,
        profile=SimpleNamespace(avatar_url=f"http://minio:9000/medical-docs/profile-avatars/{uid}/{file_id}.png"),
    )
    with pytest.raises(ApiException) as exc_bad:
        await users_ep.get_user_avatar(
            user_id=uid,
            current_user=SimpleNamespace(id=uid),
            db=_FakeDb(bad_target),
        )
    assert exc_bad.value.status_code == 404


@pytest.mark.asyncio
async def test_get_meal_image_ownership_and_headers(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    meal_id = uuid.uuid4()
    file_id = uuid.uuid4()
    meal = SimpleNamespace(
        id=meal_id,
        user_id=uid,
        image_url=f"http://minio:9000/meals/{uid}/{file_id}.jpeg".replace(".jpeg", ".jpg"),
    )

    monkeypatch.setattr(meals_ep.meal_svc, "get_meal_by_id", AsyncMock(return_value=meal))
    monkeypatch.setattr(meals_ep, "read_object_with_meta", lambda b, k: (b"JPGDATA", "image/jpeg"))

    resp = await meals_ep.get_meal_image(
        meal_id=meal_id,
        current_user=SimpleNamespace(id=uid),
        db=SimpleNamespace(),
    )
    assert resp.status_code == 200
    assert resp.body == b"JPGDATA"
    assert resp.media_type == "image/jpeg"
    assert resp.headers["cache-control"] == "private, max-age=86400"

    # Non-owner (get_meal_by_id returns None) -> 404
    monkeypatch.setattr(meals_ep.meal_svc, "get_meal_by_id", AsyncMock(return_value=None))
    with pytest.raises(ApiException) as exc_404:
        await meals_ep.get_meal_image(
            meal_id=meal_id,
            current_user=SimpleNamespace(id=uuid.uuid4()),
            db=SimpleNamespace(),
        )
    assert exc_404.value.status_code == 404


@pytest.mark.asyncio
async def test_get_report_pdf_file_proxy_checks_ownership_status_expiry_and_audits(monkeypatch):
    uid = uuid.uuid4()
    req_id = uuid.uuid4()
    now = datetime.datetime.now(datetime.timezone.utc)
    fake_req = SimpleNamespace(
        id=req_id,
        user_id=uid,
        status="completed",
        period="7d",
        completed_at=now,
        expires_at=now + datetime.timedelta(hours=1),
        bucket="medical-docs",
        key=f"reports/{uid}/{req_id}.pdf",
    )
    audit_calls: list[dict] = []
    denied_calls: list[dict] = []

    async def fake_audit(**kwargs):
        audit_calls.append(kwargs)

    async def fake_denied(**kwargs):
        denied_calls.append(kwargs)

    db = SimpleNamespace(commit=AsyncMock())
    http_req = SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={})

    monkeypatch.setattr(reports_ep.report_export_svc, "get_report_request", AsyncMock(return_value=fake_req))
    monkeypatch.setattr(reports_ep, "read_object_with_meta", lambda b, k: (b"%PDF-1.7", "application/pdf"))
    monkeypatch.setattr(reports_ep, "audit", fake_audit)
    monkeypatch.setattr(reports_ep, "log_resource_access_denied", fake_denied)

    resp = await reports_ep.get_report_pdf_file(
        request_id=req_id,
        request=http_req,
        current_user=SimpleNamespace(id=uid),
        db=db,
    )
    assert resp.status_code == 200
    assert resp.media_type == "application/pdf"
    assert resp.body == b"%PDF-1.7"
    assert len(audit_calls) == 1
    assert db.commit.await_count == 1

    # Expired -> 410 Gone
    fake_req.expires_at = now - datetime.timedelta(seconds=5)
    with pytest.raises(ApiException) as exc_410:
        await reports_ep.get_report_pdf_file(
            request_id=req_id,
            request=http_req,
            current_user=SimpleNamespace(id=uid),
            db=db,
        )
    assert exc_410.value.status_code == 410

    # Pending -> 404
    fake_req.expires_at = now + datetime.timedelta(hours=1)
    fake_req.status = "pending"
    with pytest.raises(ApiException) as exc_pending:
        await reports_ep.get_report_pdf_file(
            request_id=req_id,
            request=http_req,
            current_user=SimpleNamespace(id=uid),
            db=db,
        )
    assert exc_pending.value.status_code == 404

    # Not owned -> 404 + access denied log
    monkeypatch.setattr(reports_ep.report_export_svc, "get_report_request", AsyncMock(return_value=None))
    with pytest.raises(ApiException) as exc_unowned:
        await reports_ep.get_report_pdf_file(
            request_id=req_id,
            request=http_req,
            current_user=SimpleNamespace(id=uuid.uuid4()),
            db=db,
        )
    assert exc_unowned.value.status_code == 404
    assert len(denied_calls) == 1


# ── 3. Smart Coach _PHONE_RE and shared unsafe medical regex ─────────────────


@pytest.mark.parametrize(
    "body",
    [
        "Đi bộ nhẹ 10 - 15 phút sau bữa tối nhé.",
        "Uống khoảng 1.500 - 2.000 ml nước mỗi ngày.",
        "Mục tiêu hôm nay là 6.000 - 8.000 bước.",
        "Lịch tái khám dự kiến ngày 2026-12-17.",
        "Thông tin này không phải chẩn đoán y khoa.",
        "This reminder is not a diagnosis.",
    ],
)
def test_coach_nudge_safe_copy_allows_ranges_dates_and_disclaimers(body: str):
    assert coach_nudge.is_safe_copy("Gợi ý hôm nay", body)


@pytest.mark.parametrize(
    "body",
    [
        "Gọi ngay 0901234567 để được tư vấn.",
        "Contact +84 90 123 4567 now.",
        "Call (555) 123-4567 for support.",
        "Bạn có chẩn đoán tiểu đường tuýp 2.",
        "Hãy kê toa thuốc mới và uống 500 mg.",
        "Bạn nên bỏ thuốc hoặc ngừng dùng thuốc.",
        "Take 2 pills tonight.",
    ],
)
def test_coach_nudge_safe_copy_blocks_phones_and_unsafe_medical_guidance(body: str):
    assert not coach_nudge.is_safe_copy("Lưu ý", body)
    if any(k in body.lower() for k in ("chẩn đoán", "kê toa", "bỏ thuốc", "pills")):
        assert dashboard_ai_advice.contains_unsafe_medical_text(body)


# ── 4. Preferences clear_sleep_schedule & race-safe upsert ───────────────────


@pytest.mark.asyncio
async def test_preferences_clear_sleep_schedule_and_race_retry():
    uid = uuid.uuid4()
    existing = SimpleNamespace(
        user_id=uid,
        theme_mode="dark",
        accent_color=None,
        locale="vi",
        appearance={"background": "aurora"},
        leaderboard_visibility="off",
        sleep_schedule={"bedtime": "22:30", "wake_time": "06:30"},
    )

    class _Res:
        def __init__(self, row):
            self._row = row

        def scalar_one_or_none(self):
            return self._row

        def scalar_one(self):
            return self._row

    class _RaceDb:
        def __init__(self):
            self.exec_calls = 0
            self.commit_calls = 0
            self.rollbacks = 0

        async def execute(self, _stmt):
            self.exec_calls += 1
            # First select sees None (concurrent create race); retry select sees existing row.
            return _Res(None if self.exec_calls == 1 else existing)

        def add(self, _obj):
            return None

        async def commit(self):
            self.commit_calls += 1
            if self.commit_calls == 1:
                raise IntegrityError("INSERT", {}, Exception("duplicate key"))

        async def rollback(self):
            self.rollbacks += 1

        async def refresh(self, _obj):
            return None

    race_db = _RaceDb()
    res = await preferences_ep.update_preferences(
        body=UserPreferenceUpdate(theme_mode="light", clear_sleep_schedule=True),
        current_user=SimpleNamespace(id=uid),
        db=race_db,
    )
    assert race_db.rollbacks == 1
    assert race_db.commit_calls == 2
    assert res.data.theme_mode == "light"
    assert res.data.sleep_schedule is None

    # Explicit null sleep_schedule without clear_sleep_schedule preserves stored schedule.
    existing.sleep_schedule = {"bedtime": "23:00", "wake_time": "07:00"}

    class _NormalDb:
        async def execute(self, _stmt):
            return _Res(existing)

        async def commit(self):
            return None

        async def refresh(self, _obj):
            return None

    preserved = await preferences_ep.update_preferences(
        body=UserPreferenceUpdate(sleep_schedule=None),
        current_user=SimpleNamespace(id=uid),
        db=_NormalDb(),
    )
    assert preserved.data.sleep_schedule is not None
    assert preserved.data.sleep_schedule.bedtime == "23:00"


# ── 5. Chat reject 403, flattened _err(), commit-before-WS ───────────────────


def test_chat_rest_err_is_flat():
    exc = chat_rest._err(403, "CHAT_FORBIDDEN", "Nope")
    assert exc.status_code == 403
    assert exc.detail == {"code": "CHAT_FORBIDDEN", "message": "Nope"}


@pytest.mark.asyncio
async def test_reject_conversation_maps_permission_error_to_403_on_both_routers(monkeypatch):
    uid = uuid.uuid4()
    conv_id = uuid.uuid4()
    db = SimpleNamespace(commit=AsyncMock())

    monkeypatch.setattr(
        conversations_ep.chat_svc,
        "reject_conversation",
        AsyncMock(side_effect=PermissionError("Only pending direct message requests can be rejected.")),
    )

    with pytest.raises(HTTPException) as exc1:
        await conversations_ep.reject_conversation(conv_id, SimpleNamespace(id=uid), db)
    assert exc1.value.status_code == 403
    assert exc1.value.detail["code"] == "CHAT_FORBIDDEN"

    with pytest.raises(HTTPException) as exc2:
        await chat_rest.reject_conversation(conv_id, SimpleNamespace(id=uid), db)
    assert exc2.value.status_code == 403
    assert exc2.value.detail["code"] == "CHAT_FORBIDDEN"


@pytest.mark.asyncio
async def test_chat_rest_commits_before_ws_broadcast(monkeypatch):
    uid = uuid.uuid4()
    conv_id = uuid.uuid4()
    msg_id = uuid.uuid4()
    events: list[str] = []

    class _TrackingDb:
        async def commit(self):
            events.append("commit")

    async def fake_notify(*_args, **_kwargs):
        events.append("ws_notify")

    dto = MessageDTO(
        id=msg_id,
        conversation_id=conv_id,
        sender_id=uid,
        content="hi",
        content_type="text",
        created_at=datetime.datetime.now(datetime.timezone.utc),
    )
    monkeypatch.setattr(chat_rest.chat_svc, "send_message", AsyncMock(return_value=dto))
    monkeypatch.setattr(chat_rest.chat_svc, "mark_conversation_read", AsyncMock(return_value=None))
    monkeypatch.setattr(chat_rest, "_notify_conversation", fake_notify)

    await chat_rest.send_message(
        conv_id,
        SendMessageBody(content="hi"),
        SimpleNamespace(id=uid),
        _TrackingDb(),
    )
    assert events == ["commit", "ws_notify"]

    events.clear()
    await chat_rest.mark_read(
        conv_id,
        MarkReadBody(last_read_message_id=msg_id),
        SimpleNamespace(id=uid),
        _TrackingDb(),
    )
    assert events == ["commit", "ws_notify"]

    # mark_read maps PermissionError -> 403 and ValueError -> 400
    monkeypatch.setattr(
        chat_rest.chat_svc,
        "mark_conversation_read",
        AsyncMock(side_effect=PermissionError("forbidden")),
    )
    with pytest.raises(HTTPException) as exc_perm:
        await chat_rest.mark_read(
            conv_id,
            MarkReadBody(last_read_message_id=msg_id),
            SimpleNamespace(id=uid),
            _TrackingDb(),
        )
    assert exc_perm.value.status_code == 403


# ── 6. Dashboard days bound, hydration local-day sum, health_metrics/meals ───


@pytest.mark.asyncio
async def test_dashboard_hydration_goal_sums_local_day_hydration_ml(monkeypatch):
    uid = uuid.uuid4()
    user = SimpleNamespace(id=uid, email="u@test.com", display_name="User", profile=None)

    monkeypatch.setattr(dashboard_svc, "_latest_metrics", AsyncMock(return_value=[]))
    monkeypatch.setattr(dashboard_svc, "_today_meals", AsyncMock(return_value=[]))
    monkeypatch.setattr(dashboard_svc, "_today_steps", AsyncMock(return_value=None))

    class _FakeRes:
        def scalar_one(self):
            return 1250.0

    class _FakeDb:
        async def execute(self, _stmt):
            return _FakeRes()

    summary = await dashboard_svc.get_dashboard_summary(_FakeDb(), user, tzid="Asia/Ho_Chi_Minh")
    water_goal = next(g for g in summary.goals if g.id == "goal-water")
    assert water_goal.current == 1250.0
    assert water_goal.target == 2000


@pytest.mark.asyncio
async def test_endpoint_bounds_and_validation_return_422():
    uid = uuid.uuid4()
    app.dependency_overrides[get_current_user] = lambda: SimpleNamespace(
        id=uid, email="u@test.com", display_name="User", profile=None
    )
    app.dependency_overrides[get_db] = lambda: SimpleNamespace()
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            r1 = await client.get("/v1/dashboard/vitals-extended?days=700000")
            assert r1.status_code == 422

            r2 = await client.get("/v1/dashboard/vitals-extended?days=0")
            assert r2.status_code == 422

            r3 = await client.get("/v1/health-metrics/compare?metrics=not_a_metric")
            assert r3.status_code == 422

            r4 = await client.get("/v1/health-metrics?date_from=2025-01-01&date_to=2026-12-31")
            assert r4.status_code == 422

            r5 = await client.get("/v1/meals?date_from=2025-01-01&date_to=2026-12-31")
            assert r5.status_code == 422

            r6 = await client.get("/v1/meals/calories-summary?date_from=2025-01-01&date_to=2026-12-31")
            assert r6.status_code == 422
    finally:
        app.dependency_overrides.clear()


# ── 7. Auth email normalization & update_meal_status_sync ────────────────────


def test_auth_otp_and_reset_bodies_normalize_email():
    req = RequestOtpBody(email="  Alice@Example.COM  ", purpose="login")
    assert req.email == "alice@example.com"

    ver = VerifyOtpBody(email="  Bob@Example.COM ", purpose="login", code="123456")
    assert ver.email == "bob@example.com"

    rst = ResetPasswordBody(
        email="  Carol@Example.COM ",
        new_password="ValidPassword123!",
        reset_token="a" * 32,
    )
    assert rst.email == "carol@example.com"


def test_update_meal_status_sync_preserves_notes_and_guards_status(monkeypatch):
    meal_id = uuid.uuid4()
    executed: list = []

    class _FakeSyncDb:
        def __init__(self, meal_obj):
            self._meal = meal_obj
            self.committed = False

        def execute(self, stmt):
            executed.append(stmt)
            if len(executed) == 1:
                return SimpleNamespace(scalar_one_or_none=lambda: self._meal)
            return SimpleNamespace(rowcount=1)

        def commit(self):
            self.committed = True

    meal = SimpleNamespace(
        id=meal_id,
        name="Bữa trưa",
        status=MealStatusEnum.PROCESSING,
        nutrition_result={"notes": "Less sugar", "source": "manual"},
    )
    db = _FakeSyncDb(meal)

    @contextmanager
    def fake_ctx():
        yield db

    monkeypatch.setattr(meal_analysis, "get_sync_db_context", fake_ctx)

    meal_analysis.update_meal_status_sync(
        meal_id,
        MealStatusEnum.ANALYZED,
        {"dish_name": "Pho", "calories": 450.0},
    )
    assert db.committed is True
    assert len(executed) == 2
    compiled_params = executed[1].compile().params
    assert compiled_params["nutrition_result"]["notes"] == "Less sugar"
    assert compiled_params["nutrition_result"]["calories"] == 450.0
    # A name the person typed is never replaced by the recognised dish.
    assert "name" not in compiled_params

    # If meal is already ANALYZED (query with status IN (PENDING, PROCESSING) returns None), no update runs.
    executed.clear()
    db_none = _FakeSyncDb(None)

    @contextmanager
    def fake_ctx_none():
        yield db_none

    monkeypatch.setattr(meal_analysis, "get_sync_db_context", fake_ctx_none)
    meal_analysis.update_meal_status_sync(meal_id, MealStatusEnum.FAILED, {"__error__": {"code": "X"}})
    assert len(executed) == 1
    assert db_none.committed is False


@pytest.mark.parametrize(
    ("status", "nutrition", "expected_name"),
    [
        (MealStatusEnum.ANALYZED, {"dish_name": " Phở bò ", "calories": 450.0}, "Phở bò"),
        (MealStatusEnum.ANALYZED, {"dish_name": "x" * 400}, "x" * Meal.name.type.length),
        (MealStatusEnum.ANALYZED, {"calories": 450.0}, None),
        (MealStatusEnum.FAILED, {"__error__": {"code": "X"}}, None),
    ],
)
def test_unnamed_photo_meal_takes_the_recognised_dish_name(monkeypatch, status, nutrition, expected_name):
    executed: list = []
    meal = SimpleNamespace(
        id=uuid.uuid4(),
        name=meal_analysis.DEFAULT_PHOTO_MEAL_NAME,
        status=MealStatusEnum.PROCESSING,
        nutrition_result=None,
    )

    def execute(stmt):
        executed.append(stmt)
        return SimpleNamespace(scalar_one_or_none=lambda: meal)

    @contextmanager
    def fake_ctx():
        yield SimpleNamespace(execute=execute, commit=lambda: None)

    monkeypatch.setattr(meal_analysis, "get_sync_db_context", fake_ctx)

    meal_analysis.update_meal_status_sync(meal.id, status, nutrition)

    assert executed[1].compile().params.get("name") == expected_name


# ── 8. _metrics_guard Cloudflare-via-Docker-bridge + CORS Idempotency-Key ───


def test_metrics_guard_blocks_cloudflare_public_ip_via_docker_bridge(monkeypatch):
    monkeypatch.setattr(settings, "app_env", "development")
    monkeypatch.setattr(settings, "node_env", "development")
    monkeypatch.setattr(settings, "metrics_token", None)
    monkeypatch.setattr(settings, "metrics_allow_local", True)

    cf_req = SimpleNamespace(
        client=SimpleNamespace(host="172.18.0.4"),
        headers={"cf-connecting-ip": "198.51.100.25"},
    )
    with pytest.raises(HTTPException) as exc:
        _metrics_guard(cf_req)
    assert exc.value.status_code == 404

    # Direct local dev scrape (no forwarding headers) is still allowed in dev.
    local_req = SimpleNamespace(
        client=SimpleNamespace(host="127.0.0.1"),
        headers={},
    )
    _metrics_guard(local_req)


def test_cors_allows_idempotency_key_header():
    cors_mw = next(m for m in app.user_middleware if m.cls.__name__ == "CORSMiddleware")
    assert "Idempotency-Key" in cors_mw.kwargs["allow_headers"]


@pytest.mark.asyncio
async def test_devices_ingest_404_releases_idempotency_slot(monkeypatch):
    uid = uuid.uuid4()
    device_id = uuid.uuid4()
    released: list[tuple] = []

    class _FakeRedis:
        def __init__(self):
            self.values: dict[str, str] = {}

        async def get(self, key: str):
            return self.values.get(key)

        async def set(self, key: str, value: str, *, nx: bool = False, ex: int | None = None):
            if nx and key in self.values:
                return None
            self.values[key] = value
            return True

        async def delete(self, key: str):
            released.append((key,))
            self.values.pop(key, None)
            return 1

        async def eval(self, _script, _numkeys, _key, _window):
            return 1

    redis = _FakeRedis()
    app.dependency_overrides[get_current_user] = lambda: SimpleNamespace(id=uid, email="u@test.com")
    app.dependency_overrides[get_redis] = lambda: redis
    app.dependency_overrides[get_db] = lambda: SimpleNamespace()
    monkeypatch.setattr(
        devices_ep,
        "_load_user_device",
        AsyncMock(side_effect=ApiException(status_code=404, code="NOT_FOUND", message="Device not found.")),
    )

    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            headers = {"Idempotency-Key": "retry-after-404"}
            body = {"records": [], "next_changes_tokens": {}}
            r1 = await client.post(f"/v1/devices/{device_id}/ingest", json=body, headers=headers)
            r2 = await client.post(f"/v1/devices/{device_id}/ingest", json=body, headers=headers)
        assert r1.status_code == 404
        assert r2.status_code == 404  # Not 409 IDEMPOTENT_INFLIGHT!
        assert len(released) == 2
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_chat_service_reject_conversation_blocks_accepted_and_group():
    from app.services import chat as chat_svc

    conv_id = uuid.uuid4()
    uid = uuid.uuid4()

    class _SeqDb:
        def __init__(self, responses):
            self._it = iter(responses)

        async def execute(self, _stmt):
            val = next(self._it)
            return SimpleNamespace(scalar_one_or_none=lambda: val)

    # Accepted DIRECT conversation -> PermissionError
    db_accepted = _SeqDb([
        SimpleNamespace(is_accepted=True),
        SimpleNamespace(id=conv_id, type=ConversationTypeEnum.DIRECT),
    ])
    with pytest.raises(PermissionError):
        await chat_svc.reject_conversation(db_accepted, conv_id, uid)

    # Unaccepted GROUP conversation -> PermissionError
    db_group = _SeqDb([
        SimpleNamespace(is_accepted=False),
        SimpleNamespace(id=conv_id, type=ConversationTypeEnum.GROUP),
    ])
    with pytest.raises(PermissionError):
        await chat_svc.reject_conversation(db_group, conv_id, uid)


@pytest.mark.asyncio
async def test_ws_conv_sync_scopes_cursor_to_conversation_and_queries_after(monkeypatch):
    from app.ws import chat_router

    conv_id = uuid.uuid4()
    uid = uuid.uuid4()
    after_msg_id = uuid.uuid4()
    cursor_ts = datetime.datetime(2026, 12, 17, 10, 0, tzinfo=datetime.timezone.utc)
    sent_frames: list[dict] = []
    captured_get_messages: list[dict] = []

    async def fake_send_to_ws(_ws, msg):
        sent_frames.append(msg)

    async def fake_get_messages(db, cid, user_id, **kwargs):
        captured_get_messages.append({"cid": cid, "user_id": user_id, **kwargs})
        return [], False

    fake_manager = SimpleNamespace(send_to_ws=fake_send_to_ws)
    monkeypatch.setattr(chat_router.chat_svc, "assert_member", AsyncMock(return_value=None))
    monkeypatch.setattr(chat_router.chat_svc, "get_messages", fake_get_messages)

    # Case 1: Cursor exists in this conversation -> get_messages called with after=cursor_ts
    executed_sql: list[str] = []

    class _DbHit:
        async def execute(self, stmt):
            executed_sql.append(str(stmt))
            return SimpleNamespace(scalar_one_or_none=lambda: cursor_ts)

    await chat_router.handle_ws_event(
        ws=SimpleNamespace(),
        user_id=uid,
        user_id_str=str(uid),
        event_type="conv:sync",
        payload={"conversation_id": str(conv_id), "after_message_id": str(after_msg_id)},
        db=_DbHit(),
        manager=fake_manager,
        ts_now=lambda: "2026-12-17T10:00:00+00:00",
    )
    assert "messages.conversation_id" in executed_sql[0]
    assert captured_get_messages == [{"cid": conv_id, "user_id": uid, "after": cursor_ts, "limit": 50}]

    # Case 2: Cursor belongs to another conversation (query returns None) -> empty list, no get_messages dump
    sent_frames.clear()
    captured_get_messages.clear()

    class _DbMiss:
        async def execute(self, _stmt):
            return SimpleNamespace(scalar_one_or_none=lambda: None)

    await chat_router.handle_ws_event(
        ws=SimpleNamespace(),
        user_id=uid,
        user_id_str=str(uid),
        event_type="conv:sync",
        payload={"conversation_id": str(conv_id), "after_message_id": str(uuid.uuid4())},
        db=_DbMiss(),
        manager=fake_manager,
        ts_now=lambda: "2026-12-17T10:00:00+00:00",
    )
    assert captured_get_messages == []
    assert sent_frames[-1]["event"] == "conv:sync:result"
    assert sent_frames[-1]["payload"]["messages"] == []


def test_settings_accepts_rendered_notification_internal_token_from_env_file(tmp_path):
    """Regression: render-env.mjs emits NOTIFICATION_INTERNAL_TOKEN into backend/.env;
    Settings (extra='forbid') must accept it without raising extra_forbidden."""
    from app.core.config import Settings

    env_file = tmp_path / "backend.env"
    env_file.write_text(
        "\n".join(
            [
                "APP_ENV=development",
                "DEBUG=true",
                "LOG_FORMAT=text",
                "SECRET_KEY=test-secret-key-0123456789abcdef",
                "BFF_SHARED_SECRET=test-bff-secret-0123456789abcdef",
                "METRICS_TOKEN=test-metrics-token-0123456789",
                "NOTIFICATION_INTERNAL_TOKEN=test-notif-token-0123456789abcdef",
            ]
        )
        + "\n",
        encoding="utf-8",
    )

    loaded = Settings(_env_file=str(env_file))
    assert loaded.notification_internal_token == "test-notif-token-0123456789abcdef"
    assert loaded.metrics_token == "test-metrics-token-0123456789"


# ── 9. Non-blocking storage proxy reads, meal idempotency, TZ, compare, OTP ──


@pytest.mark.asyncio
async def test_storage_proxy_endpoints_offload_reads_to_worker_thread(monkeypatch):
    monkeypatch.setattr(storage.settings, "storage_endpoint", "http://minio:9000")
    monkeypatch.setattr(storage.settings, "storage_bucket_meals", "meals")
    uid = uuid.uuid4()
    meal_id = uuid.uuid4()
    req_id = uuid.uuid4()
    file_id = uuid.uuid4()
    loop_thread_id = threading.get_ident()
    observed_threads: list[int] = []

    def recording_reader(data: bytes, content_type: str):
        def _read(_bucket: str, _key: str) -> tuple[bytes, str]:
            observed_threads.append(threading.get_ident())
            return data, content_type

        return _read

    meal = SimpleNamespace(
        id=meal_id,
        user_id=uid,
        image_url=f"http://minio:9000/meals/{uid}/{file_id}.jpg",
    )
    monkeypatch.setattr(meals_ep.meal_svc, "get_meal_by_id", AsyncMock(return_value=meal))
    monkeypatch.setattr(meals_ep, "read_object_with_meta", recording_reader(b"JPG", "image/jpeg"))
    meal_resp = await meals_ep.get_meal_image(
        meal_id=meal_id,
        current_user=SimpleNamespace(id=uid),
        db=SimpleNamespace(),
    )
    assert meal_resp.status_code == 200
    assert meal_resp.body == b"JPG"

    avatar_target = SimpleNamespace(
        id=uid,
        profile=SimpleNamespace(avatar_url=f"http://minio:9000/meals/profile-avatars/{uid}/{file_id}.png"),
    )

    class _AvatarDb:
        async def execute(self, _stmt):
            return SimpleNamespace(scalar_one_or_none=lambda: avatar_target)

    monkeypatch.setattr(users_ep, "read_object_with_meta", recording_reader(b"PNG", "image/png"))
    avatar_resp = await users_ep.get_user_avatar(
        user_id=uid,
        current_user=SimpleNamespace(id=uid),
        db=_AvatarDb(),
    )
    assert avatar_resp.status_code == 200
    assert avatar_resp.body == b"PNG"

    now = datetime.datetime.now(datetime.timezone.utc)
    fake_report = SimpleNamespace(
        id=req_id,
        user_id=uid,
        status="completed",
        period="7d",
        completed_at=now,
        expires_at=now + datetime.timedelta(hours=1),
        bucket="medical-docs",
        key=f"reports/{uid}/{req_id}.pdf",
    )
    monkeypatch.setattr(reports_ep.report_export_svc, "get_report_request", AsyncMock(return_value=fake_report))
    monkeypatch.setattr(reports_ep, "read_object_with_meta", recording_reader(b"%PDF", "application/pdf"))
    monkeypatch.setattr(reports_ep, "audit", AsyncMock())
    report_resp = await reports_ep.get_report_pdf_file(
        request_id=req_id,
        request=SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={}),
        current_user=SimpleNamespace(id=uid),
        db=SimpleNamespace(commit=AsyncMock()),
    )
    assert report_resp.status_code == 200
    assert report_resp.body == b"%PDF"

    assert len(observed_threads) == 3
    assert all(tid != loop_thread_id for tid in observed_threads)


@pytest.mark.asyncio
async def test_create_meal_preserves_idempotency_slot_when_status_bump_fails_after_enqueue(monkeypatch):
    uid = uuid.uuid4()
    meal_id = uuid.uuid4()
    now = datetime.datetime.now(datetime.timezone.utc)
    image_url = f"http://minio:9000/meals/{uid}/{uuid.uuid4()}.jpg"

    class _ExpiringMeal:
        def __init__(self):
            self.id = meal_id
            self.user_id = uid
            self.name = "Pho Bo"
            self.image_url = image_url
            self.job_id = None
            self.status = MealStatusEnum.PENDING
            self.nutrition_result = None
            self.logged_at = now
            self.created_at = now
            self._expired = False

        def expire(self):
            self._expired = True

        def __getattribute__(self, name: str):
            if name != "_expired" and name != "expire" and object.__getattribute__(self, "_expired"):
                raise RuntimeError(f"Unexpected post-rollback attribute read on expired meal: {name}")
            return object.__getattribute__(self, name)

    meal_obj = _ExpiringMeal()

    class _FlakyStatusBumpDb:
        def __init__(self):
            self.commit_calls = 0
            self.rollback_calls = 0

        async def commit(self):
            self.commit_calls += 1
            if self.commit_calls > 1:
                raise RuntimeError("transient db error during secondary status commit")

        async def execute(self, _stmt):
            raise RuntimeError("transient db error during PENDING->PROCESSING update")

        async def rollback(self):
            self.rollback_calls += 1
            meal_obj.expire()

    db = _FlakyStatusBumpDb()
    release_mock = AsyncMock()
    store_mock = AsyncMock()

    monkeypatch.setattr(
        meals_ep.idem_svc,
        "acquire_or_wait",
        AsyncMock(return_value=IdempotencyResult(outcome=IdempotencyOutcome.OWN, payload=None)),
    )
    monkeypatch.setattr(meals_ep.idem_svc, "release", release_mock)
    monkeypatch.setattr(meals_ep.idem_svc, "store", store_mock)
    monkeypatch.setattr(
        meals_ep,
        "_read_validated_meal_image",
        AsyncMock(return_value=(b"\xff\xd8\xff", "image/jpeg", "jpg")),
    )
    monkeypatch.setattr(meals_ep, "assert_ai_worker_ready_for_meal_analysis", AsyncMock())
    monkeypatch.setattr(meals_ep, "upload_file", lambda **_kwargs: image_url)
    monkeypatch.setattr(meals_ep.meal_svc, "create_meal", AsyncMock(return_value=meal_obj))
    monkeypatch.setattr(
        meals_ep.analyze_meal_image,
        "apply_async",
        MagicMock(side_effect=lambda args, task_id: SimpleNamespace(id=task_id)),
    )

    fake_request = SimpleNamespace(headers={"Idempotency-Key": "meal-idem-1", "content-type": "multipart/form-data"})
    fake_upload = SimpleNamespace(filename="pho.jpg", read=AsyncMock(return_value=b""), seek=AsyncMock())

    resp = await meals_ep.create_meal(
        request=fake_request,
        current_user=SimpleNamespace(id=uid),
        db=db,
        redis=SimpleNamespace(),
        name_form="Pho Bo",
        notes_form=None,
        logged_at_form=now,
        image=fake_upload,
    )

    assert resp.data.id == meal_id
    assert resp.data.status == MealStatusEnum.PENDING.value
    assert resp.data.job_id is not None
    assert db.commit_calls == 1
    assert db.rollback_calls == 1
    assert store_mock.await_count == 1
    assert release_mock.await_count == 0


@pytest.mark.asyncio
async def test_create_meal_does_not_release_idempotency_slot_if_cache_store_fails_after_enqueue(monkeypatch):
    uid = uuid.uuid4()
    meal_id = uuid.uuid4()
    now = datetime.datetime.now(datetime.timezone.utc)
    image_url = f"http://minio:9000/meals/{uid}/{uuid.uuid4()}.jpg"
    meal_obj = SimpleNamespace(
        id=meal_id,
        user_id=uid,
        name="Bun Cha",
        image_url=image_url,
        job_id=None,
        status=MealStatusEnum.PENDING,
        nutrition_result=None,
        logged_at=now,
        created_at=now,
    )

    class _OkDb:
        async def commit(self):
            return None

        async def execute(self, _stmt):
            return SimpleNamespace(rowcount=1)

    release_mock = AsyncMock()
    monkeypatch.setattr(
        meals_ep.idem_svc,
        "acquire_or_wait",
        AsyncMock(return_value=IdempotencyResult(outcome=IdempotencyOutcome.OWN, payload=None)),
    )
    monkeypatch.setattr(meals_ep.idem_svc, "release", release_mock)
    monkeypatch.setattr(meals_ep.idem_svc, "store", AsyncMock(side_effect=RuntimeError("redis write timeout")))
    monkeypatch.setattr(
        meals_ep,
        "_read_validated_meal_image",
        AsyncMock(return_value=(b"\xff\xd8\xff", "image/jpeg", "jpg")),
    )
    monkeypatch.setattr(meals_ep, "assert_ai_worker_ready_for_meal_analysis", AsyncMock())
    monkeypatch.setattr(meals_ep, "upload_file", lambda **_kwargs: image_url)
    monkeypatch.setattr(meals_ep.meal_svc, "create_meal", AsyncMock(return_value=meal_obj))
    monkeypatch.setattr(
        meals_ep.analyze_meal_image,
        "apply_async",
        MagicMock(side_effect=lambda args, task_id: SimpleNamespace(id=task_id)),
    )

    fake_request = SimpleNamespace(headers={"Idempotency-Key": "meal-idem-2", "content-type": "multipart/form-data"})
    with pytest.raises(RuntimeError, match="redis write timeout"):
        await meals_ep.create_meal(
            request=fake_request,
            current_user=SimpleNamespace(id=uid),
            db=_OkDb(),
            redis=SimpleNamespace(),
            name_form="Bun Cha",
            notes_form=None,
            logged_at_form=now,
            image=SimpleNamespace(filename="buncha.jpg", read=AsyncMock(return_value=b""), seek=AsyncMock()),
        )
    assert release_mock.await_count == 0


@pytest.mark.parametrize(
    "raw_tz",
    ["/etc/passwd", "../UTC", "Asia/Tokyo\x00", "Invalid/Zone", "", "   "],
)
def test_dashboard_resolve_tz_falls_back_to_utc_on_malformed_values(raw_tz: str):
    assert dashboard_svc._resolve_tz(raw_tz) is datetime.timezone.utc


def test_dashboard_resolve_tz_accepts_valid_iana_zone():
    assert dashboard_svc._resolve_tz("Asia/Ho_Chi_Minh") == ZoneInfo("Asia/Ho_Chi_Minh")


@pytest.mark.asyncio
async def test_dashboard_summary_endpoint_handles_malformed_timezone_without_500(monkeypatch):
    uid = uuid.uuid4()
    user = SimpleNamespace(id=uid, email="u@test.com", display_name="User", profile=None)
    monkeypatch.setattr(dashboard_svc, "_latest_metrics", AsyncMock(return_value=[]))
    monkeypatch.setattr(dashboard_svc, "_today_meals", AsyncMock(return_value=[]))
    monkeypatch.setattr(dashboard_svc, "_today_steps", AsyncMock(return_value=None))

    class _FakeDb:
        async def execute(self, _stmt):
            return SimpleNamespace(scalar_one=lambda: 0.0)

    app.dependency_overrides[get_current_user] = lambda: user
    app.dependency_overrides[get_db] = lambda: _FakeDb()
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            r_query = await client.get("/v1/dashboard/summary", params={"tzid": "/etc/passwd"})
            assert r_query.status_code == 200

            r_header = await client.get("/v1/dashboard/summary", headers={"X-Timezone": "../UTC"})
            assert r_header.status_code == 200
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_health_metrics_compare_validates_metric_count_bounds(monkeypatch):
    uid = uuid.uuid4()
    monkeypatch.setattr(health_metrics_ep.health_metric_svc, "compare_metrics", AsyncMock(return_value=[]))
    app.dependency_overrides[get_current_user] = lambda: SimpleNamespace(
        id=uid, email="u@test.com", display_name="User", profile=None
    )
    app.dependency_overrides[get_db] = lambda: SimpleNamespace()
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            for bad_metrics in (
                "",
                "heart_rate",
                "heart_rate,steps,sleep_minutes,weight_kg,spo2",
            ):
                resp = await client.get("/v1/health-metrics/compare", params={"metrics": bad_metrics})
                assert resp.status_code == 422, f"Expected 422 for metrics={bad_metrics!r}"
                assert resp.json()["error"]["code"] == "VALIDATION_ERROR"

            ok_resp = await client.get("/v1/health-metrics/compare", params={"metrics": "heart_rate,steps"})
            assert ok_resp.status_code == 200
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_otp_service_normalizes_mixed_case_emails():
    captured_stmts: list = []
    added_records: list = []

    class _FakeDb:
        async def execute(self, stmt):
            captured_stmts.append(stmt)
            return SimpleNamespace(scalars=lambda: SimpleNamespace(first=lambda: None))

        def add(self, obj):
            added_records.append(obj)

        async def flush(self):
            return None

    db = _FakeDb()
    mixed_email = "  Alice.OAuth@Example.COM  "
    expires_at = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(minutes=5)

    await otp_svc.cleanup_expired_otps(db, mixed_email, "delete_account")
    await otp_svc.get_latest_active_otp(db, mixed_email, "delete_account")
    created = await otp_svc.create_otp_audit_record(db, mixed_email, "delete_account", "654321", expires_at)

    assert len(captured_stmts) == 2
    for stmt in captured_stmts:
        params = stmt.compile().params
        assert "alice.oauth@example.com" in params.values()
        assert mixed_email not in params.values()

    assert created.email == "alice.oauth@example.com"
    assert added_records == [created]


@pytest.mark.asyncio
async def test_soft_delete_account_normalizes_mixed_case_oauth_email_for_otp_lookup(monkeypatch):
    uid = uuid.uuid4()
    purge_at = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=30)
    oauth_user = SimpleNamespace(
        id=uid,
        email="Alice.OAuth@Example.COM",
        has_password=False,
        purge_at=purge_at,
    )
    otp_record = SimpleNamespace(
        id=uuid.uuid4(),
        email="alice.oauth@example.com",
        code_hash=otp_svc.hash_otp_code("123456"),
        attempts_left=5,
        consumed_at=None,
    )
    lookup_emails: list[str] = []

    async def fake_get_latest_active_otp(*, db, email: str, purpose: str):
        lookup_emails.append(email)
        return otp_record

    from app.services import notifications as notif_svc

    monkeypatch.setattr(users_ep, "get_latest_active_otp", fake_get_latest_active_otp)
    monkeypatch.setattr(users_ep, "mark_otp_consumed", AsyncMock())
    monkeypatch.setattr(users_ep.deletion_svc, "request_deletion", AsyncMock(return_value=oauth_user))
    monkeypatch.setattr(users_ep.deletion_svc, "revoke_all_sessions", AsyncMock())
    monkeypatch.setattr(users_ep, "audit", AsyncMock())
    monkeypatch.setattr(notif_svc, "enqueue", AsyncMock(return_value=SimpleNamespace(id=uuid.uuid4())))
    monkeypatch.setattr(notif_svc, "emit_notification_created", AsyncMock())
    monkeypatch.setattr("app.services.notification_text.recipient_locale", AsyncMock(return_value="vi"))

    body = users_ep.DeleteAccountBody(
        confirmation_email="Alice.OAuth@Example.COM",
        otp_code="123456",
    )
    resp = await users_ep.soft_delete_account(
        body=body,
        request=SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={}),
        credentials=None,
        current_user=oauth_user,
        db=SimpleNamespace(commit=AsyncMock()),
        redis=SimpleNamespace(
            get=AsyncMock(return_value=None),
            delete=AsyncMock(return_value=0),
            incr=AsyncMock(return_value=1),
            expire=AsyncMock(return_value=True),
        ),
    )

    assert lookup_emails == ["alice.oauth@example.com"]
    assert resp["data"]["status"] == "pending_deletion"



