"""Notification switches and language, from the saved choice to the row a beat task writes."""
from __future__ import annotations

import asyncio
import datetime
import uuid

import pytest
import pytest_asyncio
from sqlalchemy import delete, select

from app.adapters.database import AsyncSessionLocal, engine
from app.models import health_goal  # noqa: F401  (registers a relationship target of User)
from app.models.core import (
    Notification,
    Reminder,
    ReminderOccurrence,
    ReminderTypeEnum,
    User,
    UserPreference,
)
from app.services import notifications as notif_svc
from app.services.notification_text import _TEXT, notification_text, notification_titles, recipient_locale
from app.tasks.reminders import fire_due_occurrences

needs_db = pytest.mark.skipif(
    not __import__("app.core.config", fromlist=["settings"]).settings.database_url,
    reason="needs real Postgres",
)


def test_every_text_exists_in_both_languages_with_the_same_values():
    import string

    def fields(text: str) -> set[str]:
        return {name for _, name, _, _ in string.Formatter().parse(text) if name}

    for key, by_locale in _TEXT.items():
        assert set(by_locale) == {"en", "vi"}, key
        assert fields(by_locale["en"][1]) == fields(by_locale["vi"][1]), key


def test_an_unknown_language_reads_the_default_one():
    assert notification_text("refill_due", None, plan="Paracetamol", days=3) == {
        "title": "Sắp hết thuốc",
        "body": "Paracetamol: còn đủ dùng khoảng 3 ngày.",
    }
    assert notification_titles("review_due") == ["Review due soon", "Sắp đến hạn tái khám"]


@pytest_asyncio.fixture
async def user_id():
    tag = uuid.uuid4().hex[:8]
    async with AsyncSessionLocal() as db:
        user = User(
            email=f"notif-{tag}@test.local",
            username=f"notif{tag}",
            display_name="Reader",
            hashed_password="x",
            has_password=True,
        )
        db.add(user)
        await db.commit()
        created = user.id
    yield created
    async with AsyncSessionLocal() as db:
        await db.execute(delete(User).where(User.id == created))
        await db.commit()
    await engine.dispose()


async def _save(user_id: uuid.UUID, patch: dict) -> None:
    async with AsyncSessionLocal() as db:
        await notif_svc.update_preferences(db, user_id, patch)
        await db.commit()


@needs_db
async def test_a_switch_stays_off_and_leaves_the_other_choices_alone(user_id):
    async with AsyncSessionLocal() as db:
        db.add(UserPreference(user_id=user_id, appearance={"background": "soft"}))
        await db.commit()

    await _save(user_id, {"categories": {"med": False}})
    await _save(user_id, {"categories": {"activity": False}})

    async with AsyncSessionLocal() as db:
        categories = (await notif_svc.get_preferences(db, user_id))["categories"]
        appearance = (
            await db.execute(select(UserPreference.appearance).where(UserPreference.user_id == user_id))
        ).scalar_one()
    assert categories == {"med": False, "appt": True, "vitals": True, "activity": False, "goal": True}
    assert appearance["background"] == "soft"


@needs_db
async def test_the_first_choice_of_a_user_without_preferences_is_saved(user_id):
    await _save(user_id, {"categories": {"appt": False}})
    async with AsyncSessionLocal() as db:
        assert (await notif_svc.get_preferences(db, user_id))["categories"]["appt"] is False


@needs_db
async def test_due_reminders_respect_the_switches_and_the_language(user_id):
    due = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=1)
    async with AsyncSessionLocal() as db:
        db.add(UserPreference(user_id=user_id, locale="vi"))
        for kind, title in ((ReminderTypeEnum.MEDICINE, "Vitamin C"), (ReminderTypeEnum.EXERCISE, "Đi bộ")):
            reminder = Reminder(user_id=user_id, type=kind, title=title, remind_time="08:00")
            db.add(reminder)
            await db.flush()
            db.add(ReminderOccurrence(reminder_id=reminder.id, scheduled_at=due))
        await db.commit()
    await _save(user_id, {"categories": {"activity": False}})

    await asyncio.to_thread(fire_due_occurrences)

    async with AsyncSessionLocal() as db:
        sent = (await db.execute(select(Notification).where(Notification.user_id == user_id))).scalars().all()
        statuses = (
            await db.execute(
                select(ReminderOccurrence.status).join(Reminder).where(Reminder.user_id == user_id)
            )
        ).scalars().all()
        assert await recipient_locale(db, user_id) == "vi"
    assert [(row.title, row.body) for row in sent] == [("Vitamin C", "Đến giờ: Vitamin C")]
    # The muted reminder is still due in the list, it only stays silent.
    assert statuses == ["fired", "fired"]
