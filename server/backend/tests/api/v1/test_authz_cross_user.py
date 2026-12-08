"""Cross-user IDOR tests — REST endpoints.

Asserts that user_b cannot read, update, or delete resources owned by user_a.
Parametrized from the rows of ``tests/fixtures/idor-audit-matrix.md`` that have
a path-ID parameter. The matrix checks run without a database; the request
tests need a real Postgres and use real access tokens so the two clients are
two different users end to end.
"""
from __future__ import annotations

import datetime
import re
import uuid

import pytest
import pytest_asyncio
from fastapi.routing import APIRoute
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import AsyncSessionLocal, engine
from app.adapters.redis_client import get_redis
from app.core.config import settings
from app.core.security import create_access_token
from app.main import app
from app.models.core import (
    Appointment,
    AppointmentStatusEnum,
    HealthMetric,
    Meal,
    MealStatusEnum,
    MetricTypeEnum,
    Notification,
    NotificationKindEnum,
    Reminder,
    ReminderRepeatEnum,
    ReminderTypeEnum,
    User,
    WearableSourceEnum,
)
from app.models.social import Friendship
from tests._helpers.matrix_loader import REST_MATRIX_PATH, RestMatrixRow, load_rest_matrix

needs_pg = pytest.mark.skipif(not settings.database_url, reason="needs real Postgres")

_NOW = datetime.datetime.now(datetime.timezone.utc)
_CLEANUP_KEY = "authz_cleanup_user_ids"


# ── Test doubles and fixtures ─────────────────────────────────────────────────

class _PermissiveRedis:
    """Redis stand-in for the auth path: no revoked tokens, no rate-limit hits."""

    async def exists(self, *_keys) -> int:
        return 0

    async def eval(self, *_args) -> int:
        return 1

    def __getattr__(self, _name):
        async def _noop(*_args, **_kwargs):
            return None

        return _noop


async def _create_user(db: AsyncSession, label: str) -> User:
    tag = uuid.uuid4().hex[:10]
    user = User(
        email=f"authz-{label}-{tag}@test.local",
        username=f"az{label}{tag}",
        display_name=f"Authz {label} {tag}",
        hashed_password="x",
        has_password=True,
    )
    db.add(user)
    await db.flush()
    db.info[_CLEANUP_KEY].append(user.id)
    return user


@pytest_asyncio.fixture
async def db():
    created: list[uuid.UUID] = []
    async with AsyncSessionLocal() as session:
        session.info[_CLEANUP_KEY] = created
        yield session
    if created:
        async with AsyncSessionLocal() as cleanup:
            await cleanup.execute(delete(User).where(User.id.in_(created)))
            await cleanup.commit()
    await engine.dispose()


@pytest_asyncio.fixture
async def user_a(db: AsyncSession) -> User:
    user = await _create_user(db, "a")
    await db.commit()
    return user


@pytest_asyncio.fixture
async def user_b(db: AsyncSession) -> User:
    user = await _create_user(db, "b")
    await db.commit()
    return user


@pytest.fixture
def api_redis():
    app.dependency_overrides[get_redis] = lambda: _PermissiveRedis()
    yield
    app.dependency_overrides.pop(get_redis, None)


def _client_for(user: User) -> AsyncClient:
    token = create_access_token(user.id)
    transport = ASGITransport(app=app)
    return AsyncClient(
        transport=transport,
        base_url="http://test",
        headers={"Authorization": f"Bearer {token}"},
    )


@pytest_asyncio.fixture
async def client_a(api_redis, user_a: User):
    async with _client_for(user_a) as c:
        yield c


@pytest_asyncio.fixture
async def client_b(api_redis, user_b: User):
    async with _client_for(user_b) as c:
        yield c


# ── Resource seeders ──────────────────────────────────────────────────────────

async def _seed_appointment(db: AsyncSession, owner: User) -> uuid.UUID:
    row = Appointment(
        id=uuid.uuid4(),
        user_id=owner.id,
        appointment_date=_NOW + datetime.timedelta(days=7),
        doctor_name="Dr. Test",
        status=AppointmentStatusEnum.UPCOMING,
    )
    db.add(row)
    await db.flush()
    return row.id


async def _seed_reminder(db: AsyncSession, owner: User) -> uuid.UUID:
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
    await db.flush()
    return row.id


async def _seed_meal(db: AsyncSession, owner: User) -> uuid.UUID:
    row = Meal(
        id=uuid.uuid4(),
        user_id=owner.id,
        name="Test Meal",
        status=MealStatusEnum.ANALYZED,
        logged_at=_NOW,
    )
    db.add(row)
    await db.flush()
    return row.id


async def _seed_health_metric(db: AsyncSession, owner: User) -> uuid.UUID:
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
    await db.flush()
    return row.id


async def _seed_notification(db: AsyncSession, owner: User) -> uuid.UUID:
    row = Notification(
        id=uuid.uuid4(),
        user_id=owner.id,
        title="Test Notif",
        body="body",
        kind=NotificationKindEnum.INFO.value,
        is_read=False,
    )
    db.add(row)
    await db.flush()
    return row.id


async def _seed_friend_request(db: AsyncSession, owner: User) -> uuid.UUID:
    """A request between the owner and a third user; the owner is the addressee
    for accept/decline and nobody but its sender may cancel it."""
    sender = await _create_user(db, "c")
    row = Friendship(requester_id=sender.id, addressee_id=owner.id, status="pending")
    db.add(row)
    await db.flush()
    return row.id


async def _seed_friend(db: AsyncSession, owner: User) -> uuid.UUID:
    """An accepted friend of the owner; the path id is that friend's user id."""
    friend = await _create_user(db, "f")
    db.add(Friendship(requester_id=owner.id, addressee_id=friend.id, status="accepted"))
    await db.flush()
    return friend.id


# Map module names to seeder functions
_SEEDERS = {
    "appointments": _seed_appointment,
    "reminders": _seed_reminder,
    "meals": _seed_meal,
    "health_metrics": _seed_health_metric,
    "notifications": _seed_notification,
    "friends": _seed_friend_request,
}

# Rows whose path id is not the module's default resource.
_PATH_SEEDERS = {
    "/friends/{user_id}": _seed_friend,
}

# Smallest valid body per route, so a cross-user call fails on ownership and
# not on request validation.
_BODIES = {
    ("PATCH", "/appointments/{appointment_id}/status"): {"status": "cancelled"},
    ("PATCH", "/reminders/{reminder_id}"): {"done": True},
    ("POST", "/reminders/{reminder_id}/snooze"): {"minutes": 10},
}


def _seeder_for(row: RestMatrixRow):
    return _PATH_SEEDERS.get(row.path) or _SEEDERS.get(row.module)


async def _seed_resource(row: RestMatrixRow, db: AsyncSession, owner: User) -> uuid.UUID:
    resource_id = await _seeder_for(row)(db, owner)
    # The API under test opens its own session, so the row must be committed.
    await db.commit()
    return resource_id


def _body_for(row: RestMatrixRow) -> dict | None:
    if row.method in ("GET", "DELETE"):
        return None
    return _BODIES.get((row.method, row.path), {})


# ── Build path with resource ID ───────────────────────────────────────────────

def _build_path(path_template: str, resource_id: uuid.UUID) -> str:
    """Replace the first {xxx_id} placeholder in the path."""
    return re.sub(r"\{[^}]+\}", str(resource_id), path_template, count=1)


# ── Collect matrix rows that need cross-user testing ─────────────────────────

def _idor_candidates() -> list[RestMatrixRow]:
    rows = []
    for row in load_rest_matrix():
        if row.is_public:
            continue
        if not row.has_path_id:
            continue
        if _seeder_for(row) is None:
            continue
        rows.append(row)
    return rows


_MATRIX_ROWS = _idor_candidates()
_ROW_ID = lambda r: f"{r.module}:{r.method}:{r.path}"  # noqa: E731


# ── Matrix integrity (no database) ───────────────────────────────────────────

_ENDPOINT_MODULES = {
    "app.api.v1.endpoints.appointments",
    "app.api.v1.endpoints.reminders",
    "app.api.v1.endpoints.meals",
    "app.api.v1.endpoints.health_metrics",
    "app.api.v1.endpoints.notifications",
    "app.api.v1.endpoints.friends",
    "app.api.v1.endpoints.emergency_sos",
}


def test_matrix_is_committed_and_parsed():
    assert REST_MATRIX_PATH.is_file()
    assert len(_MATRIX_ROWS) >= 20


def test_matrix_lists_every_resource_route_of_audited_modules():
    """A new route with a path id in an audited module must get a matrix row."""
    listed = {(r.method, r.path) for r in load_rest_matrix()}
    missing = []
    for route in app.routes:
        if not isinstance(route, APIRoute) or route.endpoint.__module__ not in _ENDPOINT_MODULES:
            continue
        path = route.path.removeprefix("/v1")
        if "{" not in path:
            continue
        for method in route.methods - {"HEAD", "OPTIONS"}:
            if (method, path) not in listed:
                missing.append(f"{method} {path}")
    assert missing == []


def test_matrix_covers_friend_and_sos_routes():
    tested = {(r.method, r.path) for r in _MATRIX_ROWS}
    assert {
        ("POST", "/friends/requests/{request_id}/accept"),
        ("POST", "/friends/requests/{request_id}/decline"),
        ("DELETE", "/friends/requests/{request_id}"),
        ("DELETE", "/friends/{user_id}"),
    } <= tested
    sos = [r for r in load_rest_matrix() if r.path == "/emergency/sos"]
    assert len(sos) == 1 and sos[0].is_public  # acts on the caller only, no resource id


# ── Cross-user denial test ────────────────────────────────────────────────────

@needs_pg
@pytest.mark.asyncio
@pytest.mark.parametrize("row", _MATRIX_ROWS, ids=_ROW_ID)
async def test_rest_cross_user_denied(
    row: RestMatrixRow,
    client_a: AsyncClient,
    client_b: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """user_b must not access a resource owned by user_a."""
    resource_id = await _seed_resource(row, db, user_a)

    path = _build_path(row.path, resource_id)
    resp = await client_b.request(row.method, f"/v1{path}", json=_body_for(row))
    assert resp.status_code in (row.fail_status, 403, 404), (
        f"{row.module} {row.method} {path}: expected {row.fail_status} but got {resp.status_code}"
    )


# ── Positive smoke — owner can access own resource ───────────────────────────

@needs_pg
@pytest.mark.asyncio
@pytest.mark.parametrize("row", _MATRIX_ROWS, ids=_ROW_ID)
async def test_rest_owner_can_read_own_resource(
    row: RestMatrixRow,
    client_a: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """Owner must be able to reach own resource (owner is not denied)."""
    if row.method not in ("GET",):
        pytest.skip("positive smoke only for GET")

    resource_id = await _seed_resource(row, db, user_a)

    path = _build_path(row.path, resource_id)
    resp = await client_a.get(f"/v1{path}")
    assert resp.status_code in (200, 201), (
        f"owner got {resp.status_code} on {path}: {resp.text}"
    )


# ── security_logs: SECURITY_ACCESS_DENIED rows must be filtered ──────────────

@needs_pg
@pytest.mark.asyncio
async def test_security_logs_hides_access_denied_events(
    client_b: AsyncClient,
    user_a: User,
    db: AsyncSession,
):
    """After cross-user probes, user_b's /security-logs must not expose SECURITY_ACCESS_DENIED rows."""
    for row in _MATRIX_ROWS:
        if row.method == "GET":
            resource_id = await _seed_resource(row, db, user_a)
            await client_b.get(f"/v1{_build_path(row.path, resource_id)}")

    resp = await client_b.get("/v1/security-logs/")
    assert resp.status_code == 200
    rows = resp.json()["data"]
    denied = [r for r in rows if r.get("event_type") == "security_access_denied"]
    assert denied == [], f"Found {len(denied)} SECURITY_ACCESS_DENIED rows in user_b's log"
