from __future__ import annotations

import datetime
import json
import logging
import math
import statistics
import uuid
from collections import defaultdict

import httpx
from sqlalchemy import and_, exists, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import settings
from app.models.core import (
    HealthMetric,
    Meal,
    MetricTypeEnum,
    Reminder,
    ReminderOccurrence,
    ReminderOccurrenceStatusEnum,
    ReminderTypeEnum,
    User,
)
from app.services.daily_steps import average_daily_steps, steps_by_day
from app.services.local_day import day_start, local_date

_LOGGER = logging.getLogger(__name__)


REPORT_PERIOD_DAYS: dict[str, int] = {
    "7d": 7,
    "30d": 30,
    "90d": 90,
}

TREND_ANALYSIS_METRICS: frozenset[str] = frozenset(
    {
        "heart_rate",
        "steps",
        "sleep",
        "calories",
        "weight",
        "blood_pressure",
        "bmi",
    }
)


def _utc_now() -> datetime.datetime:
    return datetime.datetime.now(datetime.timezone.utc)


def _normalize_period(period: str) -> str:
    return period if period in REPORT_PERIOD_DAYS else "7d"


def _period_days(period: str) -> int:
    return REPORT_PERIOD_DAYS.get(period, 7)


def _first_day(period: str) -> datetime.date:
    return local_date(_utc_now()) - datetime.timedelta(days=_period_days(period) - 1)


def _period_start(period: str) -> datetime.datetime:
    # The window opens at midnight, otherwise the first day keeps only the readings
    # taken later in the day than the current time.
    return day_start(_first_day(period))


def _date_range(period: str) -> list[str]:
    start = _first_day(period)
    return [(start + datetime.timedelta(days=i)).isoformat() for i in range(_period_days(period))]


def _avg(values: list[float]) -> float:
    return float(statistics.mean(values)) if values else 0.0


def _safe_stats(values: list[float], unit: str, *, higher_is_better: bool = True) -> dict:
    # `has_data` / `sample_count` let renderers distinguish "no samples in the
    # period" from a genuine zero reading; the numeric fields stay 0 for
    # backward compatibility with clients that only read `average`.
    if not values:
        return {
            "average": 0,
            "min": 0,
            "max": 0,
            "trend": "stable",
            "change_percent": 0,
            "unit": unit,
            "has_data": False,
            "sample_count": 0,
        }

    avg = _avg(values)
    mn = min(values)
    mx = max(values)
    first = values[0]
    last = values[-1]
    if first == 0:
        change = 0
    else:
        change = round(((last - first) / abs(first)) * 100)

    return {
        "average": round(avg, 2),
        "min": round(mn, 2),
        "max": round(mx, 2),
        "trend": _trend_direction(change, higher_is_better),
        "change_percent": change,
        "unit": unit,
        "has_data": True,
        "sample_count": len(values),
    }


async def _metrics_in_period(
    db: AsyncSession,
    user_id: uuid.UUID,
    period: str,
) -> list[HealthMetric]:
    start = _period_start(period)
    # Exclude Health Connect tombstones (`is_deleted=true`) so risk
    # predictions, reports, and trend analyses don't keep using values
    # the user already removed at the source.
    rows = (
        await db.execute(
            select(HealthMetric)
            .where(
                and_(
                    HealthMetric.user_id == user_id,
                    HealthMetric.recorded_at >= start,
                    HealthMetric.is_deleted.is_(False),
                )
            )
            .order_by(HealthMetric.recorded_at.asc())
        )
    ).scalars().all()
    return list(rows)


async def _meals_in_period(
    db: AsyncSession,
    user_id: uuid.UUID,
    period: str,
) -> list[Meal]:
    start = _period_start(period)
    rows = (
        await db.execute(
            select(Meal)
            .where(
                and_(
                    Meal.user_id == user_id,
                    Meal.logged_at >= start,
                )
            )
            .order_by(Meal.logged_at.asc())
        )
    ).scalars().all()
    return list(rows)


def _daily_metric_series(
    metrics: list[HealthMetric],
    metric_type: MetricTypeEnum,
    period: str,
) -> list[dict]:
    dates = _date_range(period)
    grouped: dict[str, list[float]] = defaultdict(list)
    if metric_type == MetricTypeEnum.STEPS:
        for day, steps in steps_by_day(metrics).items():
            grouped[day.isoformat()].append(steps)
        metrics = []
    for metric in metrics:
        if metric.metric_type == metric_type:
            grouped[local_date(metric.recorded_at).isoformat()].append(float(metric.value))

    result: list[dict] = []
    for date_key in dates:
        values = grouped.get(date_key, [])
        result.append({"date": date_key, "value": round(_avg(values), 2) if values else 0})
    return result


def _comparable(points: list[dict]) -> list[dict]:
    """Points that can be compared with each other, for totals that grow during the day.

    Until today is over its steps or calories are only a part of the day. Compared with
    whole days they look like a collapse, every morning.
    """
    today = local_date(_utc_now()).isoformat()
    readings = [point for point in points if point["value"] > 0]
    return [point for point in readings if point["date"] != today] or readings


def _daily_meal_totals(meals: list[Meal], period: str) -> list[dict]:
    dates = _date_range(period)
    grouped: dict[str, list[dict]] = defaultdict(list)
    for meal in meals:
        if isinstance(meal.nutrition_result, dict):
            grouped[local_date(meal.logged_at).isoformat()].append(meal.nutrition_result)

    result: list[dict] = []
    for date_key in dates:
        items = grouped.get(date_key, [])
        calories = 0.0
        protein = 0.0
        carbs = 0.0
        fat = 0.0
        for item in items:
            calories += float(item.get("calories") or 0)
            protein += float(item.get("protein_g") or 0)
            carbs += float(item.get("carbs_g") or 0)
            fat += float(item.get("fat_g") or 0)
        result.append(
            {
                "date": date_key,
                "calories": round(calories, 2),
                "protein": round(protein, 2),
                "carbs": round(carbs, 2),
                "fat": round(fat, 2),
            }
        )
    return result


def _risk_level(probability: float) -> str:
    if probability >= 0.7:
        return "critical"
    if probability >= 0.5:
        return "high"
    if probability >= 0.25:
        return "moderate"
    return "low"


def _risk_trend(probability: float) -> str:
    if probability >= 0.55:
        return "worsening"
    if probability >= 0.3:
        return "stable"
    return "improving"


def _risk_item(
    *,
    risk_id: str,
    condition: str,
    condition_vi: str,
    condition_code: str,
    icd_code: str,
    probability: float,
    factors: list[dict],
    tips: list[dict],
) -> dict:
    return {
        "id": risk_id,
        "condition": condition,
        "conditionVi": condition_vi,
        "conditionCode": condition_code,
        "probability": round(max(0.0, min(probability, 0.99)), 2),
        "level": _risk_level(probability),
        "trend": _risk_trend(probability),
        "factors": factors,
        "tips": tips,
        "icdCode": icd_code,
    }


async def get_risk_summary(db: AsyncSession, user: User) -> dict:
    metrics = await _metrics_in_period(db, user.id, "30d")

    # `metrics` runs from the oldest to the newest reading, so the newest one stays.
    latest_by_type = {metric.metric_type: float(metric.value) for metric in metrics}

    heart_rate = latest_by_type.get(MetricTypeEnum.HEART_RATE)
    systolic = latest_by_type.get(MetricTypeEnum.BLOOD_PRESSURE_SYSTOLIC)
    diastolic = latest_by_type.get(MetricTypeEnum.BLOOD_PRESSURE_DIASTOLIC)
    steps = average_daily_steps(metrics)
    weight = latest_by_type.get(MetricTypeEnum.WEIGHT_KG)

    bmi = None
    if user.profile and user.profile.height_cm and (weight or user.profile.weight_kg):
        source_weight = weight or user.profile.weight_kg
        bmi = source_weight / ((user.profile.height_cm / 100) ** 2)

    diabetes_prob = 0.15
    if bmi is not None and bmi >= 25:
        diabetes_prob += 0.2
    if steps is not None and steps < 7000:
        diabetes_prob += 0.15

    hypertension_prob = 0.12
    if systolic is not None and systolic >= 130:
        hypertension_prob += 0.28
    if diastolic is not None and diastolic >= 85:
        hypertension_prob += 0.18
    if heart_rate is not None and heart_rate > 95:
        hypertension_prob += 0.1

    obesity_prob = 0.08
    if bmi is not None and bmi >= 27:
        obesity_prob += 0.3
    if steps is not None and steps < 6000:
        obesity_prob += 0.12

    risks = [
        _risk_item(
            risk_id="risk-diabetes",
            condition="Type 2 Diabetes",
            condition_vi="Dai thao duong type 2",
            condition_code="DIABETES_T2",
            icd_code="E11",
            probability=diabetes_prob,
            factors=[
                {
                    "label": "BMI",
                    "impact": "negative" if bmi and bmi >= 25 else "neutral",
                    "detail": f"{round(bmi, 1)}" if bmi is not None else "NO_DATA",
                },
                {
                    "label": "STEPS",
                    "impact": "negative" if steps is not None and steps < 7000 else "positive",
                    "detail": f"{round(steps)}" if steps is not None else "NO_DATA",
                },
            ],
            tips=[
                {
                    "id": "tip-diabetes-activity",
                    "category": "exercise",
                    "title": "tip-diabetes-activity",
                    "description": "tip-diabetes-activity",
                    "priority": "high",
                },
            ],
        ),
        _risk_item(
            risk_id="risk-hypertension",
            condition="Hypertension",
            condition_vi="Tang huyet ap",
            condition_code="HYPERTENSION",
            icd_code="I10",
            probability=hypertension_prob,
            factors=[
                {
                    "label": "SYSTOLIC_BP",
                    "impact": "negative" if systolic is not None and systolic >= 130 else "neutral",
                    "detail": f"{round(systolic)}" if systolic is not None else "NO_DATA",
                },
                {
                    "label": "DIASTOLIC_BP",
                    "impact": "negative" if diastolic is not None and diastolic >= 85 else "neutral",
                    "detail": f"{round(diastolic)}" if diastolic is not None else "NO_DATA",
                },
            ],
            tips=[
                {
                    "id": "tip-hypertension-diet",
                    "category": "diet",
                    "title": "tip-hypertension-diet",
                    "description": "tip-hypertension-diet",
                    "priority": "high",
                },
            ],
        ),
        _risk_item(
            risk_id="risk-obesity",
            condition="Overweight",
            condition_vi="Thua can",
            condition_code="OVERWEIGHT",
            icd_code="E66",
            probability=obesity_prob,
            factors=[
                {
                    "label": "BMI",
                    "impact": "negative" if bmi and bmi >= 25 else "neutral",
                    "detail": f"{round(bmi, 1)}" if bmi is not None else "NO_DATA",
                },
                {
                    "label": "PHYSICAL_ACTIVITY",
                    "impact": "negative" if steps is not None and steps < 6000 else "positive",
                    "detail": f"{round(steps)}" if steps is not None else "NO_DATA",
                },
            ],
            tips=[
                {
                    "id": "tip-obesity-goal",
                    "category": "lifestyle",
                    "title": "tip-obesity-goal",
                    "description": "tip-obesity-goal",
                    "priority": "medium",
                },
            ],
        ),
    ]

    avg_risk = _avg([float(r["probability"]) for r in risks])
    overall_score = max(0, min(100, round((1 - avg_risk) * 100)))

    return {
        "generatedAt": _utc_now().isoformat(),
        "overallScore": overall_score,
        "risks": risks,
        "disclaimer": "RISK_DISCLAIMER",
    }


def _section_status(alerts: list[dict]) -> str:
    if any(alert["severity"] == "critical" for alert in alerts):
        return "critical"
    if alerts:
        return "warning"
    return "normal"


async def _medication_adherence_by_day(
    db: AsyncSession,
    user_id: uuid.UUID,
    period: str,
) -> dict[str, tuple[int, int]]:
    """Return `{date_iso: (taken, scheduled)}` for days that had doses due.

    Only past medicine occurrences inside the report window are counted.
    System-cancelled doses (plan paused/archived) are excluded from both sides
    so they never depress adherence; `pending`/`fired` rows in the past count
    as missed, matching `services.medications.compute_adherence`.
    """
    start = _period_start(period)
    now = _utc_now()
    rows = (
        await db.execute(
            select(ReminderOccurrence.scheduled_at, ReminderOccurrence.status)
            .join(Reminder, Reminder.id == ReminderOccurrence.reminder_id)
            .where(
                Reminder.user_id == user_id,
                Reminder.type == ReminderTypeEnum.MEDICINE,
                ReminderOccurrence.scheduled_at >= start,
                ReminderOccurrence.scheduled_at < now,
                ReminderOccurrence.status != ReminderOccurrenceStatusEnum.CANCELLED.value,
            )
        )
    ).all()
    per_day: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    for scheduled_at, occurrence_status in rows:
        bucket = per_day[local_date(scheduled_at).isoformat()]
        bucket[1] += 1
        if occurrence_status == ReminderOccurrenceStatusEnum.DONE.value:
            bucket[0] += 1
    return {day: (taken, scheduled) for day, (taken, scheduled) in per_day.items()}


async def get_health_report(
    db: AsyncSession,
    user: User,
    period: str,
    *,
    include_ai_summary: bool = True,
) -> dict:
    if period not in REPORT_PERIOD_DAYS:
        period = "7d"

    metrics = await _metrics_in_period(db, user.id, period)
    meals = await _meals_in_period(db, user.id, period)
    adherence_by_day = await _medication_adherence_by_day(db, user.id, period)
    legacy_reminders: list[Reminder] = []
    if not adherence_by_day:
        # Accounts that predate materialized occurrences only have the rule
        # rows; fall back to their archive flag as a coarse single value. A
        # reminder that has doses, none of them due yet, says nothing about adherence.
        legacy_reminders = list(
            (
                await db.execute(
                    select(Reminder).where(
                        Reminder.user_id == user.id,
                        Reminder.type == ReminderTypeEnum.MEDICINE,
                        ~exists().where(ReminderOccurrence.reminder_id == Reminder.id),
                    )
                )
            ).scalars().all()
        )

    heart_rate_points = _daily_metric_series(metrics, MetricTypeEnum.HEART_RATE, period)
    sys_points = _daily_metric_series(metrics, MetricTypeEnum.BLOOD_PRESSURE_SYSTOLIC, period)
    dia_points = _daily_metric_series(metrics, MetricTypeEnum.BLOOD_PRESSURE_DIASTOLIC, period)
    steps_points = _daily_metric_series(metrics, MetricTypeEnum.STEPS, period)
    sleep_points = _daily_metric_series(metrics, MetricTypeEnum.SLEEP_MINUTES, period)
    weight_points = _daily_metric_series(metrics, MetricTypeEnum.WEIGHT_KG, period)
    meal_points = _daily_meal_totals(meals, period)

    vitals_data: list[dict] = []
    for idx in range(len(heart_rate_points)):
        vitals_data.append(
            {
                "date": heart_rate_points[idx]["date"],
                "value": heart_rate_points[idx]["value"],
                "value2": sys_points[idx]["value"],
                "value3": dia_points[idx]["value"],
            }
        )
    vitals_values = [float(item["value"]) for item in vitals_data if item["value"] > 0]
    vitals_alerts: list[dict] = []
    if vitals_values and vitals_values[-1] > 100:
        vitals_alerts.append(
            {
                "id": "alert-vitals-hr",
                "severity": "warning",
                "metric": "HEART_RATE",
                "message": "HEART_RATE_HIGH",
                "alert_code": "HEART_RATE_HIGH",
                "alert_params": {"value": round(vitals_values[-1], 1), "unit": "bpm", "threshold": 100},
                "value": vitals_values[-1],
                "threshold": 100,
                "unit": "bpm",
                "timestamp": _utc_now().isoformat(),
            }
        )

    nutrition_data = [
        {
            "date": item["date"],
            "value": item["calories"],
            "value2": item["protein"],
            "value3": item["carbs"],
        }
        for item in meal_points
    ]
    nutrition_values = [float(item["value"]) for item in nutrition_data if item["value"] > 0]
    comparable_nutrition = [float(item["value"]) for item in _comparable(nutrition_data)]
    nutrition_alerts: list[dict] = []
    if nutrition_values and nutrition_values[-1] > 2300:
        nutrition_alerts.append(
            {
                "id": "alert-nutrition-calories",
                "severity": "warning",
                "metric": "CALORIES",
                "message": "CALORIE_HIGH",
                "alert_code": "CALORIE_HIGH",
                "alert_params": {"value": round(nutrition_values[-1], 1), "unit": "kcal", "threshold": 2300},
                "value": nutrition_values[-1],
                "threshold": 2300,
                "unit": "kcal",
                "timestamp": _utc_now().isoformat(),
            }
        )

    activity_data = [{"date": item["date"], "value": item["value"]} for item in steps_points]
    activity_values = [float(item["value"]) for item in _comparable(activity_data)]
    activity_alerts: list[dict] = []
    if activity_values and activity_values[-1] < 5000:
        activity_alerts.append(
            {
                "id": "alert-activity-steps",
                "severity": "warning",
                "metric": "STEPS",
                "message": "STEPS_LOW",
                "alert_code": "STEPS_LOW",
                "alert_params": {"value": round(activity_values[-1]), "unit": "steps", "threshold": 5000},
                "value": activity_values[-1],
                "threshold": 5000,
                "unit": "steps",
                "timestamp": _utc_now().isoformat(),
            }
        )

    sleep_data = [
        {"date": item["date"], "value": round(item["value"] / 60.0, 2) if item["value"] else 0}
        for item in sleep_points
    ]
    sleep_values = [float(item["value"]) for item in sleep_data if item["value"] > 0]
    sleep_alerts: list[dict] = []
    if sleep_values and sleep_values[-1] < 6:
        sleep_alerts.append(
            {
                "id": "alert-sleep-low",
                "severity": "critical",
                "metric": "SLEEP",
                "message": "SLEEP_LOW",
                "alert_code": "SLEEP_LOW",
                "alert_params": {"value": round(sleep_values[-1], 1), "unit": "hours", "threshold": 6},
                "value": sleep_values[-1],
                "threshold": 6,
                "unit": "hours",
                "timestamp": _utc_now().isoformat(),
            }
        )

    bmi_data: list[dict] = []
    bmi_values: list[float] = []
    profile = user.profile
    height_cm = float(profile.height_cm) if profile and profile.height_cm and profile.height_cm > 0 else None
    if height_cm is not None:
        for item in weight_points:
            value = item["value"]
            if value > 0:
                bmi = value / ((height_cm / 100) ** 2)
                bmi_values.append(float(bmi))
                bmi_data.append(
                    {
                        "date": item["date"],
                        "value": round(bmi, 2),
                        "value2": value,
                    }
                )
    if not bmi_values:
        # Devices that sync BMI directly (no weight rows in the window).
        for item in _daily_metric_series(metrics, MetricTypeEnum.BMI, period):
            if item["value"] > 0:
                bmi_values.append(float(item["value"]))
                bmi_data.append({"date": item["date"], "value": item["value"]})
    if not bmi_values and height_cm is not None and profile and profile.weight_kg and profile.weight_kg > 0:
        # Same fallback as the on-device clinical PDF: profile height + weight.
        weight_kg = float(profile.weight_kg)
        bmi = weight_kg / ((height_cm / 100) ** 2)
        bmi_values.append(float(bmi))
        bmi_data.append(
            {
                "date": local_date(_utc_now()).isoformat(),
                "value": round(bmi, 2),
                "value2": weight_kg,
            }
        )
    bmi_alerts: list[dict] = []
    if bmi_values and bmi_values[-1] >= 25:
        bmi_alerts.append(
            {
                "id": "alert-bmi",
                "severity": "warning",
                "metric": "BMI",
                "message": "BMI_OVERWEIGHT",
                "alert_code": "BMI_OVERWEIGHT",
                "alert_params": {"value": round(bmi_values[-1], 1), "unit": "kg/m2", "threshold": 25},
                "value": bmi_values[-1],
                "threshold": 25,
                "unit": "kg/m2",
                "timestamp": _utc_now().isoformat(),
            }
        )

    # Only days with doses actually due enter the series; padding the other
    # days with 0 would turn a perfect week into ~14% adherence.
    medication_data: list[dict] = []
    medication_values: list[float] = []
    adherence: int | None = None
    if adherence_by_day:
        for date_key in _date_range(period):
            counts = adherence_by_day.get(date_key)
            if counts is None:
                continue
            taken, scheduled = counts
            day_percent = round((taken / scheduled) * 100)
            medication_data.append(
                {"date": date_key, "value": day_percent, "taken": taken, "scheduled": scheduled}
            )
            medication_values.append(float(day_percent))
        total_taken = sum(taken for taken, _ in adherence_by_day.values())
        total_scheduled = sum(scheduled for _, scheduled in adherence_by_day.values())
        if total_scheduled > 0:
            adherence = round((total_taken / total_scheduled) * 100)
    elif legacy_reminders:
        done_count = len([item for item in legacy_reminders if item.done])
        adherence = round((done_count / len(legacy_reminders)) * 100)
        medication_data.append({"date": local_date(_utc_now()).isoformat(), "value": adherence})
        medication_values.append(float(adherence))
    medication_alerts: list[dict] = []
    if adherence is not None:
        if adherence < 80:
            medication_alerts.append(
                {
                    "id": "alert-medication",
                    "severity": "warning",
                    "metric": "MEDICATION",
                    "message": "MEDICATION_ADHERENCE_LOW",
                    "alert_code": "MEDICATION_ADHERENCE_LOW",
                    "alert_params": {"value": adherence, "unit": "%", "threshold": 80},
                    "value": adherence,
                    "threshold": 80,
                    "unit": "%",
                    "timestamp": _utc_now().isoformat(),
                }
            )

    sections = [
        {
            "category": "vitals",
            "section_code": "VITALS",
            "title": "VITALS",
            "summary": "VITALS",
            "status": _section_status(vitals_alerts),
            "data": vitals_data,
            "stats": _safe_stats(vitals_values, "bpm", higher_is_better=False),
            "alerts": vitals_alerts,
        },
        {
            "category": "nutrition",
            "section_code": "NUTRITION",
            "title": "NUTRITION",
            "summary": "NUTRITION",
            "status": _section_status(nutrition_alerts),
            "data": nutrition_data,
            "stats": _safe_stats(comparable_nutrition, "kcal"),
            "alerts": nutrition_alerts,
        },
        {
            "category": "activity",
            "section_code": "ACTIVITY",
            "title": "ACTIVITY",
            "summary": "ACTIVITY",
            "status": _section_status(activity_alerts),
            "data": activity_data,
            "stats": _safe_stats(activity_values, "steps"),
            "alerts": activity_alerts,
        },
        {
            "category": "sleep",
            "section_code": "SLEEP",
            "title": "SLEEP",
            "summary": "SLEEP",
            "status": _section_status(sleep_alerts),
            "data": sleep_data,
            "stats": _safe_stats(sleep_values, "gio"),
            "alerts": sleep_alerts,
        },
        {
            "category": "bmi",
            "section_code": "BMI",
            "title": "BMI",
            "summary": "BMI",
            "status": _section_status(bmi_alerts),
            "data": bmi_data,
            "stats": _safe_stats(bmi_values, "kg/m2", higher_is_better=False),
            "alerts": bmi_alerts,
        },
        {
            "category": "medication",
            "section_code": "MEDICATION",
            "title": "MEDICATION",
            "summary": "MEDICATION",
            "status": _section_status(medication_alerts),
            "data": medication_data,
            "stats": _medication_stats(medication_values, adherence),
            "alerts": medication_alerts,
        },
    ]

    status_rank = {"normal": 0, "warning": 1, "critical": 2}
    report_status = "normal"
    for section in sections:
        if status_rank[section["status"]] > status_rank[report_status]:
            report_status = section["status"]

    all_alerts: list[dict] = []
    for section in sections:
        all_alerts.extend(section["alerts"])

    report = {
        "id": f"report-{period}-{local_date(_utc_now()).isoformat()}",
        "user_id": str(user.id),
        "period": period,
        "generated_at": _utc_now().isoformat(),
        "status": report_status,
        "sections": sections,
        "alerts": all_alerts,
        "ai_summary": None,
    }

    # ── AI summary (best-effort, never blocks the report) ──────────────
    # The PDF worker never renders the summary, so it opts out of the AI call.
    if include_ai_summary:
        report["ai_summary"] = await _get_report_ai_summary(report, user.id)

    return report


def _medication_stats(daily_values: list[float], overall: int | None) -> dict:
    """Stats for the adherence section; `average` is the dose-weighted total."""
    stats = _safe_stats(daily_values, "%")
    if overall is not None and stats["has_data"]:
        stats["average"] = overall
    return stats


async def get_hydration_summary(
    db: AsyncSession,
    user_id: uuid.UUID,
    period: str,
) -> dict:
    """Daily water intake totals (ml) for the report window.

    Returns `{"has_data", "days_logged", "average_ml", "total_ml"}`; the
    average is over logged days only so unlogged days do not read as 0 ml.
    """
    period = _normalize_period(period)
    start = _period_start(period)
    rows = (
        await db.execute(
            select(HealthMetric.recorded_at, HealthMetric.value).where(
                and_(
                    HealthMetric.user_id == user_id,
                    HealthMetric.metric_type == MetricTypeEnum.HYDRATION_ML,
                    HealthMetric.recorded_at >= start,
                    HealthMetric.is_deleted.is_(False),
                )
            )
        )
    ).all()
    per_day: dict[str, float] = defaultdict(float)
    for recorded_at, value in rows:
        if value is None or float(value) <= 0:
            continue
        per_day[local_date(recorded_at).isoformat()] += float(value)
    if not per_day:
        return {"has_data": False, "days_logged": 0, "average_ml": 0, "total_ml": 0}
    total = sum(per_day.values())
    return {
        "has_data": True,
        "days_logged": len(per_day),
        "average_ml": round(total / len(per_day)),
        "total_ml": round(total),
    }


_REPORT_SUMMARY_CACHE_TTL = 3600  # 1 hour


async def _get_report_ai_summary(
    report: dict,
    user_id: uuid.UUID,
    locale: str = "vi",
) -> str | None:
    """Call AI Worker for a report summary. Returns None on any failure."""
    from app.adapters.redis_client import get_redis

    cache_key = f"ai:report_summary:{user_id}:{report['period']}"

    # 1. Check cache
    try:
        redis = await get_redis()
        cached = await redis.get(cache_key)
        if cached:
            return cached.decode() if isinstance(cached, bytes) else str(cached)
    except Exception as exc:  # noqa: BLE001
        _LOGGER.debug("report_summary_cache_read_failed reason=%s", exc)

    # 2. Build slim context for AI (only stats + alerts, not raw timeseries)
    slim_sections = []
    for sec in report.get("sections", []):
        slim_sections.append({
            "category": sec.get("category"),
            "status": sec.get("status"),
            "stats": sec.get("stats"),
            "alerts": [
                {"metric": a.get("metric"), "message": a.get("message"),
                 "value": a.get("value"), "unit": a.get("unit")}
                for a in sec.get("alerts", [])
            ],
        })

    ai_payload = {
        "period": report.get("period"),
        "status": report.get("status"),
        "sections": slim_sections,
    }

    # 3. Call AI Worker
    try:
        url = f"{settings.ai_worker_url.rstrip('/')}/api/ai/report-summary"
        timeout = httpx.Timeout(settings.ai_worker_timeout_seconds)
        async with httpx.AsyncClient(timeout=timeout) as client:
            resp = await client.post(url, json={
                "report_data": ai_payload,
                "locale": locale,
            })
            resp.raise_for_status()
            data = resp.json()

        summary = data.get("summary", "")
        if not summary or not isinstance(summary, str):
            return None

        # 4. Cache
        try:
            redis = await get_redis()
            await redis.setex(cache_key, _REPORT_SUMMARY_CACHE_TTL, summary)
        except Exception as exc:  # noqa: BLE001
            _LOGGER.debug("report_summary_cache_write_failed reason=%s", exc)

        return summary

    except Exception as exc:  # noqa: BLE001
        _LOGGER.warning("report_ai_summary_failed reason=%s", exc)
        return None


def _trend_direction(change_percent: int, higher_is_better: bool) -> str:
    if abs(change_percent) < 3:
        return "stable"
    if higher_is_better:
        return "improving" if change_percent > 0 else "declining"
    return "improving" if change_percent < 0 else "declining"


def _fit_line(values: list[float]) -> tuple[float, float] | None:
    """Least-squares `(slope, intercept)` over the days that have a reading.

    A day without a reading arrives as 0. Fitting those zeros would pull the line
    towards zero and forecast a heart rate nobody has.
    """
    points = [(float(x), y) for x, y in enumerate(values) if y > 0]
    if not points:
        return None
    x_mean = _avg([x for x, _ in points])
    y_mean = _avg([y for _, y in points])
    denominator = sum((x - x_mean) ** 2 for x, _ in points)
    if denominator == 0:
        return 0.0, y_mean
    slope = sum((x - x_mean) * (y - y_mean) for x, y in points) / denominator
    return slope, y_mean - slope * x_mean


def _trend_line(values: list[float]) -> list[float]:
    fit = _fit_line(values)
    if fit is None:
        return []
    slope, intercept = fit
    return [round(max(intercept + slope * x, 0.0), 2) for x in range(len(values))]


def _predict_next(values: list[float], count: int = 7) -> list[float]:
    """The fitted line carried on, kept within the readings of the period.

    One outlier tilts a short series enough to forecast a resting heart rate of 12.
    """
    fit = _fit_line(values)
    if fit is None:
        return []
    slope, intercept = fit
    first = len(values)
    readings = [value for value in values if value > 0]
    low, high = min(readings), max(readings)
    return [round(min(max(intercept + slope * (first + i), low), high), 2) for i in range(count)]


def _find_anomalies(
    data_points: list[dict],
    unit: str,
    higher_is_better: bool = False,
) -> list[dict]:
    """Detect statistical anomalies (≥ 25 % deviation from period baseline).

    For *higher_is_better* metrics (e.g. steps, sleep) only flag downward
    deviations — a day with unusually *many* steps is a success, not an alert.
    For *lower_is_better* metrics (e.g. heart rate, blood pressure) both
    directions are flagged: too high is dangerous, surprisingly low may also
    warrant attention.
    """
    values = [float(point["value"]) for point in data_points if point["value"] > 0]
    if len(values) < 3:
        return []
    baseline = _avg(values)
    if baseline == 0:
        return []

    anomalies: list[dict] = []
    for point in data_points:
        value = float(point["value"])
        if value <= 0:
            continue
        deviation = ((value - baseline) / baseline) * 100
        # For higher_is_better, skip positive spikes (they are good outcomes).
        if higher_is_better and deviation > 0:
            continue
        if abs(deviation) >= 25:
            anomalies.append(
                {
                    "date": point["date"],
                    "value": round(value, 2),
                    "deviation_percent": round(deviation, 2),
                    "severity": "critical" if abs(deviation) >= 40 else "warning",
                    "unit": unit,
                }
            )
    return anomalies


def _build_trend_series_mapping(
    metrics: list[HealthMetric],
    meals: list[Meal],
    user: User,
    period: str,
) -> dict[str, dict]:
    mapping = {
        "heart_rate": {
            "label": "HEART_RATE",
            "unit": "bpm",
            "higher_is_better": False,
            "series": _daily_metric_series(metrics, MetricTypeEnum.HEART_RATE, period),
        },
        "blood_pressure": {
            "label": "SYSTOLIC_BP",
            "unit": "mmHg",
            "higher_is_better": False,
            "series": _daily_metric_series(metrics, MetricTypeEnum.BLOOD_PRESSURE_SYSTOLIC, period),
        },
        "steps": {
            "label": "STEPS",
            "unit": "steps",
            "higher_is_better": True,
            "grows_during_day": True,
            "series": _daily_metric_series(metrics, MetricTypeEnum.STEPS, period),
        },
        "sleep": {
            "label": "SLEEP",
            "unit": "hours",
            "higher_is_better": True,
            "series": [
                {"date": item["date"], "value": round(item["value"] / 60.0, 2)}
                for item in _daily_metric_series(metrics, MetricTypeEnum.SLEEP_MINUTES, period)
            ],
        },
        "bmi": {
            "label": "BMI",
            "unit": "kg/m2",
            "higher_is_better": False,
            "series": [],
        },
        "weight": {
            "label": "WEIGHT",
            "unit": "kg",
            "higher_is_better": False,
            "series": _daily_metric_series(metrics, MetricTypeEnum.WEIGHT_KG, period),
        },
        "calories": {
            "label": "CALORIES",
            "unit": "kcal",
            "higher_is_better": True,
            "grows_during_day": True,
            "series": [
                {"date": item["date"], "value": item["calories"]}
                for item in _daily_meal_totals(meals, period)
            ],
        },
    }

    if user.profile and user.profile.height_cm and user.profile.height_cm > 0:
        weight_series = _daily_metric_series(metrics, MetricTypeEnum.WEIGHT_KG, period)
        mapping["bmi"]["series"] = [
            {
                "date": item["date"],
                "value": round(item["value"] / ((user.profile.height_cm / 100) ** 2), 2)
                if item["value"] > 0
                else 0,
            }
            for item in weight_series
        ]

    return mapping


def _build_trend_analysis_payload(metric: str, selected: dict, period: str) -> dict:
    data_points = [
        {"date": item["date"], "value": round(float(item["value"]), 2)}
        for item in selected["series"]
    ]
    if selected.get("grows_during_day"):
        comparable = _comparable(data_points)
    else:
        comparable = [point for point in data_points if point["value"] > 0]
    values = [point["value"] for point in comparable]
    value_by_date = {point["date"]: point["value"] for point in comparable}
    series = [value_by_date.get(point["date"], 0.0) for point in data_points]

    if len(values) >= 2 and values[0] != 0:
        change_percent = round(((values[-1] - values[0]) / abs(values[0])) * 100)
    else:
        change_percent = 0

    trend = _trend_direction(change_percent, bool(selected["higher_is_better"]))
    trend_line = _trend_line(series)
    prediction = _predict_next(series, count=7)
    anomalies = _find_anomalies(
        comparable,
        str(selected["unit"]),
        higher_is_better=bool(selected["higher_is_better"]),
    )

    if not values:
        ai_summary = "TREND_NO_DATA"
        ai_summary_params: dict = {}
    else:
        ai_summary = "TREND_SUMMARY"
        ai_summary_params = {
            "metric": selected["label"],
            "period": period,
            "trend": trend,
            "change": change_percent,
        }

    return {
        "metric": metric,
        "metric_label": selected["label"],
        "unit": selected["unit"],
        "period": period,
        "data_points": data_points,
        "trend_line": trend_line,
        "prediction": prediction,
        "anomalies": anomalies,
        "trend": trend,
        "change_percent": change_percent,
        "ai_summary": ai_summary,
        "ai_summary_params": ai_summary_params,
    }


async def get_trend_analysis(
    db: AsyncSession,
    user: User,
    metric: str,
    period: str,
) -> dict:
    period = _normalize_period(period)
    metric = metric if metric in TREND_ANALYSIS_METRICS else "heart_rate"
    metrics = await _metrics_in_period(db, user.id, period)
    meals = await _meals_in_period(db, user.id, period) if metric == "calories" else []
    mapping = _build_trend_series_mapping(metrics, meals, user, period)
    return _build_trend_analysis_payload(metric, mapping[metric], period)


async def get_trend_analysis_batch(
    db: AsyncSession,
    user: User,
    metrics: list[str],
    period: str,
) -> dict[str, dict]:
    period = _normalize_period(period)
    requested: list[str] = []
    seen: set[str] = set()
    for raw_metric in metrics:
        metric = raw_metric.strip().lower()
        if metric not in TREND_ANALYSIS_METRICS or metric in seen:
            continue
        seen.add(metric)
        requested.append(metric)

    if not requested:
        return {}

    # Batch callers must not pay one query per metric; preload shared rows once.
    metric_rows = await _metrics_in_period(db, user.id, period)
    meal_rows = await _meals_in_period(db, user.id, period) if "calories" in seen else []
    mapping = _build_trend_series_mapping(metric_rows, meal_rows, user, period)
    return {
        metric: _build_trend_analysis_payload(metric, mapping[metric], period)
        for metric in requested
        if metric in mapping
    }

