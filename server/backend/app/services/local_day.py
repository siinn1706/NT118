"""Calendar days as the user sees them.

Rows are stored in UTC, but a day in a chart, a total or a report is a day on the
user's clock. Grouping by the UTC date moves everything recorded before 07:00 in
Vietnam to the day before.
"""
from __future__ import annotations

import datetime

from sqlalchemy import func

from app.services.reminder_recurrence import DEFAULT_TZID, _resolve_tz


def _utc_now() -> datetime.datetime:
    return datetime.datetime.now(datetime.timezone.utc)


def local_today(tzid: str | None = None) -> datetime.date:
    """Today on the user's clock; `date.today()` is the server's day instead."""
    return _utc_now().astimezone(_resolve_tz(tzid or DEFAULT_TZID)).date()


def local_date(value: datetime.datetime, tzid: str | None = None) -> datetime.date:
    """Local calendar day of a stored timestamp; a naive value is read as UTC."""
    return local_datetime(value, tzid).date()


def local_datetime(value: datetime.datetime, tzid: str | None = None) -> datetime.datetime:
    """A stored timestamp on the user's clock; a naive value is read as UTC."""
    if value.tzinfo is None:
        value = value.replace(tzinfo=datetime.timezone.utc)
    return value.astimezone(_resolve_tz(tzid or DEFAULT_TZID))


def day_start(day: datetime.date) -> datetime.datetime:
    """UTC instant at which the local day begins."""
    local_midnight = datetime.datetime.combine(
        day, datetime.time.min, tzinfo=_resolve_tz(DEFAULT_TZID)
    )
    try:
        return local_midnight.astimezone(datetime.timezone.utc)
    except OverflowError:  # the first day a date can hold
        return datetime.datetime.min.replace(tzinfo=datetime.timezone.utc)


def day_end(day: datetime.date) -> datetime.datetime:
    """Last UTC instant that still belongs to the local day."""
    if day == datetime.date.max:
        return datetime.datetime.max.replace(tzinfo=datetime.timezone.utc)
    return day_start(day + datetime.timedelta(days=1)) - datetime.timedelta(microseconds=1)


def local_time_sql(column):
    """Wall-clock time of a timestamptz column, for grouping by day in SQL."""
    return func.timezone(DEFAULT_TZID, column)
