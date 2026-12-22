"""Account purge and audit log filtering against live Postgres."""
from __future__ import annotations

import datetime
import uuid

import pytest
from sqlalchemy import delete, select

from app.adapters.database import SyncSessionLocal
from app.core.config import settings
from app.models import health_goal  # noqa: F401
from app.models.audit import AuditEventTypeEnum, AuditLog
from app.models.core import Meal, MealStatusEnum, User
from app.models.rbac import Role, UserRole
from app.tasks import account_purge


@pytest.fixture
def expired_user():
    """An account past its grace period, with a role grant and a stored meal photo."""
    uid, role_id = uuid.uuid4(), uuid.uuid4()
    past = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=1)
    with SyncSessionLocal() as db:
        db.add(
            User(
                id=uid,
                email=f"purge-{uid.hex[:8]}@example.com",
                username=f"purge_{uid.hex[:8]}",
                display_name="Purge",
                hashed_password="x",
                deleted_at=past,
                purge_at=past,
            )
        )
        db.add(Role(id=role_id, code=f"r_{role_id.hex[:8]}", name="Purge test"))
        db.flush()
        db.add(UserRole(user_id=uid, role_id=role_id))
        db.add(
            Meal(
                user_id=uid,
                name="Pho",
                status=MealStatusEnum.FAILED,
                image_url=f"http://storage.example/{settings.storage_bucket_meals}/{uid}/pho.jpg",
                logged_at=past,
            )
        )
        db.commit()
    yield uid
    with SyncSessionLocal() as db:
        db.execute(delete(UserRole).where(UserRole.user_id == uid))
        db.execute(delete(User).where(User.id == uid))
        db.execute(delete(Role).where(Role.id == role_id))
        db.commit()


def _exists(uid) -> bool:
    with SyncSessionLocal() as db:
        return db.execute(select(User.id).where(User.id == uid)).scalar_one_or_none() is not None


def test_purge_removes_an_account_with_roles_before_its_files(expired_user, monkeypatch):
    deleted = []

    def delete_object(_bucket, key):
        deleted.append((key, _exists(expired_user)))

    monkeypatch.setattr(account_purge, "delete_object", delete_object)
    account_purge.purge_expired_accounts.run()

    assert not _exists(expired_user)
    assert [entry for entry in deleted if str(expired_user) in entry[0]] == [(f"{expired_user}/pho.jpg", False)]


def test_failed_purge_keeps_the_account_and_its_files(expired_user, monkeypatch):
    def fail(_db, _user):
        raise RuntimeError("boom")

    deleted = []
    monkeypatch.setattr(account_purge, "_anonymize_audit_logs", fail)
    monkeypatch.setattr(account_purge, "delete_object", lambda _bucket, key: deleted.append(key))
    result = account_purge.purge_expired_accounts.run()

    assert result["skipped"] >= 1
    assert _exists(expired_user)
    assert deleted == []


def test_audit_logs_can_be_filtered_by_event_type():
    marker = uuid.uuid4().hex
    wanted = AuditEventTypeEnum.MEDICATION_PLAN_CREATED
    with SyncSessionLocal() as db:
        for event_type in (wanted, AuditEventTypeEnum.MEDICATION_PLAN_UPDATED):
            db.add(AuditLog(user_id=None, event_type=event_type, details={"marker": marker}))
        db.commit()
        rows = db.execute(select(AuditLog).where(AuditLog.event_type.in_([wanted]))).scalars().all()
        found = [row.event_type for row in rows if (row.details or {}).get("marker") == marker]
        db.execute(delete(AuditLog).where(AuditLog.details["marker"].astext == marker))
        db.commit()
    assert found == [wanted]
