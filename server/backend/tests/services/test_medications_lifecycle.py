"""Integration test for the medication-plan lifecycle against the live dev DB.

Covers the create → today doses → pause → cancelled-occurrences → resume →
adherence → log-refill → archive flow with assertions on every state
transition. These tests need a real PostgreSQL connection (the
`reminders` / `reminder_occurrences` materialization is exercised end-to-end
through the existing reminder service).

Run only when a Postgres DB at `settings.database_url` is reachable.
"""
from __future__ import annotations

import datetime
import uuid
from zoneinfo import ZoneInfo

import pytest
import pytest_asyncio
from sqlalchemy import delete, select
from sqlalchemy.orm import selectinload

from app.adapters.database import AsyncSessionLocal, engine
# Force mapper configuration for User.health_goal relationship.
from app.models import health_goal  # noqa: F401
from app.models.core import (
    MedicationPlan,
    Reminder,
    ReminderOccurrence,
    ReminderOccurrenceStatusEnum,
    User,
)
from app.schemas.medications import (
    MedicationPlanCreateBody,
    MedicationPlanUpdateBody,
    MedicationRefillBody,
)
from app.services import medications as med_svc


pytestmark = pytest.mark.asyncio


@pytest_asyncio.fixture
async def temp_user():
    """Create a throwaway user, hand it to the test, then cascade-delete it."""
    async with AsyncSessionLocal() as db:
        u = User(
            email=f"med-{uuid.uuid4().hex[:8]}@local",
            username=f"med_{uuid.uuid4().hex[:8]}",
            display_name="lifecycle",
            hashed_password="x",
        )
        db.add(u)
        await db.commit()
        user_id = u.id
    try:
        yield user_id
    finally:
        async with AsyncSessionLocal() as db:
            await db.execute(delete(User).where(User.id == user_id))
            await db.commit()
        await engine.dispose()


async def _count_pending(db, plan_id) -> int:
    rems = (
        await db.execute(
            select(Reminder.id).where(Reminder.medication_plan_id == plan_id)
        )
    ).scalars().all()
    if not rems:
        return 0
    return int(
        (
            await db.execute(
                select(ReminderOccurrence)
                .where(
                    ReminderOccurrence.reminder_id.in_(rems),
                    ReminderOccurrence.status == ReminderOccurrenceStatusEnum.PENDING.value,
                )
            )
        ).scalars().all().__len__()
    )


async def test_full_plan_lifecycle(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        # Create with two dose times → two child reminders + initial occurrences.
        plan = await med_svc.create_plan(
            db,
            user_id,
            MedicationPlanCreateBody(
                name="Lifecycle Med",
                strength="500 mg",
                form="tablet",
                instructions="Take with food",
                dose_times=["08:00", "20:00"],
                repeat="daily",
                refill_supply_units=14,
            ),
        )
        await db.commit()
        assert plan.dose_count == 2
        assert plan.status == "active"
        assert plan.refill_supply_units == 14

        # Pause flips child reminders + cancels pending occurrences.
        paused = await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()
        assert paused is not None and paused.status == "paused"
        async with AsyncSessionLocal() as fresh:
            pending = await _count_pending(fresh, plan.id)
        assert pending == 0, "pause must bulk-cancel pending occurrences"

        # Resume re-activates and re-materialises.
        resumed = await med_svc.resume_plan(db, user_id, plan.id)
        await db.commit()
        assert resumed is not None and resumed.status == "active"
        async with AsyncSessionLocal() as fresh:
            pending_after_resume = await _count_pending(fresh, plan.id)
        assert pending_after_resume > 0, "resume must restore future dose occurrences"

        # Update schedule (rebuild reminders) — drop to 1 dose/day.
        updated = await med_svc.update_plan(
            db, user_id, plan.id,
            MedicationPlanUpdateBody(dose_times=["09:00"]),
        )
        await db.commit()
        assert updated is not None and updated.dose_count == 1

        # Log refill — supply changes + projection is computed.
        refilled = await med_svc.log_refill(
            db, user_id, plan.id, MedicationRefillBody(supply_units=30),
        )
        await db.commit()
        assert refilled is not None
        assert refilled.refill_supply_units == 30
        assert refilled.next_refill_estimated_at is not None

        # Adherence over 7d should compute (no doses logged → 0%, but the
        # response shape is what we assert here).
        adh = await med_svc.compute_adherence(db, user_id, plan.id, period="7d")
        assert adh is not None
        assert adh.period_days == 7
        assert adh.percent in range(0, 101)

        # Archive — child reminders deactivate, status flips to cancelled.
        ok = await med_svc.archive_plan(db, user_id, plan.id)
        await db.commit()
        assert ok is True
        archived = await med_svc.get_plan(db, user_id, plan.id)
        assert archived is not None and archived.status == "cancelled"


async def test_pause_is_idempotent(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="X", dose_times=["08:00"], repeat="daily"),
        )
        await db.commit()

        first = await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()
        second = await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()
        assert first is not None and first.status == "paused"
        assert second is not None and second.status == "paused"


async def test_pause_metadata_persists_and_resume_clears(temp_user):
    user_id = temp_user
    pause_until = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=3)
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="Procedure Hold", dose_times=["08:00"]),
        )
        await db.commit()

        paused = await med_svc.pause_plan(
            db,
            user_id,
            plan.id,
            pause_until=pause_until,
            pause_reason="  upcoming procedure  ",
            update_pause_metadata=True,
        )
        await db.commit()
        assert paused is not None
        assert paused.status == "paused"
        assert paused.pause_until is not None
        assert paused.pause_reason == "upcoming procedure"

        resumed = await med_svc.resume_plan(db, user_id, plan.id)
        await db.commit()
        assert resumed is not None
        assert resumed.status == "active"
        assert resumed.pause_until is None
        assert resumed.pause_reason is None
        async with AsyncSessionLocal() as fresh:
            assert await _count_pending(fresh, plan.id) > 0


async def test_pause_rejects_past_pause_until(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="Past Hold", dose_times=["08:00"]),
        )
        await db.commit()

        with pytest.raises(ValueError, match="future"):
            await med_svc.pause_plan(
                db,
                user_id,
                plan.id,
                pause_until=datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=1),
                update_pause_metadata=True,
            )


async def test_cross_user_get_returns_none(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="Owned", dose_times=["08:00"]),
        )
        await db.commit()

        # A different user trying to read this plan must miss.
        other = uuid.uuid4()
        assert await med_svc.get_plan(db, other, plan.id) is None
        assert await med_svc.get_plan_detail(db, other, plan.id) is None
        assert (
            await med_svc.compute_adherence(db, other, plan.id, period="7d")
        ) is None
        assert (
            await med_svc.pause_plan(db, other, plan.id)
        ) is None
        assert (
            await med_svc.archive_plan(db, other, plan.id)
        ) is False


async def test_health_report_has_no_adherence_before_the_first_dose_is_due(temp_user):
    from app.services import insights as insight_svc

    first_day = datetime.datetime.now(datetime.timezone.utc).date() + datetime.timedelta(days=2)
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user,
            MedicationPlanCreateBody(name="Not due yet", dose_times=["08:00"], repeat="daily", start_date=first_day),
        )
        doses = (
            await db.execute(
                select(ReminderOccurrence)
                .join(Reminder, Reminder.id == ReminderOccurrence.reminder_id)
                .where(Reminder.medication_plan_id == plan.id)
            )
        ).scalars().all()
        assert doses
        user = (
            await db.execute(select(User).options(selectinload(User.profile)).where(User.id == temp_user))
        ).scalar_one()

        report = await insight_svc.get_health_report(db, user, "7d", include_ai_summary=False)

    medication = next(s for s in report["sections"] if s["category"] == "medication")
    assert medication["data"] == []
    assert medication["alerts"] == []


async def test_marking_dose_done_reflects_in_adherence(temp_user):
    """Review H8 / P1-test-reuse: prove the reuse story.

    A plan-owned `Reminder` fires through the EXISTING reminder occurrence
    pipeline. When the user marks an occurrence done via the reminder
    service (what `POST /v1/reminders/{id}/done` does at the endpoint),
    the medication adherence aggregation must reflect it. This is the
    integration the entire architecture relies on.
    """
    from app.services import reminders as reminder_svc

    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(
                name="Reuse Test",
                dose_times=["08:00"],
                repeat="daily",
            ),
        )
        # Find the child reminder + its initial occurrence(s).
        rem_rows = (
            await db.execute(
                select(Reminder).where(Reminder.medication_plan_id == plan.id)
            )
        ).scalars().all()
        assert len(rem_rows) == 1
        reminder = rem_rows[0]

        # An initial occurrence was materialized at create time.
        occ = (
            await db.execute(
                select(ReminderOccurrence).where(
                    ReminderOccurrence.reminder_id == reminder.id
                )
            )
        ).scalars().first()
        assert occ is not None
        # Force the occurrence into the past so adherence's
        # `scheduled_at < now` window includes it.
        occ.scheduled_at = datetime.datetime.now(
            datetime.timezone.utc
        ) - datetime.timedelta(hours=2)
        await db.flush()
        await db.commit()

    # Mark it done through the SAME service the endpoint uses.
    async with AsyncSessionLocal() as db:
        marked = await reminder_svc.mark_done_occurrence(
            db, user_id, reminder.id, occurrence_id=occ.id,
        )
        assert marked is not None
        assert marked[0].status == ReminderOccurrenceStatusEnum.DONE.value
        await db.commit()

    # Adherence over 7 days must now include exactly one taken dose.
    async with AsyncSessionLocal() as db:
        adh = await med_svc.compute_adherence(
            db, user_id, plan.id, period="7d",
        )
    assert adh is not None
    assert adh.taken == 1, f"expected 1 taken dose, got {adh.taken}"
    assert adh.scheduled >= 1
    assert adh.percent > 0


async def test_schedule_edit_keeps_taken_doses_and_stays_retired_after_resume(temp_user):
    """Changing dose times replaces the reminders but keeps the doses already taken in history and adherence."""
    from app.services import reminders as reminder_svc

    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="Edit Keeps History", dose_times=["08:00"], repeat="daily"),
        )
        old_reminder = (
            await db.execute(select(Reminder).where(Reminder.medication_plan_id == plan.id))
        ).scalars().one()
        occ = (
            await db.execute(
                select(ReminderOccurrence).where(ReminderOccurrence.reminder_id == old_reminder.id)
            )
        ).scalars().first()
        occ.scheduled_at = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=2)
        await db.commit()

    async with AsyncSessionLocal() as db:
        await reminder_svc.mark_done_occurrence(db, user_id, old_reminder.id, occurrence_id=occ.id)
        await db.commit()

    async with AsyncSessionLocal() as db:
        updated = await med_svc.update_plan(
            db, user_id, plan.id, MedicationPlanUpdateBody(dose_times=["09:00", "21:00"]),
        )
        await db.commit()
    assert updated is not None and updated.dose_count == 2

    async with AsyncSessionLocal() as db:
        detail = await med_svc.get_plan_detail(db, user_id, plan.id)
        adherence = await med_svc.compute_adherence(db, user_id, plan.id, period="7d")
        history = await med_svc.dose_history(
            db, user_id,
            range_from=datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=1),
            range_to=datetime.datetime.now(datetime.timezone.utc),
        )
    assert sorted(dose.time for dose in detail.doses) == ["09:00", "21:00"]
    assert adherence is not None and adherence.taken == 1
    assert [h.occurrence_id for h in history] == [occ.id]

    async with AsyncSessionLocal() as db:
        await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()
    async with AsyncSessionLocal() as db:
        resumed = await med_svc.resume_plan(db, user_id, plan.id)
        await db.commit()
        retired = await db.get(Reminder, old_reminder.id)
    assert resumed is not None and resumed.dose_count == 2
    assert retired is not None and not retired.is_active and retired.done


async def test_schedule_edit_on_a_paused_plan_stays_silent_until_resume(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(name="Paused Edit", dose_times=["08:00"], repeat="daily"),
        )
        await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()

    async with AsyncSessionLocal() as db:
        updated = await med_svc.update_plan(
            db, user_id, plan.id, MedicationPlanUpdateBody(dose_times=["10:00"]),
        )
        await db.commit()
        assert updated is not None and updated.dose_count == 0
        assert await _count_pending(db, plan.id) == 0

    async with AsyncSessionLocal() as db:
        resumed = await med_svc.resume_plan(db, user_id, plan.id)
        await db.commit()
        detail = await med_svc.get_plan_detail(db, user_id, plan.id)
    assert resumed is not None and resumed.dose_count == 1
    assert [dose.time for dose in detail.doses] == ["10:00"]


async def test_pause_does_not_depress_adherence(temp_user):
    """Review M5 — system-cancelled occurrences (from pause) are excluded
    from the adherence denominator. A user pausing for a flu must not see
    their percent drop just because we hid future doses."""
    from app.services import reminders as reminder_svc

    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(
                name="Pause Adherence Test",
                dose_times=["08:00"],
                repeat="daily",
            ),
        )
        # Get the child reminder + pull one occurrence into the past and mark
        # it done so we have a non-zero baseline.
        rems = (
            await db.execute(
                select(Reminder).where(Reminder.medication_plan_id == plan.id)
            )
        ).scalars().all()
        reminder = rems[0]
        first_occ = (
            await db.execute(
                select(ReminderOccurrence).where(
                    ReminderOccurrence.reminder_id == reminder.id
                )
            )
        ).scalars().first()
        first_occ.scheduled_at = datetime.datetime.now(
            datetime.timezone.utc
        ) - datetime.timedelta(hours=2)
        await db.flush()
        await db.commit()

    async with AsyncSessionLocal() as db:
        await reminder_svc.mark_done_occurrence(
            db, user_id, reminder.id, occurrence_id=first_occ.id,
        )
        await db.commit()

    # Sanity check: 100% before pause.
    async with AsyncSessionLocal() as db:
        adh = await med_svc.compute_adherence(db, user_id, plan.id, period="7d")
    assert adh is not None and adh.percent == 100, (
        f"baseline expected 100%, got {adh and adh.percent}%"
    )

    # Pause, then pull one of the cancelled upcoming doses into the adherence
    # window, as if its time had passed while the plan was paused.
    async with AsyncSessionLocal() as db:
        await med_svc.pause_plan(db, user_id, plan.id)
        cancelled = (
            await db.execute(
                select(ReminderOccurrence).where(
                    ReminderOccurrence.reminder_id == reminder.id,
                    ReminderOccurrence.status == ReminderOccurrenceStatusEnum.CANCELLED.value,
                )
            )
        ).scalars().first()
        assert cancelled is not None
        cancelled.scheduled_at = datetime.datetime.now(
            datetime.timezone.utc
        ) - datetime.timedelta(hours=1)
        await db.commit()

    # Adherence still 100% — the cancelled row is excluded from both
    # numerator and denominator, NOT counted as a skip.
    async with AsyncSessionLocal() as db:
        adh_after = await med_svc.compute_adherence(
            db, user_id, plan.id, period="7d",
        )
    assert adh_after is not None
    assert adh_after.percent == 100, (
        f"pause must not depress adherence (M5 fix), got {adh_after.percent}%"
    )
    assert adh_after.skipped == 0, (
        f"cancelled rows must NOT count as skipped, got skipped={adh_after.skipped}"
    )


async def test_pause_then_materialize_produces_no_new_occurrences(temp_user):
    """Review H5 / P1: pausing a plan must stop the materializer from
    creating fresh occurrences for its child reminders. This guards the
    pause story even if `fire_due_occurrences` were to misbehave.
    """
    from app.services import reminders as reminder_svc

    user_id = temp_user
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, user_id,
            MedicationPlanCreateBody(
                name="Pause Materialize Test",
                dose_times=["08:00"],
                repeat="daily",
            ),
        )
        await db.commit()

    # Pause the plan — `is_active` flips to False on each child reminder.
    async with AsyncSessionLocal() as db:
        await med_svc.pause_plan(db, user_id, plan.id)
        await db.commit()

    # Re-running `materialize_for_reminder` for a paused reminder must be
    # a no-op (returns 0). This is the contract the daily beat relies on.
    async with AsyncSessionLocal() as db:
        rems = (
            await db.execute(
                select(Reminder).where(Reminder.medication_plan_id == plan.id)
            )
        ).scalars().all()
        for r in rems:
            inserted = await reminder_svc.materialize_for_reminder(db, r)
            assert inserted == 0, (
                f"materializer must not insert occurrences for paused plans, "
                f"got {inserted}"
            )


async def test_import_idempotent_and_skips_missing_name(temp_user):
    user_id = temp_user
    async with AsyncSessionLocal() as db:
        # Build an appointment with one valid + one invalid medicine.
        from app.models.core import Appointment, AppointmentStatusEnum
        appt = Appointment(
            user_id=user_id,
            appointment_date=datetime.datetime.now(datetime.timezone.utc),
            doctor_name="Dr. Import",
            specialty="X",
            clinic="Y",
            status=AppointmentStatusEnum.COMPLETED,
            prescription={
                "id": "rx",
                "doctor": "Dr. Import",
                "clinic": "Y",
                "diagnosis": "Z",
                "medicines": [
                    {
                        "name": "Metformin",
                        "dosage": "500 mg",
                        "frequency": "twice a day",
                        "duration": "30 days",
                    },
                    {"name": "", "dosage": "", "frequency": "", "duration": ""},
                ],
            },
        )
        db.add(appt)
        await db.commit()

        from app.schemas.medications import MedicationImportBody
        first = await med_svc.import_from_appointment(
            db, user_id, appt.id, MedicationImportBody()
        )
        await db.commit()
        assert first is not None
        assert len(first.created) == 1
        assert any(s.reason == "missing name" for s in first.skipped)

        # Re-run — must be idempotent.
        second = await med_svc.import_from_appointment(
            db, user_id, appt.id, MedicationImportBody()
        )
        await db.commit()
        assert second is not None
        assert len(second.created) == 0
        assert any(s.reason == "already imported" for s in second.skipped)


def _local_now() -> datetime.datetime:
    return datetime.datetime.now(ZoneInfo("Asia/Ho_Chi_Minh"))


async def _occurrences(db, plan_id) -> list[tuple[ReminderOccurrence, Reminder]]:
    rows = await db.execute(
        select(ReminderOccurrence, Reminder)
        .join(Reminder, Reminder.id == ReminderOccurrence.reminder_id)
        .where(Reminder.medication_plan_id == plan_id)
        .order_by(ReminderOccurrence.scheduled_at)
    )
    return [(occ, rem) for occ, rem in rows.all()]


async def _add_occurrence(db, reminder_id, scheduled_at, status) -> uuid.UUID:
    occ = ReminderOccurrence(reminder_id=reminder_id, scheduled_at=scheduled_at, status=status.value)
    db.add(occ)
    await db.flush()
    return occ.id


async def _plan_with_past_dose(db, user_id, status):
    """A daily plan at 00:00 and 23:59 whose 00:00 dose of today has [status]. Returns (plan, occurrence id)."""
    plan = await med_svc.create_plan(
        db, user_id, MedicationPlanCreateBody(name="Edit", dose_times=["00:00", "23:59"], repeat="daily"),
    )
    midnight = next(d for d in (await med_svc.get_plan_detail(db, user_id, plan.id)).doses if d.time == "00:00")
    slot = _local_now().replace(hour=0, minute=0, second=0, microsecond=0)
    occ_id = await _add_occurrence(db, midnight.reminder_id, slot, status)
    await db.commit()
    return plan, occ_id


async def test_new_plan_does_not_start_with_a_dose_that_already_passed(temp_user):
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user, MedicationPlanCreateBody(name="Evening", dose_times=["00:00"], repeat="daily"),
        )
        await db.commit()
        now = datetime.datetime.now(datetime.timezone.utc)
        occurrences = await _occurrences(db, plan.id)
        adherence = await med_svc.compute_adherence(db, temp_user, plan.id, period="7d")
    assert occurrences and all(occ.scheduled_at >= now for occ, _ in occurrences)
    assert adherence.missed == 0


async def test_editing_another_time_twice_does_not_reopen_a_taken_dose(temp_user):
    async with AsyncSessionLocal() as db:
        plan, taken_id = await _plan_with_past_dose(db, temp_user, ReminderOccurrenceStatusEnum.DONE)
        for evening in ("23:58", "23:57"):
            await med_svc.update_plan(
                db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["00:00", evening]),
            )
            await db.commit()
        doses = await med_svc.today_doses(db, temp_user)
        adherence = await med_svc.compute_adherence(db, temp_user, plan.id, period="7d")

    midnight = _local_now().replace(hour=0, minute=0, second=0, microsecond=0)
    assert [(d.occurrence_id, d.status) for d in doses if d.scheduled_at == midnight] == [(taken_id, "done")]
    assert all(d.status != "cancelled" for d in doses)
    assert (adherence.taken, adherence.missed) == (1, 0)


async def test_changing_the_repeat_does_not_reopen_a_dose_taken_early(temp_user):
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user, MedicationPlanCreateBody(name="Early", dose_times=["23:59"], repeat="daily"),
        )
        early, _ = (await _occurrences(db, plan.id))[0]
        early.status = ReminderOccurrenceStatusEnum.DONE.value
        await db.commit()
        await med_svc.update_plan(
            db, temp_user, plan.id, MedicationPlanUpdateBody(repeat="weekly", weekday_mask=127),
        )
        await db.commit()
        same_slot = [occ for occ, _ in await _occurrences(db, plan.id) if occ.scheduled_at == early.scheduled_at]
    assert [occ.id for occ in same_slot] == [early.id]


@pytest.mark.parametrize("action", ["drop_time", "keep_time", "pause", "archive"])
@pytest.mark.parametrize(
    "status",
    [
        ReminderOccurrenceStatusEnum.PENDING,
        ReminderOccurrenceStatusEnum.SNOOZED,
        ReminderOccurrenceStatusEnum.FIRED,
    ],
)
async def test_overdue_dose_stays_in_history(temp_user, action, status):
    async with AsyncSessionLocal() as db:
        plan, overdue_id = await _plan_with_past_dose(db, temp_user, status)
        if action == "drop_time":
            await med_svc.update_plan(db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["23:58"]))
        elif action == "keep_time":
            await med_svc.update_plan(
                db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["00:00", "23:58"]),
            )
        elif action == "pause":
            await med_svc.pause_plan(db, temp_user, plan.id)
        else:
            await med_svc.archive_plan(db, temp_user, plan.id)
        await db.commit()
        adherence = await med_svc.compute_adherence(db, temp_user, plan.id, period="7d")
        overdue = next(occ for occ, _ in await _occurrences(db, plan.id) if occ.id == overdue_id)

    if action == "keep_time":
        # The reminder was not touched, so its open dose can still be taken.
        assert overdue.status == status.value
        assert adherence.missed + adherence.snoozed_pending == 1
    else:
        expected = "fired" if status == ReminderOccurrenceStatusEnum.FIRED else "missed"
        assert overdue.status == expected
        assert adherence.missed == 1


async def test_resume_does_not_reopen_overdue_or_snoozed_doses(temp_user):
    """After a pause and resume, nothing already due is open again, so the firing job cannot ring for it."""
    async with AsyncSessionLocal() as db:
        plan, overdue_id = await _plan_with_past_dose(db, temp_user, ReminderOccurrenceStatusEnum.PENDING)
        now = datetime.datetime.now(datetime.timezone.utc)
        evening = next(
            d for d in (await med_svc.get_plan_detail(db, temp_user, plan.id)).doses if d.time == "23:59"
        )
        snoozed_id = await _add_occurrence(
            db, evening.reminder_id, now + datetime.timedelta(minutes=10), ReminderOccurrenceStatusEnum.SNOOZED,
        )
        await db.commit()
        await med_svc.pause_plan(db, temp_user, plan.id)
        await db.commit()
        await med_svc.resume_plan(db, temp_user, plan.id)
        await db.commit()
        occurrences = await _occurrences(db, plan.id)

    by_id = {occ.id: occ.status for occ, _ in occurrences}
    assert by_id[overdue_id] == by_id[snoozed_id] == "missed"
    open_doses = [occ for occ, _ in occurrences if occ.status in ("pending", "snoozed")]
    assert open_doses and all(occ.scheduled_at >= now for occ in open_doses)


async def test_name_instructions_and_end_date_reach_the_kept_reminders(temp_user):
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user, MedicationPlanCreateBody(name="Old", dose_times=["23:59"], repeat="daily"),
        )
        await db.commit()
        before = (await med_svc.get_plan_detail(db, temp_user, plan.id)).doses[0].reminder_id
        today = _local_now().date()

        for days in (2, 4):
            end_date = today + datetime.timedelta(days=days)
            await med_svc.update_plan(
                db, temp_user, plan.id,
                MedicationPlanUpdateBody(name="New", instructions="After food", end_date=end_date),
            )
            await db.commit()
            occurrences = await _occurrences(db, plan.id)
            local_days = [occ.scheduled_at.astimezone(_local_now().tzinfo).date() for occ, _ in occurrences]
            # Shortening drops the later doses; extending brings them back.
            assert max(local_days) == end_date
            assert len(local_days) == len(set(local_days))

    reminder = occurrences[0][1]
    assert (reminder.id, reminder.title, reminder.note) == (before, "New", "After food")


async def test_an_explicit_null_clears_the_end_date_and_a_missing_field_keeps_it(temp_user):
    """Clearing the end date must bring the later doses back; otherwise reminders stop on the old last day."""
    today = _local_now().date()
    last_day = today + datetime.timedelta(days=2)
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db,
            temp_user,
            MedicationPlanCreateBody(
                name="Course", strength="500mg", dose_times=["23:59"], repeat="daily", end_date=last_day,
            ),
        )
        await db.commit()

        kept = await med_svc.update_plan(db, temp_user, plan.id, MedicationPlanUpdateBody(name="Renamed"))
        await db.commit()
        assert (kept.end_date, kept.strength) == (last_day, "500mg")

        cleared = await med_svc.update_plan(
            db, temp_user, plan.id, MedicationPlanUpdateBody(name=None, strength=None, end_date=None),
        )
        await db.commit()
        assert (cleared.name, cleared.strength, cleared.end_date) == ("Renamed", None, None)
        days = [occ.scheduled_at.astimezone(_local_now().tzinfo).date() for occ, _ in await _occurrences(db, plan.id)]
    assert max(days) > last_day


async def _slots_by_time(db, plan_id) -> dict[str, list[datetime.date]]:
    """Local dates of the open doses, keyed by dose time."""
    slots: dict[str, list[datetime.date]] = {}
    for occ, rem in await _occurrences(db, plan_id):
        if occ.status == ReminderOccurrenceStatusEnum.PENDING.value:
            local = occ.scheduled_at.astimezone(ZoneInfo("Asia/Ho_Chi_Minh"))
            slots.setdefault(rem.remind_time[:5], []).append(local.date())
    return slots


@pytest.mark.parametrize("status", [ReminderOccurrenceStatusEnum.DONE, ReminderOccurrenceStatusEnum.SKIPPED])
@pytest.mark.parametrize("repeat", ["daily", "monthly"])
async def test_moving_a_settled_dose_starts_the_new_time_tomorrow(temp_user, status, repeat):
    from app.services import reminders as reminder_svc

    today = _local_now().date()
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user, MedicationPlanCreateBody(name="Move", dose_times=["00:00"], repeat=repeat),
        )
        rem = (await db.execute(select(Reminder).where(Reminder.medication_plan_id == plan.id))).scalars().one()
        slot = _local_now().replace(hour=0, minute=0, second=0, microsecond=0)
        await _add_occurrence(db, rem.id, slot, status)
        await db.commit()

        # Moving it again, renaming the plan, and pausing must not bring today's dose back.
        for body in ({"dose_times": ["23:58"]}, {"dose_times": ["23:59"]}, {"name": "Renamed"}):
            await med_svc.update_plan(db, temp_user, plan.id, MedicationPlanUpdateBody(**body))
            await db.commit()
        await med_svc.pause_plan(db, temp_user, plan.id)
        await med_svc.resume_plan(db, temp_user, plan.id)
        await db.commit()
        active = (
            await db.execute(
                select(Reminder).where(Reminder.medication_plan_id == plan.id, Reminder.is_active.is_(True))
            )
        ).scalars().one()
        await reminder_svc.materialize_for_reminder(db, active)
        await db.commit()
        slots = (await _slots_by_time(db, plan.id)).get("23:59", [])
        doses = await med_svc.today_doses(db, temp_user)

    assert [d.status for d in doses] == [status.value]
    assert today not in slots
    if repeat == "daily":
        assert slots[0] == today + datetime.timedelta(days=1)


async def test_a_time_added_on_top_of_a_settled_dose_starts_today(temp_user):
    today = _local_now().date()
    async with AsyncSessionLocal() as db:
        plan, _ = await _plan_with_past_dose(db, temp_user, ReminderOccurrenceStatusEnum.DONE)
        # 00:00 moves to 23:57; 23:58 is a new time; 23:59 stays.
        await med_svc.update_plan(
            db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["23:57", "23:58", "23:59"]),
        )
        await db.commit()
        slots = await _slots_by_time(db, plan.id)
    assert today not in slots["23:57"]
    assert today in slots["23:58"]
    assert today in slots["23:59"]


async def test_adding_a_time_next_to_a_kept_settled_dose_starts_today(temp_user):
    async with AsyncSessionLocal() as db:
        plan, _ = await _plan_with_past_dose(db, temp_user, ReminderOccurrenceStatusEnum.DONE)
        await med_svc.update_plan(
            db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["00:00", "23:58", "23:59"]),
        )
        await db.commit()
        slots = await _slots_by_time(db, plan.id)
    assert _local_now().date() in slots["23:58"]


async def test_moving_an_untouched_dose_still_reminds_today(temp_user):
    async with AsyncSessionLocal() as db:
        plan = await med_svc.create_plan(
            db, temp_user, MedicationPlanCreateBody(name="Later", dose_times=["23:58"], repeat="daily"),
        )
        await med_svc.update_plan(db, temp_user, plan.id, MedicationPlanUpdateBody(dose_times=["23:59"]))
        await db.commit()
        slots = await _slots_by_time(db, plan.id)
    assert _local_now().date() in slots["23:59"]
