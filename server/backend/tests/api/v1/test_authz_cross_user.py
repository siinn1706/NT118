"""Cross-user IDOR tests — REST endpoints.

Asserts that user_b cannot read, update, or delete resources owned by user_a.
Parametrized from tests/fixtures/idor-audit-matrix.md rows with a path-ID parameter.
"""
from __future__ import annotations

import datetime
import re
import uuid

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import AsyncSessionLocal, engine
from app.adapters.redis_client import close_redis, get_redis
from app.core.security import create_access_token
from app.main import app
from app.models.audit import AuditEventTypeEnum, AuditLog
from app.models.core import (
    Appointment,
    AppointmentAsset,
    AppointmentStatusEnum,
    ConnectedDevice,
    HealthMetric,
    Meal,
    MealStatusEnum,
    MedicationPlan,
    MetricTypeEnum,
    Notification,
    NotificationKindEnum,
    Plan,
    PrescriptionAsset,
    Reminder,
    ReminderRepeatEnum,
    ReminderTypeEnum,
    User,
    UserProfile,
    WearableProviderEnum,
    WearableSourceEnum,
)
from app.models.emergency import EmergencyShareToken
from app.models.health_goal import HealthGoal
from app.models.social import Friendship, FriendshipStatusEnum
from app.schemas.emergency import SosAlertResult
from app.services import emergency_sos as sos_svc
from app.services.emergency_profile import prepare_token_secret
from tests._helpers.matrix_loader import REST_MATRIX_PATH, RestMatrixRow, load_rest_matrix

assert REST_MATRIX_PATH.is_file(), f"IDOR audit matrix not found at {REST_MATRIX_PATH}"

_NOW = datetime.datetime.now(datetime.timezone.utc)
_TINY_PNG = (
    b"\x89PNG\r\n\x1a\n"
    b"\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x02\x00\x00\x00\x90wS\xde"
    b"\x00\x00\x00\x0cIDATx\x9cc`\xf8\xff\xff?\x00\x05\xfe\x02\xfe\xdc\xccY\xe7"
    b"\x00\x00\x00\x00IEND\xaeB`\x82"
)


# ── Live database & authenticated HTTP client fixtures ────────────────────────

async def _create_test_user(db: AsyncSession, prefix: str) -> User:
    uid = uuid.uuid4()
    user = User(
        id=uid,
        email=f"{prefix}-{uid.hex[:10]}@authz-test.local",
        username=f"{prefix}_{uid.hex[:10]}",
        display_name=f"User {prefix}",
        hashed_password="not-a-real-password-hash",
    )
    db.add(user)
    await db.commit()
    return user


@pytest_asyncio.fixture
async def db():
    async with AsyncSessionLocal() as session:
        try:
            yield session
        finally:
            await session.rollback()
    await close_redis()
    await engine.dispose()


@pytest_asyncio.fixture
async def user_a(db: AsyncSession):
    user = await _create_test_user(db, "alice")
    user_id = user.id
    try:
        yield user
    finally:
        cleanup_ids = [user_id, *db.info.get("extra_user_ids", [])]
        async with AsyncSessionLocal() as cleanup_db:
            await cleanup_db.execute(delete(User).where(User.id.in_(cleanup_ids)))
            await cleanup_db.commit()


@pytest_asyncio.fixture
async def user_b(db: AsyncSession):
    user = await _create_test_user(db, "bob")
    user_id = user.id
    try:
        yield user
    finally:
        async with AsyncSessionLocal() as cleanup_db:
            await cleanup_db.execute(delete(User).where(User.id == user_id))
            await cleanup_db.commit()


@pytest_asyncio.fixture
async def client_a(user_a: User):
    token = create_access_token(str(user_a.id))
    async with AsyncClient(
        transport=ASGITransport(app=app),
        base_url="http://test",
        headers={"Authorization": f"Bearer {token}"},
    ) as client:
        yield client


@pytest_asyncio.fixture
async def client_b(user_b: User):
    token = create_access_token(str(user_b.id))
    async with AsyncClient(
        transport=ASGITransport(app=app),
        base_url="http://test",
        headers={"Authorization": f"Bearer {token}"},
    ) as client:
        yield client


# ── Resource seeders ──────────────────────────────────────────────────────────

async def _seed_appointment(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    appt_id = uuid.uuid4()
    appt = Appointment(
        id=appt_id,
        user_id=owner.id,
        appointment_date=_NOW + datetime.timedelta(days=7),
        doctor_name="Dr. Test",
        status=AppointmentStatusEnum.UPCOMING,
    )
    asset = AppointmentAsset(
        id=uuid.uuid4(),
        appointment_id=appt_id,
        uploaded_by=owner.id,
        kind="attachment",
        bucket="medical-docs",
        key=f"{owner.id}/doc.pdf",
        mime_type="application/pdf",
        size_bytes=16,
        sha256="0" * 64,
        original_filename="doc.pdf",
    )
    rx_asset = PrescriptionAsset(
        id=uuid.uuid4(),
        appointment_id=appt_id,
        uploaded_by=owner.id,
        bucket="medical-docs",
        key=f"{owner.id}/rx.pdf",
        mime_type="application/pdf",
        size_bytes=16,
        sha256="1" * 64,
        original_filename="rx.pdf",
    )
    db.add_all([appt, asset, rx_asset])
    await db.commit()
    return {
        "appointment_id": appt_id,
        "asset_id": asset.id,
        "rx_asset_id": rx_asset.id,
    }


async def _seed_reminder(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    row = Reminder(
        id=uuid.uuid4(),
        user_id=owner.id,
        type=ReminderTypeEnum.MEDICINE,
        title="Test Reminder",
        remind_time="08:00",
        repeat=ReminderRepeatEnum.ONCE,
        done=False,
        is_active=True,
        tzid="UTC",
    )
    db.add(row)
    await db.commit()
    return {"reminder_id": row.id}


async def _seed_meal(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    meal_id = uuid.uuid4()
    row = Meal(
        id=meal_id,
        user_id=owner.id,
        name="Test Meal",
        status=MealStatusEnum.ANALYZED,
        logged_at=_NOW,
        job_id=str(meal_id),
    )
    db.add(row)
    await db.commit()
    return {"meal_id": meal_id, "job_id": str(meal_id)}


async def _seed_health_metric(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    row = HealthMetric(
        id=uuid.uuid4(),
        user_id=owner.id,
        metric_type=MetricTypeEnum.HEART_RATE,
        value=72.0,
        unit="bpm",
        recorded_at=_NOW,
        source=WearableSourceEnum.MANUAL,
        is_deleted=False,
    )
    db.add(row)
    await db.commit()
    return {"metric_id": row.id}


async def _seed_notification(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    row = Notification(
        id=uuid.uuid4(),
        user_id=owner.id,
        title="Test Notif",
        body="body",
        kind=NotificationKindEnum.INFO.value,
        is_read=False,
    )
    db.add(row)
    await db.commit()
    return {"notification_id": row.id}


async def _seed_plan(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    row = Plan(
        id=uuid.uuid4(),
        user_id=owner.id,
        title="Test Plan",
        status="active",
    )
    db.add(row)
    await db.commit()
    return {"plan_id": row.id}


async def _seed_health_goal(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    row = HealthGoal(
        id=uuid.uuid4(),
        user_id=owner.id,
        target_weight_kg=68.0,
    )
    db.add(row)
    await db.commit()
    return {"goal_id": row.id}


async def _seed_medication(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    plan = MedicationPlan(
        id=uuid.uuid4(),
        user_id=owner.id,
        name="Metformin",
        start_date=_NOW.date(),
        status="active",
        tzid="UTC",
    )
    appt = Appointment(
        id=uuid.uuid4(),
        user_id=owner.id,
        appointment_date=_NOW + datetime.timedelta(days=5),
        doctor_name="Dr. Med",
        status=AppointmentStatusEnum.UPCOMING,
    )
    db.add_all([plan, appt])
    await db.commit()
    return {"plan_id": plan.id, "appointment_id": appt.id}


async def _seed_device(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    device = ConnectedDevice(
        id=uuid.uuid4(),
        user_id=owner.id,
        provider=WearableProviderEnum.HEALTH_CONNECT,
        external_account_id=f"com.test.{uuid.uuid4().hex[:8]}",
        device_label="Test Watch",
    )
    db.add(device)
    await db.commit()
    return {"device_id": device.id}


async def _seed_friends(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    peer_pending = await _create_test_user(db, "peer_pend")
    peer_accepted = await _create_test_user(db, "peer_acc")
    db.info.setdefault("extra_user_ids", []).extend([peer_pending.id, peer_accepted.id])
    pending = Friendship(
        id=uuid.uuid4(),
        requester_id=owner.id,
        addressee_id=peer_pending.id,
        status=FriendshipStatusEnum.PENDING.value,
    )
    accepted = Friendship(
        id=uuid.uuid4(),
        requester_id=owner.id,
        addressee_id=peer_accepted.id,
        status=FriendshipStatusEnum.ACCEPTED.value,
        responded_at=_NOW,
    )
    db.add_all([pending, accepted])
    await db.commit()
    return {"request_id": pending.id, "user_id": owner.id}


async def _seed_emergency(db: AsyncSession, owner: User) -> dict[str, uuid.UUID | str]:
    _plaintext, digest, _share_url = prepare_token_secret()
    token = EmergencyShareToken(
        id=uuid.uuid4(),
        user_id=owner.id,
        label="wallet",
        token_hash=digest,
    )
    db.add(token)
    await db.commit()
    client_event_id = f"sos_{uuid.uuid4().hex[:16]}"
    await sos_svc.claim_event(
        await get_redis(), owner.id, client_event_id, SosAlertResult(emailed=1)
    )
    return {"token_id": token.id, "client_event_id": client_event_id}


_SEEDERS = {
    "appointments": _seed_appointment,
    "reminders": _seed_reminder,
    "meals": _seed_meal,
    "health_metrics": _seed_health_metric,
    "notifications": _seed_notification,
    "plans": _seed_plan,
    "health_goals": _seed_health_goal,
    "medications": _seed_medication,
    "devices": _seed_device,
    "friends": _seed_friends,
    "emergency": _seed_emergency,
}


# ── Matrix rows the cross-user suite does not run ─────────────────────────────
# Every non-public row with a path id must have a seeder above or be listed here
# with a one-line reason, so a new route can never be skipped silently. Rows
# listed here are marked "Audited: no" in the matrix.

_ADMIN_ONLY = "admin-only route behind require_admin, not owner-scoped; non-admin 403 is tested in test_admin_endpoints.py"
_NO_CONVERSATION_SEEDER = (
    "no conversation seeder yet; member and role checks are covered at service level "
    "in test_conversations_group.py and over WS in tests/ws/test_authz_cross_user_ws.py"
)
_NO_OAUTH_LINK_SEEDER = "no OAuth link seeder yet; owner check not exercised cross-user"
_NO_EXPORT_SEEDER = "no export request seeder yet; owner check not exercised cross-user"
_NO_VISIT_BRIEF_SEEDER = (
    "no visit brief seeder yet; test_visit_briefs_contract.py covers auth only, not ownership"
)

_UNSEEDED_ROWS: dict[tuple[str, str], str] = {
    ("PATCH", "/admin/subscription-plans/{plan_id}"): _ADMIN_ONLY,
    ("GET", "/admin/users/{user_id}"): _ADMIN_ONLY,
    ("POST", "/admin/users/{user_id}/ban"): _ADMIN_ONLY,
    ("GET", "/admin/users/{user_id}/subscription"): _ADMIN_ONLY,
    ("PATCH", "/admin/users/{user_id}/subscription"): _ADMIN_ONLY,
    ("POST", "/admin/users/{user_id}/unban"): _ADMIN_ONLY,
    ("DELETE", "/auth/oauth/links/{link_id}"): _NO_OAUTH_LINK_SEEDER,
    ("GET", "/chat/conversations/{conversation_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/accept"): _NO_CONVERSATION_SEEDER,
    ("GET", "/chat/conversations/{conversation_id}/messages"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/messages"): _NO_CONVERSATION_SEEDER,
    ("DELETE", "/chat/conversations/{conversation_id}/messages/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("PATCH", "/chat/conversations/{conversation_id}/messages/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("DELETE", "/chat/conversations/{conversation_id}/messages/{message_id}/pin"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/messages/{message_id}/pin"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/messages/{message_id}/reactions"): _NO_CONVERSATION_SEEDER,
    ("GET", "/chat/conversations/{conversation_id}/pinned"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/read"): _NO_CONVERSATION_SEEDER,
    ("POST", "/chat/conversations/{conversation_id}/reject"): _NO_CONVERSATION_SEEDER,
    ("PATCH", "/chat/conversations/{conversation_id}/settings"): _NO_CONVERSATION_SEEDER,
    ("GET", "/conversations/{conversation_id}"): _NO_CONVERSATION_SEEDER,
    ("PATCH", "/conversations/{conversation_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/accept"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/leave"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/members"): _NO_CONVERSATION_SEEDER,
    ("DELETE", "/conversations/{conversation_id}/members/{user_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/members/{user_id}/role"): _NO_CONVERSATION_SEEDER,
    ("GET", "/conversations/{conversation_id}/messages"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/messages"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/messages/stream"): _NO_CONVERSATION_SEEDER,
    ("DELETE", "/conversations/{conversation_id}/messages/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("PATCH", "/conversations/{conversation_id}/messages/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/messages/{message_id}/reactions"): _NO_CONVERSATION_SEEDER,
    ("GET", "/conversations/{conversation_id}/pinned"): _NO_CONVERSATION_SEEDER,
    ("DELETE", "/conversations/{conversation_id}/pinned/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/pinned/{message_id}"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/read"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/reject"): _NO_CONVERSATION_SEEDER,
    ("PATCH", "/conversations/{conversation_id}/settings"): _NO_CONVERSATION_SEEDER,
    ("POST", "/conversations/{conversation_id}/transfer-owner"): _NO_CONVERSATION_SEEDER,
    ("GET", "/reports/export-pdf/{request_id}"): _NO_EXPORT_SEEDER,
    ("GET", "/reports/export-pdf/{request_id}/download"): _NO_EXPORT_SEEDER,
    ("GET", "/users/me/export/{request_id}"): _NO_EXPORT_SEEDER,
    ("GET", "/users/me/export/{request_id}/download"): _NO_EXPORT_SEEDER,
    ("DELETE", "/visit-briefs/{brief_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("GET", "/visit-briefs/{brief_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("PATCH", "/visit-briefs/{brief_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("POST", "/visit-briefs/{brief_id}/attach"): _NO_VISIT_BRIEF_SEEDER,
    ("DELETE", "/visit-briefs/{brief_id}/attach/{link_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("POST", "/visit-briefs/{brief_id}/finalize"): _NO_VISIT_BRIEF_SEEDER,
    ("GET", "/visit-briefs/{brief_id}/pdf"): _NO_VISIT_BRIEF_SEEDER,
    ("PATCH", "/visit-briefs/{brief_id}/questions"): _NO_VISIT_BRIEF_SEEDER,
    ("GET", "/visit-briefs/{brief_id}/questions/suggested"): _NO_VISIT_BRIEF_SEEDER,
    ("POST", "/visit-briefs/{brief_id}/route-now"): _NO_VISIT_BRIEF_SEEDER,
    ("POST", "/visit-briefs/{brief_id}/symptoms"): _NO_VISIT_BRIEF_SEEDER,
    ("DELETE", "/visit-briefs/{brief_id}/symptoms/{symptom_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("PATCH", "/visit-briefs/{brief_id}/symptoms/{symptom_id}"): _NO_VISIT_BRIEF_SEEDER,
    ("GET", "/visit-briefs/{brief_id}/triage-history"): _NO_VISIT_BRIEF_SEEDER,
}


# ── Path and payload helpers ──────────────────────────────────────────────────

def _build_path(row: RestMatrixRow, seeded: dict[str, uuid.UUID | str]) -> str:
    def _replace(match: re.Match[str]) -> str:
        name = match.group(1)
        if name == "asset_id" and "/prescription/assets/" in row.path:
            return str(seeded["rx_asset_id"])
        return str(seeded[name])

    return re.sub(r"\{([^}]+)\}", _replace, row.path)


def _request_kwargs(row: RestMatrixRow) -> dict:
    key = (row.method, row.path)
    if key == ("PATCH", "/appointments/{appointment_id}/status"):
        return {"json": {"status": "completed"}}
    if key == ("POST", "/appointments/{appointment_id}/assets"):
        return {"files": {"file": ("test.png", _TINY_PNG, "image/png")}}
    if key == ("POST", "/appointments/{appointment_id}/prescription/assets"):
        return {"files": {"file": ("rx.png", _TINY_PNG, "image/png")}}
    if key == ("POST", "/devices/{device_id}/ingest"):
        return {
            "headers": {"Idempotency-Key": str(uuid.uuid4())},
            "json": {"provider": "health_connect", "records": []},
        }
    if key == ("PATCH", "/devices/{device_id}/permissions"):
        return {"json": {"scopes": ["Steps"]}}
    if key == ("PUT", "/devices/{device_id}/sync-state"):
        return {"json": {"tokens": {}}}
    if key == ("POST", "/medications/{plan_id}/refill"):
        return {"json": {"supply_units": 30}}
    if key == ("PATCH", "/reminders/{reminder_id}"):
        return {"json": {"done": True}}
    if key == ("POST", "/reminders/{reminder_id}/snooze"):
        return {"json": {"minutes": 10}}
    if row.method in ("PATCH", "PUT", "POST"):
        return {"json": {}}
    return {}


# ── Collect matrix rows that need cross-user testing ──────────────────────────

def _idor_candidates() -> list[RestMatrixRow]:
    rows = []
    for row in load_rest_matrix():
        if row.is_public:
            continue
        if not row.has_path_id:
            continue
        if row.module not in _SEEDERS:
            continue
        rows.append(row)
    return rows


_MATRIX_ROWS = _idor_candidates()
_GET_MATRIX_ROWS = [row for row in _MATRIX_ROWS if row.method == "GET"]


# ── Matrix coverage honesty ───────────────────────────────────────────────────

def _owner_scoped_rows() -> list[RestMatrixRow]:
    return [row for row in load_rest_matrix() if row.has_path_id and not row.is_public]


def test_every_owner_scoped_row_is_seeded_or_allowlisted():
    rows = _owner_scoped_rows()
    keys = {(row.method, row.path) for row in rows}
    silent = [
        f"{row.method} {row.path}"
        for row in rows
        if row.module not in _SEEDERS and (row.method, row.path) not in _UNSEEDED_ROWS
    ]
    double = [
        f"{row.method} {row.path}"
        for row in rows
        if row.module in _SEEDERS and (row.method, row.path) in _UNSEEDED_ROWS
    ]
    stale = sorted(f"{method} {path}" for method, path in _UNSEEDED_ROWS.keys() - keys)
    assert not silent, f"rows with neither a seeder nor an allowlist reason: {silent}"
    assert not double, f"rows that have a seeder but are still allowlisted: {double}"
    assert not stale, f"allowlisted rows missing from the matrix: {stale}"
    assert all(reason.strip() and "\n" not in reason for reason in _UNSEEDED_ROWS.values())


def test_matrix_marks_audited_only_rows_that_run():
    running = {(row.method, row.path) for row in _MATRIX_ROWS}
    wrong = [
        f"{row.method} {row.path}: Audited={row.audited!r}"
        for row in _owner_scoped_rows()
        if (row.audited == "yes") != ((row.method, row.path) in running)
        or row.audited not in ("yes", "no")
    ]
    assert not wrong, f"Audited column must be 'yes' exactly for rows this suite runs: {wrong}"


# ── Cross-user denial test ────────────────────────────────────────────────────

@pytest.mark.asyncio
@pytest.mark.parametrize("row", _MATRIX_ROWS, ids=lambda r: f"{r.module}:{r.method}:{r.path}")
async def test_rest_cross_user_denied(
    row: RestMatrixRow,
    client_b: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """user_b must not access a resource owned by user_a."""
    seeded = await _SEEDERS[row.module](db, user_a)
    path = _build_path(row, seeded)
    resp = await client_b.request(row.method.lower(), f"/v1{path}", **_request_kwargs(row))
    assert resp.status_code in (row.fail_status, 403, 404), (
        f"{row.module} {row.method} {path}: expected {row.fail_status} but got {resp.status_code} ({resp.text})"
    )


# ── Positive smoke — owner can access own GET resources ───────────────────────

@pytest.mark.asyncio
@pytest.mark.parametrize("row", _GET_MATRIX_ROWS, ids=lambda r: f"{r.module}:{r.method}:{r.path}")
async def test_rest_owner_can_read_own_resource(
    row: RestMatrixRow,
    client_a: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """Owner must be able to reach own GET resource (owner is not denied)."""
    seeded = await _SEEDERS[row.module](db, user_a)
    path = _build_path(row, seeded)
    resp = await client_a.get(f"/v1{path}")
    assert resp.status_code in (200, 201), (
        f"owner got {resp.status_code} on {path}: {resp.text}"
    )


# ── security_logs: SECURITY_ACCESS_DENIED rows must be filtered ───────────────

@pytest.mark.asyncio
async def test_security_logs_hides_access_denied_events(
    client_b: AsyncClient,
    user_a: User,
    user_b: User,
    db: AsyncSession,
):
    """After a cross-user probe, user_b's /security-logs must not expose SECURITY_ACCESS_DENIED rows."""
    db.add(
        AuditLog(
            user_id=user_b.id,
            event_type=AuditEventTypeEnum.LOGIN_SUCCESS,
            details={"source": "test"},
        )
    )
    await db.commit()

    seeded = await _seed_appointment(db, user_a)
    probe = await client_b.get(f"/v1/appointments/{seeded['appointment_id']}/assets")
    assert probe.status_code == 404

    all_logs = (
        await db.execute(select(AuditLog).where(AuditLog.user_id == user_b.id))
    ).scalars().all()
    stored = [row for row in all_logs if row.event_type == AuditEventTypeEnum.SECURITY_ACCESS_DENIED]
    assert len(stored) >= 1

    resp = await client_b.get("/v1/security-logs/")
    assert resp.status_code == 200
    rows = resp.json()["data"]
    assert any(r.get("event_type") == "login_success" for r in rows)
    denied = [r for r in rows if r.get("event_type") == "security_access_denied"]
    assert denied == [], f"Found {len(denied)} SECURITY_ACCESS_DENIED rows in user_b's log"


# ── Friends role-confusion & SOS cross-user checks ────────────────────────────

@pytest.mark.asyncio
async def test_friends_role_confusion_and_integrity(
    client_a: AsyncClient,
    client_b: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """Requester cannot accept/decline own request, addressee cannot cancel, outsider cannot tamper."""
    user_c = await _create_test_user(db, "charlie")
    db.info.setdefault("extra_user_ids", []).append(user_c.id)
    friendship = Friendship(
        id=uuid.uuid4(),
        requester_id=user_a.id,
        addressee_id=user_c.id,
        status=FriendshipStatusEnum.PENDING.value,
    )
    db.add(friendship)
    await db.commit()

    user_a_id = user_a.id
    friendship_id = friendship.id
    charlie_token = create_access_token(str(user_c.id))
    async with AsyncClient(
        transport=ASGITransport(app=app),
        base_url="http://test",
        headers={"Authorization": f"Bearer {charlie_token}"},
    ) as client_c:
        # Requester cannot accept or decline their own outgoing request
        assert (await client_a.post(f"/v1/friends/requests/{friendship_id}/accept")).status_code == 404
        assert (await client_a.post(f"/v1/friends/requests/{friendship_id}/decline")).status_code == 404

        # Addressee cannot cancel the requester's pending request
        assert (await client_c.delete(f"/v1/friends/requests/{friendship_id}")).status_code == 404

        # Outsider user_b cannot accept, decline, or cancel
        assert (await client_b.post(f"/v1/friends/requests/{friendship_id}/accept")).status_code == 404
        assert (await client_b.post(f"/v1/friends/requests/{friendship_id}/decline")).status_code == 404
        assert (await client_b.delete(f"/v1/friends/requests/{friendship_id}")).status_code == 404

        async with AsyncSessionLocal() as verify_db:
            stored = (await verify_db.execute(select(Friendship).where(Friendship.id == friendship_id))).scalar_one()
            assert stored.status == FriendshipStatusEnum.PENDING.value

        # Addressee accepts, then outsider user_b cannot unfriend user_a
        accept_resp = await client_c.post(f"/v1/friends/requests/{friendship_id}/accept")
        assert accept_resp.status_code == 200

    unfriend_probe = await client_b.delete(f"/v1/friends/{user_a_id}")
    assert unfriend_probe.status_code == 404

    async with AsyncSessionLocal() as verify_db:
        accepted = (await verify_db.execute(select(Friendship).where(Friendship.id == friendship_id))).scalar_one()
        assert accepted.status == FriendshipStatusEnum.ACCEPTED.value


@pytest.mark.asyncio
async def test_emergency_token_cross_user_revoke_leaves_token_active(
    client_b: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """user_b cannot revoke user_a's emergency share token."""
    seeded = await _seed_emergency(db, user_a)
    resp = await client_b.delete(f"/v1/users/me/emergency-profile/tokens/{seeded['token_id']}")
    assert resp.status_code == 404

    async with AsyncSessionLocal() as verify_db:
        token = (
            await verify_db.execute(select(EmergencyShareToken).where(EmergencyShareToken.id == seeded["token_id"]))
        ).scalar_one()
        assert token.revoked_at is None


@pytest.mark.asyncio
async def test_sos_rejects_other_users_card_url_and_uses_only_callers_contacts(
    client_b: AsyncClient,
    user_a: User,
    user_b: User,
    db: AsyncSession,
    monkeypatch: pytest.MonkeyPatch,
):
    """SOS emails only the caller's contacts and strips another user's card_url."""
    _plaintext, digest, alice_card_url = prepare_token_secret()
    db.add_all([
        UserProfile(
            user_id=user_a.id,
            full_name="Alice Owner",
            emergency_contacts=[{"name": "Alice Contact", "email": "alice.contact@example.com"}],
        ),
        EmergencyShareToken(
            id=uuid.uuid4(),
            user_id=user_a.id,
            label="alice-card",
            token_hash=digest,
        ),
        UserProfile(
            user_id=user_b.id,
            full_name="Bob Caller",
            emergency_contacts=[{"name": "Bob Contact", "email": "bob.contact@example.com"}],
        ),
    ])
    await db.commit()

    delivered: list[tuple[list[str], object]] = []

    def record_delivery(recipients, email, **_kwargs) -> dict[str, int]:
        delivered.append(([r.email for r in recipients], email))
        return {"sent": len(recipients), "failed": 0, "maybe_sent": 0}

    monkeypatch.setattr(sos_svc, "is_smtp_configured", lambda: True)
    monkeypatch.setattr(sos_svc, "deliver", record_delivery)

    resp = await client_b.post(
        "/v1/emergency/sos",
        json={
            "trigger": "manual",
            "occurred_at": _NOW.isoformat(),
            "client_event_id": f"sos_{uuid.uuid4().hex[:16]}",
            "card_url": alice_card_url,
        },
    )
    assert resp.status_code == 200
    body = resp.json()["data"]
    assert body["delivery"] == "queued"
    assert body["emailed"] == 1
    assert len(delivered) == 1
    recipient_emails, email = delivered[0]
    assert recipient_emails == ["bob.contact@example.com"]
    assert alice_card_url not in email.text_body
    assert alice_card_url not in email.html_body
