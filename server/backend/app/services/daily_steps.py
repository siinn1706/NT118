"""Steps walked per local day.

A day can hold several step rows: one per walk, or one running total for each producer
(the phone counter, a watch, a manual entry). Producers report overlapping walks, so the
rows of one producer are summed and the day takes the producer with the most steps.
Averaging the rows, or taking the last one, gives a fraction of the day.
"""
from __future__ import annotations

import datetime
import uuid
from collections import defaultdict
from typing import Iterable

from sqlalchemy import func, literal, select

from app.models.core import HealthMetric, MetricTypeEnum
from app.services.local_day import local_date, local_time_sql, local_today

_NO_DEVICE = uuid.UUID(int=0)


def steps_by_day(metrics: Iterable[HealthMetric], tzid: str | None = None) -> dict[datetime.date, float]:
    """Daily totals of the step rows in `metrics`; other metric types are skipped."""
    per_producer: dict[tuple, float] = defaultdict(float)
    for metric in metrics:
        if metric.metric_type == MetricTypeEnum.STEPS:
            producer = (metric.source, metric.device_id, metric.source_app or "")
            per_producer[(local_date(metric.recorded_at, tzid), producer)] += float(metric.value)

    totals: dict[datetime.date, float] = {}
    for (day, _), steps in per_producer.items():
        totals[day] = max(totals.get(day, 0.0), steps)
    return totals


def average_daily_steps(metrics: Iterable[HealthMetric]) -> float | None:
    """Average over the days that are over; today counts only when it is the only day."""
    totals = steps_by_day(metrics)
    today = local_today()
    values = [steps for day, steps in totals.items() if day != today] or list(totals.values())
    return sum(values) / len(values) if values else None


def daily_steps_subquery(start_utc: datetime.datetime, end_utc: datetime.datetime, user_filter):
    """The same totals in SQL, as (user_id, day, steps) for `start_utc <= t < end_utc`.

    Each stage groups on plain columns of the previous subquery so bound parameters never
    appear inside GROUP BY.
    """
    base = (
        select(
            HealthMetric.user_id.label("user_id"),
            func.date(local_time_sql(HealthMetric.recorded_at)).label("day"),
            HealthMetric.source.label("source"),
            func.coalesce(HealthMetric.device_id, literal(_NO_DEVICE)).label("device_key"),
            func.coalesce(HealthMetric.source_app, "").label("app_key"),
            HealthMetric.value.label("value"),
        )
        .where(
            HealthMetric.metric_type == MetricTypeEnum.STEPS,
            HealthMetric.is_deleted.is_(False),
            HealthMetric.recorded_at >= start_utc,
            HealthMetric.recorded_at < end_utc,
            user_filter,
        )
        .subquery("step_rows")
    )
    per_producer = (
        select(base.c.user_id, base.c.day, func.sum(base.c.value).label("steps"))
        .group_by(base.c.user_id, base.c.day, base.c.source, base.c.device_key, base.c.app_key)
        .subquery("steps_per_producer")
    )
    return (
        select(per_producer.c.user_id, per_producer.c.day, func.max(per_producer.c.steps).label("steps"))
        .group_by(per_producer.c.user_id, per_producer.c.day)
        .subquery("steps_per_day")
    )
