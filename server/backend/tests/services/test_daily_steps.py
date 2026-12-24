"""Step totals per local day, and the screens that show them.

Rows live in March 2001 with the clock pinned to Thursday the 15th, 07:30 in Vietnam.
"""
from __future__ import annotations

import datetime
import uuid

import pytest
import pytest_asyncio
from sqlalchemy import delete

from app.adapters.database import AsyncSessionLocal, engine
from app.models import health_goal  # noqa: F401  (registers a relationship target of User)
from app.models.core import HealthMetric, MetricTypeEnum, User, UserProfile, WearableSourceEnum
from app.services import daily_steps, dashboard, health_metrics, insights, local_day
from app.services.daily_steps import average_daily_steps, steps_by_day

UTC = datetime.timezone.utc
NOW = datetime.datetime(2001, 3, 15, 0, 30, tzinfo=UTC)
TODAY = datetime.date(2001, 3, 15)

needs_db = pytest.mark.skipif(
    not __import__("app.core.config", fromlist=["settings"]).settings.database_url,
    reason="needs real Postgres",
)


def _local(day: int, hour: int) -> datetime.datetime:
    return datetime.datetime(2001, 3, day, hour, tzinfo=datetime.timezone(datetime.timedelta(hours=7))).astimezone(UTC)


def _row(
    value: float,
    at: datetime.datetime,
    kind: MetricTypeEnum = MetricTypeEnum.STEPS,
    source: WearableSourceEnum = WearableSourceEnum.HEALTH_CONNECT,
    user_id: uuid.UUID | None = None,
) -> HealthMetric:
    return HealthMetric(
        user_id=user_id, metric_type=kind, value=value, unit="count", recorded_at=at, source=source, is_deleted=False
    )


@pytest.fixture(autouse=True)
def _clock(monkeypatch):
    for module in (dashboard, insights, local_day):
        monkeypatch.setattr(module, "_utc_now", lambda: NOW)


def _march(user_id: uuid.UUID | None = None) -> list[HealthMetric]:
    google = WearableSourceEnum.GOOGLE_HEALTH
    return [
        _row(9000, _local(13, 20), user_id=user_id),
        # One producer in two chunks (7000), another one that saw the same walk (6500).
        _row(3000, _local(14, 8), user_id=user_id),
        _row(4000, _local(14, 12), user_id=user_id),
        _row(6500, _local(14, 21), source=google, user_id=user_id),
        _row(150, _local(15, 6), user_id=user_id),
        _row(50, _local(15, 7), user_id=user_id),
    ]


def test_chunks_are_summed_and_overlapping_producers_are_not():
    assert steps_by_day(_march()) == {
        datetime.date(2001, 3, 13): 9000,
        datetime.date(2001, 3, 14): 7000,
        TODAY: 200,
    }


def test_average_leaves_out_the_day_that_is_not_over():
    assert average_daily_steps(_march()) == 8000
    assert average_daily_steps([_row(150, _local(15, 6))]) == 150
    assert average_daily_steps([]) is None


def test_a_new_day_is_not_an_anomaly_or_a_falling_trend():
    points = [{"date": f"2001-03-{day:02d}", "value": 8000.0} for day in range(9, 15)]
    points.append({"date": "2001-03-15", "value": 200.0})
    selected = {"label": "STEPS", "unit": "steps", "higher_is_better": True, "grows_during_day": True, "series": points}

    trend = insights._build_trend_analysis_payload("steps", selected, "7d")

    assert trend["anomalies"] == []
    assert trend["change_percent"] == 0
    assert trend["prediction"][0] == 8000
    # The chart still shows what has been walked so far.
    assert trend["data_points"][-1] == {"date": "2001-03-15", "value": 200.0}


def test_a_low_heart_rate_today_is_still_compared():
    points = [{"date": f"2001-03-{day:02d}", "value": 70.0} for day in range(9, 15)]
    points.append({"date": "2001-03-15", "value": 40.0})
    selected = {"label": "HEART_RATE", "unit": "bpm", "higher_is_better": False, "series": points}
    assert insights._build_trend_analysis_payload("heart_rate", selected, "7d")["anomalies"][0]["date"] == "2001-03-15"


def test_a_falling_heart_rate_reads_the_same_in_the_report_and_the_trend():
    stats = insights._safe_stats([80.0, 66.0], "bpm", higher_is_better=False)
    assert (stats["trend"], stats["change_percent"]) == ("improving", -18)
    assert insights._safe_stats([8000.0, 6000.0], "steps")["trend"] == "declining"


def test_an_outlier_does_not_forecast_an_impossible_reading():
    forecast = insights._predict_next([79, 148, 69, 88, 79, 66, 0])
    assert min(forecast) == 66


@pytest_asyncio.fixture
async def walker():
    tag = uuid.uuid4().hex[:8]
    async with AsyncSessionLocal() as db:
        user = User(
            email=f"steps-{tag}@test.local",
            username=f"steps{tag}",
            display_name="Walker",
            hashed_password="x",
            has_password=True,
        )
        user.profile = UserProfile(full_name="Walker", height_cm=170)
        db.add(user)
        await db.flush()
        user_id = user.id
        db.add_all(_march(user_id))
        await db.commit()
        yield db, user
    async with AsyncSessionLocal() as cleanup:
        await cleanup.execute(delete(User).where(User.id == user_id))
        await cleanup.commit()
    await engine.dispose()


@needs_db
async def test_sql_totals_match_the_python_ones(walker):
    db, user = walker
    per_day = daily_steps.daily_steps_subquery(
        local_day.day_start(datetime.date(2001, 3, 1)),
        local_day.day_start(datetime.date(2001, 3, 16)),
        HealthMetric.user_id == user.id,
    )
    rows = (await db.execute(per_day.select())).all()
    assert {row.day: row.steps for row in rows} == steps_by_day(_march())


@needs_db
async def test_home_shows_only_the_steps_of_today(walker):
    db, user = walker
    summary = await dashboard.get_dashboard_summary(db, user)
    assert summary.kpis["steps"].current == 200
    assert summary.kpis["caloriesBurned"].current == 8
    assert next(goal for goal in summary.goals if goal.key == "steps").current == 200

    points = await dashboard.get_extended_vitals_timeseries(db, user.id, days=3)
    assert [point.steps for point in points] == [9000, 7000, 200]


@needs_db
async def test_home_without_steps_today_does_not_show_an_older_day(walker, monkeypatch):
    db, user = walker
    monkeypatch.setattr(dashboard, "_utc_now", lambda: NOW + datetime.timedelta(days=1))
    summary = await dashboard.get_dashboard_summary(db, user)
    assert summary.kpis["steps"].current is None


@needs_db
async def test_frequent_heart_rate_samples_do_not_hide_the_last_weight(walker):
    db, user = walker
    db.add(_row(61.5, _local(10, 8), MetricTypeEnum.WEIGHT_KG, user_id=user.id))
    db.add_all(
        _row(70, _local(14, 0) + datetime.timedelta(minutes=minute), MetricTypeEnum.HEART_RATE, user_id=user.id)
        for minute in range(600)
    )
    await db.commit()
    latest = await dashboard._latest_metrics(db, user.id)
    assert dashboard._latest_metric_value(latest, MetricTypeEnum.WEIGHT_KG) == 61.5
    assert dashboard._latest_metric_value(latest, MetricTypeEnum.HEART_RATE) == 70


@needs_db
async def test_statistics_use_the_total_of_each_day(walker):
    db, user = walker
    steps = MetricTypeEnum.STEPS
    first, last = datetime.date(2001, 3, 13), TODAY

    daily = await health_metrics.aggregate_by_period(db, user.id, steps, "daily", first, last)
    assert [(point["date"], point["avg_value"]) for point in daily] == [
        ("2001-03-13", 9000), ("2001-03-14", 7000), ("2001-03-15", 200)
    ]
    weekly = await health_metrics.aggregate_by_period(db, user.id, steps, "weekly", first, last)
    assert [(point["date"], point["max_value"], point["count"]) for point in weekly] == [("2001-03-12", 9000, 3)]

    progress = await health_metrics.calculate_goal_progress(db, user.id, steps, 10000, first, last)
    assert [point["value"] for point in progress] == [9000, 7000, 200]

    both = await health_metrics.compare_metrics(db, user.id, [steps, MetricTypeEnum.HEART_RATE], first, last)
    assert [point["values"]["steps"] for point in both] == [9000, 7000, 200]


@needs_db
async def test_risk_uses_the_newest_reading(walker):
    db, user = walker
    pressure = MetricTypeEnum.BLOOD_PRESSURE_SYSTOLIC
    db.add_all([
        _row(170, _local(1, 8), pressure, user_id=user.id),
        _row(118, _local(14, 8), pressure, user_id=user.id),
    ])
    await db.commit()

    risks = {risk["id"]: risk for risk in (await insights.get_risk_summary(db, user))["risks"]}

    assert risks["risk-hypertension"]["factors"][0]["detail"] == "118"
    assert risks["risk-diabetes"]["factors"][1]["detail"] == "8000"
