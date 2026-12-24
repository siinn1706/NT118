"""Charts, totals and reports group readings by the day on the user's clock."""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest

from app.models.core import MetricTypeEnum
from app.services import dashboard as dashboard_svc
from app.services import health_metrics as metric_svc
from app.services import insights as insight_svc
from app.services import local_day as local_day_svc
from app.services.local_day import day_end, day_start, local_date, local_today
from app.services.medications import _parse_duration_to_end_date

UTC = datetime.timezone.utc


def _reading(value: float, at: datetime.datetime, kind=MetricTypeEnum.HEART_RATE):
    return SimpleNamespace(metric_type=kind, value=value, recorded_at=at)


def test_reading_before_seven_in_the_morning_belongs_to_the_local_day():
    # 06:30 on 25 December in Vietnam.
    assert local_date(datetime.datetime(2026, 12, 24, 23, 30, tzinfo=UTC)) == datetime.date(2026, 12, 25)
    assert local_date(datetime.datetime(2026, 12, 24, 23, 30)) == datetime.date(2026, 12, 25)


def test_today_follows_the_user_clock_before_seven_in_the_morning(monkeypatch):
    monkeypatch.setattr(
        local_day_svc, "_utc_now", lambda: datetime.datetime(2026, 12, 24, 21, 43, tzinfo=UTC)
    )
    assert local_today() == datetime.date(2026, 12, 25)
    assert local_today("UTC") == datetime.date(2026, 12, 24)
    # A five-day course that starts today still has its fifth day.
    assert _parse_duration_to_end_date("5 days") == datetime.date(2026, 12, 29)


def test_day_bounds_cover_the_whole_local_day():
    day = datetime.date(2026, 12, 25)
    assert day_start(day) == datetime.datetime(2026, 12, 24, 17, 0, tzinfo=UTC)
    assert day_end(day) == datetime.datetime(2026, 12, 25, 16, 59, 59, 999999, tzinfo=UTC)


@pytest.mark.parametrize("day", [datetime.date.min, datetime.date.max])
def test_day_bounds_accept_the_extreme_dates(day):
    assert day_start(day) <= day_end(day)


def test_report_window_ends_today_and_keeps_the_whole_first_day(monkeypatch):
    # 04:43 on 25 December in Vietnam, still the 24th in UTC.
    monkeypatch.setattr(
        insight_svc, "_utc_now", lambda: datetime.datetime(2026, 12, 24, 21, 43, tzinfo=UTC)
    )
    days = insight_svc._date_range("7d")
    assert days[0] == "2026-12-19"
    assert days[-1] == "2026-12-25"
    assert insight_svc._period_start("7d") == datetime.datetime(2026, 12, 18, 17, 0, tzinfo=UTC)


def test_daily_series_puts_an_early_reading_on_its_local_day(monkeypatch):
    monkeypatch.setattr(
        insight_svc, "_utc_now", lambda: datetime.datetime(2026, 12, 25, 5, 0, tzinfo=UTC)
    )
    series = insight_svc._daily_metric_series(
        [_reading(70, datetime.datetime(2026, 12, 24, 23, 30, tzinfo=UTC))],
        MetricTypeEnum.HEART_RATE,
        "7d",
    )
    assert series[-1] == {"date": "2026-12-25", "value": 70}
    assert series[-2]["value"] == 0


def test_trend_ignores_days_without_a_reading():
    assert insight_svc._trend_line([0, 60, 0, 62, 0]) == [59, 60, 61, 62, 63]
    assert insight_svc._predict_next([0, 60, 0, 62, 0], count=2) == [62, 62]


def test_trend_of_a_single_reading_is_flat():
    assert insight_svc._trend_line([0, 72, 0]) == [72, 72, 72]
    assert insight_svc._predict_next([0, 72, 0], count=2) == [72, 72]


def test_trend_without_readings_is_empty():
    assert insight_svc._trend_line([0, 0, 0]) == []
    assert insight_svc._predict_next([0, 0, 0]) == []


def test_forecast_stays_within_the_readings():
    assert insight_svc._predict_next([9000, 4000, 500], count=3) == [500, 500, 500]


@pytest.mark.asyncio
async def test_vitals_series_uses_local_days(monkeypatch):
    monkeypatch.setattr(
        dashboard_svc, "_utc_now", lambda: datetime.datetime(2026, 12, 24, 21, 43, tzinfo=UTC)
    )
    db = AsyncMock()
    result = MagicMock()
    result.scalars.return_value.all.return_value = [
        _reading(66, datetime.datetime(2026, 12, 24, 18, 0, tzinfo=UTC))
    ]
    db.execute.return_value = result

    points = await dashboard_svc.get_vitals_timeseries(db, uuid.uuid4(), days=2)

    assert [(p.date, p.heart_rate) for p in points] == [("2026-12-24", None), ("2026-12-25", 66)]


def test_today_defaults_to_the_local_day(monkeypatch):
    monkeypatch.setattr(
        dashboard_svc, "_utc_now", lambda: datetime.datetime(2026, 12, 24, 21, 43, tzinfo=UTC)
    )
    start, end = dashboard_svc._today_window()
    assert start == datetime.datetime(2026, 12, 24, 17, 0, tzinfo=UTC)
    assert end == datetime.datetime(2026, 12, 25, 17, 0, tzinfo=UTC)


@pytest.mark.asyncio
async def test_period_comparison_without_a_current_reading():
    def _row(avg):
        row = SimpleNamespace(avg=avg, min=avg, max=avg, total=avg, count=1 if avg else 0)
        result = MagicMock()
        result.mappings.return_value.one_or_none.return_value = row
        return result

    db = AsyncMock()
    db.execute.side_effect = [_row(None), _row(70)]

    comparison = await metric_svc.compare_periods(db, uuid.uuid4(), MetricTypeEnum.HEART_RATE, 7)

    assert comparison["change_percent"] == 0
    assert comparison["current"]["avg_value"] is None
    assert comparison["previous"]["avg_value"] == 70
