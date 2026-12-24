"""Symptoms that need care today: the answer must reach the person, and the alert must be recorded."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from sqlalchemy import delete, select

from app.adapters.database import AsyncSessionLocal, engine
from app.core.config import settings
from app.models import health_goal  # noqa: F401  (registers a relationship target of User)
from app.models.audit import AuditEventTypeEnum, AuditLog
from app.models.core import User, UserProfile
from app.schemas.visit_briefs import SymptomEntryCreateBody, VisitBriefCreateBody
from app.services import visit_briefs

pytestmark = pytest.mark.skipif(not settings.database_url, reason="needs real Postgres")


@pytest_asyncio.fixture
async def patient():
    tag = uuid.uuid4().hex[:8]
    async with AsyncSessionLocal() as db:
        user = User(
            email=f"brief-{tag}@test.local",
            username=f"brief{tag}",
            display_name="Patient",
            hashed_password="x",
            has_password=True,
        )
        user.profile = UserProfile(full_name="Patient")
        db.add(user)
        await db.commit()
        user_id = user.id
        yield db, user_id
    async with AsyncSessionLocal() as cleanup:
        await cleanup.execute(delete(AuditLog).where(AuditLog.user_id == user_id))
        await cleanup.execute(delete(User).where(User.id == user_id))
        await cleanup.commit()
    await engine.dispose()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("text", "category", "alerted"),
    [
        ("Đau ngực và khó thở khi leo cầu thang", "cardio", True),
        ("Chest pain and shortness of breath", "cardio", True),
        ("Da tay hơi khô", "skin", False),
    ],
)
async def test_symptom_is_routed_and_only_urgent_ones_are_recorded(patient, text, category, alerted):
    db, user_id = patient
    brief = await visit_briefs.create_brief(db, user_id=user_id, body=VisitBriefCreateBody(visit_type="gp_routine"))

    _, outcome = await visit_briefs.add_symptom(
        db,
        user_id=user_id,
        brief_id=brief.id,
        body=SymptomEntryCreateBody(concern_text=text, concern_category=category),
    )

    assert (outcome.bucket in {"emergency_now", "urgent_same_day"}) is alerted
    recorded = (await db.execute(select(AuditLog.event_type).where(AuditLog.user_id == user_id))).scalars().all()
    assert (AuditEventTypeEnum.VISIT_BRIEF_TRIAGE_COMPUTED in recorded) is alerted
