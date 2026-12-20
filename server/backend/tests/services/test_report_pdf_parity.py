"""Clinical PDF report: adherence math, empty-state rendering, PHI gating, sandboxing."""
from __future__ import annotations

import datetime
import re
import uuid
from types import SimpleNamespace
from typing import Any

import pytest

from app.services import insights as insight_svc
from app.tasks import report_pdf
from app.templates.reports.i18n import format_generated_at, i18n_for

ALL_SECTIONS = ["vitals", "nutrition", "activity", "sleep", "bmi", "medication"]


class _Result:
    def __init__(self, rows: list[Any] | None = None, scalar: Any = None):
        self._rows = rows or []
        self._scalar = scalar

    def scalars(self):
        return SimpleNamespace(all=lambda: list(self._rows))

    def all(self):
        return list(self._rows)

    def scalar_one_or_none(self):
        return self._scalar


class _RoutingDb:
    """Fake AsyncSession that answers each SELECT by its leading entity/column."""

    def __init__(self, routes: dict[str, _Result]):
        self.routes = routes
        self.queries: list[str] = []

    async def execute(self, stmt):
        first = stmt.column_descriptions[0]
        entity = first.get("entity")
        name = entity.__name__ if entity is not None else "?"
        if first.get("name") not in (None, name):
            name = f"{name}.{first['name']}"
        self.queries.append(name)
        return self.routes.get(name, _Result())


def _profile(**overrides):
    base = dict(
        full_name="Nguyễn Văn An",
        date_of_birth=datetime.date(1990, 5, 17),
        gender=SimpleNamespace(value="male"),
        blood_type="O+",
        height_cm=170.0,
        weight_kg=65.0,
        emergency_contacts=[{"name": "Trần Thị Bình", "relationship": "Vợ", "phone": "0901234567"}],
        medical_info={"allergies": "Penicillin", "chronic_conditions": "Tăng huyết áp"},
    )
    base.update(overrides)
    return SimpleNamespace(**base)


def _user(profile=None):
    return SimpleNamespace(
        id=uuid.uuid4(),
        display_name="An",
        username="an",
        profile=profile if profile is not None else _profile(),
    )


def _full_adherence_rows(period: str) -> list[tuple[datetime.datetime, str]]:
    start = insight_svc._period_start(period)
    days = insight_svc._period_days(period)
    rows = []
    for day in range(days):
        slot = (start + datetime.timedelta(days=day)).replace(hour=1, minute=0, second=0, microsecond=0)
        if slot < start:
            slot += datetime.timedelta(hours=1)
        rows.append((slot, "done"))
    return rows


@pytest.fixture(autouse=True)
def _forbid_ai_summary(monkeypatch):
    async def explode(*_args, **_kwargs):
        raise AssertionError("PDF report must not request an AI summary")

    monkeypatch.setattr(insight_svc, "_get_report_ai_summary", explode)


@pytest.mark.asyncio
@pytest.mark.parametrize("period", ["7d", "30d"])
async def test_full_adherence_reports_one_hundred_percent(period):
    db = _RoutingDb({"ReminderOccurrence.scheduled_at": _Result(_full_adherence_rows(period))})
    report = await insight_svc.get_health_report(db, _user(), period, include_ai_summary=False)

    medication = next(s for s in report["sections"] if s["category"] == "medication")
    assert medication["stats"]["average"] == 100
    assert medication["stats"]["has_data"] is True
    assert medication["alerts"] == []
    assert all(point["value"] == 100 for point in medication["data"])
    # The legacy Reminder fallback is not consulted when occurrences exist.
    assert "Reminder" not in db.queries


@pytest.mark.asyncio
async def test_partial_adherence_uses_dose_weighted_total():
    start = insight_svc._period_start("7d")
    rows = [
        (start + datetime.timedelta(hours=2), "done"),
        (start + datetime.timedelta(hours=3), "missed"),
        (start + datetime.timedelta(days=1, hours=2), "done"),
        (start + datetime.timedelta(days=1, hours=3), "done"),
    ]
    db = _RoutingDb({"ReminderOccurrence.scheduled_at": _Result(rows)})
    report = await insight_svc.get_health_report(db, _user(), "7d", include_ai_summary=False)
    medication = next(s for s in report["sections"] if s["category"] == "medication")
    assert medication["stats"]["average"] == 75
    assert [p["value"] for p in medication["data"]] == [50, 100]
    assert medication["alerts"][0]["alert_code"] == "MEDICATION_ADHERENCE_LOW"


@pytest.mark.asyncio
async def test_include_ai_summary_default_still_calls_ai(monkeypatch):
    async def fake_summary(report, user_id, locale="vi"):
        return "summary"

    monkeypatch.setattr(insight_svc, "_get_report_ai_summary", fake_summary)
    report = await insight_svc.get_health_report(_RoutingDb({}), _user(), "7d")
    assert report["ai_summary"] == "summary"


@pytest.mark.asyncio
async def test_empty_account_renders_no_data_and_profile_bmi_without_raw_codes():
    user = _user()
    db = _RoutingDb({})
    report = await insight_svc.get_health_report(db, user, "7d", include_ai_summary=False)

    vitals = next(s for s in report["sections"] if s["category"] == "vitals")
    assert vitals["stats"]["has_data"] is False
    assert vitals["stats"]["sample_count"] == 0
    bmi = next(s for s in report["sections"] if s["category"] == "bmi")
    assert bmi["stats"]["has_data"] is True
    assert bmi["stats"]["average"] == pytest.approx(22.49, abs=0.01)

    report["hydration"] = {"has_data": False, "days_logged": 0, "average_ml": 0, "total_ml": 0}
    report["clinical_header"] = await report_pdf._load_clinical_header(
        db, user, include_sensitive=False, include_medications=False
    )
    params = {"locale": "vi", "include_sensitive": False, "sections": ALL_SECTIONS, "audit_id": "a1"}
    html = report_pdf._render_html(report_pdf._coerce_to_jsonable(report), params)

    assert "Không có dữ liệu" in html
    assert "0 bpm" not in html and ">0<span" not in html
    for raw in ("VITALS", "STEPS_LOW", "NUTRITION", "MEDICATION_ADHERENCE_LOW"):
        assert raw not in html
    assert re.search(r"\bgio\b", html) is None
    assert "22,5" in html  # BMI from profile height/weight, vi decimal comma
    assert "Nguyễn Văn An" in html


@pytest.mark.asyncio
async def test_sensitive_export_includes_emergency_block_and_medications():
    user = _user()
    plan = SimpleNamespace(
        name="Amlodipine",
        strength="5 mg",
        form="tablet",
        instructions=None,
        reminders=[
            SimpleNamespace(time_of_day=datetime.time(20, 0), remind_time="20:00", is_active=True),
            SimpleNamespace(time_of_day=datetime.time(8, 0), remind_time="08:00", is_active=True),
        ],
    )
    db = _RoutingDb(
        {
            "ReminderOccurrence.scheduled_at": _Result(_full_adherence_rows("7d")),
            "EmergencyProfile": _Result(scalar=SimpleNamespace(nkda_confirmed=False)),
            "MedicationPlan": _Result([plan]),
        }
    )
    report = await insight_svc.get_health_report(db, user, "7d", include_ai_summary=False)
    report["clinical_header"] = await report_pdf._load_clinical_header(
        db, user, include_sensitive=True, include_medications=True
    )
    params = {"locale": "vi", "include_sensitive": True, "sections": ALL_SECTIONS, "audit_id": "a2"}
    html = report_pdf._render_html(report_pdf._coerce_to_jsonable(report), params)

    assert "Amlodipine" in html and "08:00, 20:00" in html and "Viên nén" in html
    assert "Penicillin" in html and "Tăng huyết áp" in html and "O+" in html
    assert "Trần Thị Bình" in html
    assert "Tuân thủ thuốc" in html
    assert re.search(r"100<span class=\"stat-unit\">%", html)


@pytest.mark.asyncio
async def test_non_sensitive_export_never_loads_or_renders_phi():
    user = _user()
    db = _RoutingDb({"ReminderOccurrence.scheduled_at": _Result(_full_adherence_rows("7d"))})
    report = await insight_svc.get_health_report(db, user, "7d", include_ai_summary=False)
    header = await report_pdf._load_clinical_header(
        db, user, include_sensitive=False, include_medications=True
    )
    assert header["emergency"] is None and header["medications"] is None
    assert "EmergencyProfile" not in db.queries and "MedicationPlan" not in db.queries

    report["clinical_header"] = header
    params = {"locale": "en", "include_sensitive": False, "sections": ["activity"], "audit_id": "a3"}
    html = report_pdf._render_html(report_pdf._coerce_to_jsonable(report), params)
    for phi in ("Penicillin", "Tăng huyết áp", "Trần Thị Bình", "0901234567", "Medication adherence", "O+"):
        assert phi not in html
    assert "Activity" in html
    assert "Vitals" not in html


@pytest.mark.asyncio
async def test_build_snapshot_skips_ai_and_gates_phi(monkeypatch):
    user = _user()
    db = _RoutingDb({"User": _Result(scalar=user)})

    class _Session:
        async def __aenter__(self):
            return db

        async def __aexit__(self, *exc):
            return False

    class _Engine:
        disposed = False

        async def dispose(self):
            _Engine.disposed = True

    import sqlalchemy.ext.asyncio as sa_async

    monkeypatch.setattr(sa_async, "create_async_engine", lambda *a, **k: _Engine())
    monkeypatch.setattr(sa_async, "async_sessionmaker", lambda *a, **k: (lambda: _Session()))

    snapshot = await report_pdf._build_snapshot_async(
        user.id, "7d", include_sensitive=False, sections=["activity", "medication"]
    )
    assert snapshot["ai_summary"] is None
    assert snapshot["clinical_header"]["emergency"] is None
    assert snapshot["clinical_header"]["medications"] is None
    assert snapshot["hydration"]["has_data"] is False
    assert _Engine.disposed is True


@pytest.mark.asyncio
async def test_hydration_summary_averages_logged_days_only():
    now = datetime.datetime.now(datetime.timezone.utc)
    rows = [
        (now - datetime.timedelta(hours=1), 500.0),
        (now - datetime.timedelta(hours=2), 700.0),
        (now - datetime.timedelta(days=2), 1800.0),
    ]
    db = _RoutingDb({"HealthMetric.recorded_at": _Result(rows)})
    summary = await insight_svc.get_hydration_summary(db, uuid.uuid4(), "7d")
    assert summary["has_data"] is True
    assert summary["days_logged"] == 2
    assert summary["average_ml"] == 1500


def test_generated_at_renders_in_vietnam_time():
    assert format_generated_at("2026-12-19T15:45:12.123456+00:00") == "19/12/2026 22:45"


def test_vi_i18n_has_no_raw_unit_codes():
    vi = i18n_for("vi")
    assert vi["unit_labels"]["gio"] == "giờ"
    assert vi["no_data_label"] == "Không có dữ liệu"
    assert i18n_for("en")["no_data_label"] == "No data"


@pytest.mark.parametrize(
    "url",
    ["http://169.254.169.254/latest/meta-data", "https://example.com/a.png", "file:///etc/passwd", "data:,x"],
)
def test_deny_all_url_fetcher_blocks_every_scheme(url):
    with pytest.raises(report_pdf.PdfResourceBlockedError):
        report_pdf._deny_all_url_fetcher(url)


def test_render_pdf_bytes_passes_sandboxed_fetcher(monkeypatch):
    captured: dict[str, Any] = {}

    class _FakeHtml:
        def __init__(self, string, url_fetcher=None):
            captured["fetcher"] = url_fetcher

        def write_pdf(self):
            return b"%PDF"

    import sys
    import types

    monkeypatch.setitem(sys.modules, "weasyprint", types.SimpleNamespace(HTML=_FakeHtml))
    assert report_pdf._render_pdf_bytes("<html></html>") == b"%PDF"
    assert captured["fetcher"] is report_pdf._deny_all_url_fetcher

