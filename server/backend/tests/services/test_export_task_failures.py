"""A failed export must end as `failed` in the database, not stay `pending` for good."""
from __future__ import annotations

import builtins
import uuid

import pytest

from app.adapters.database import SyncSessionLocal
from app.models.core import DataExportRequest, ReportExportRequest, User
from app.tasks import data_export, report_pdf


@pytest.fixture
def user_id():
    suffix = uuid.uuid4().hex[:10]
    with SyncSessionLocal() as db:
        user = User(
            email=f"export_{suffix}@example.com",
            username=f"export_{suffix}",
            display_name="Export",
            hashed_password="x",
        )
        db.add(user)
        db.commit()
        created = user.id
    yield created
    with SyncSessionLocal() as db:
        db.delete(db.get(User, created))
        db.commit()


def _add(row) -> uuid.UUID:
    with SyncSessionLocal() as db:
        db.add(row)
        db.commit()
        return row.id


def _state(model, request_id: uuid.UUID) -> tuple[str, str | None]:
    with SyncSessionLocal() as db:
        row = db.get(model, request_id)
        return row.status, row.error


def _run(task, user_id: uuid.UUID, request_id: uuid.UUID):
    # `apply` runs the task and its retries in this process, ignoring their countdown.
    return task.apply(args=[str(user_id), str(request_id)])


def _stub_report(monkeypatch, render) -> None:
    async def snapshot(*_args, **_kwargs):
        return {}

    monkeypatch.setattr(report_pdf, "_build_snapshot_async", snapshot)
    monkeypatch.setattr(report_pdf, "_render_html", lambda *_args: "<html></html>")
    monkeypatch.setattr(report_pdf, "_render_pdf_bytes", render)


def test_report_pdf_is_marked_failed_after_the_last_retry(monkeypatch, user_id):
    attempts = []

    def render(_html):
        attempts.append(1)
        raise RuntimeError("render broke")

    _stub_report(monkeypatch, render)
    request_id = _add(ReportExportRequest(user_id=user_id, period="7d", sections=["vitals"], locale="vi"))

    _run(report_pdf.render_health_report_pdf, user_id, request_id)

    assert len(attempts) == 3
    assert _state(ReportExportRequest, request_id) == ("failed", "render broke")


def test_report_pdf_missing_system_library_fails_without_retrying(monkeypatch, user_id):
    attempts = []
    render = report_pdf._render_pdf_bytes

    def counted(html):
        attempts.append(1)
        return render(html)

    _stub_report(monkeypatch, counted)
    real_import = builtins.__import__

    def without_library(name, *args, **kwargs):
        if name == "weasyprint":
            raise OSError("cannot load library 'gobject-2.0-0'")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", without_library)
    request_id = _add(ReportExportRequest(user_id=user_id, period="7d", sections=["vitals"], locale="vi"))

    _run(report_pdf.render_health_report_pdf, user_id, request_id)

    assert len(attempts) == 1
    status, error = _state(ReportExportRequest, request_id)
    assert status == "failed"
    assert "WeasyPrint" in error


def test_report_pdf_recovers_when_a_retry_succeeds(monkeypatch, user_id):
    attempts = []

    def render(_html):
        attempts.append(1)
        if len(attempts) == 1:
            raise RuntimeError("storage hiccup")
        return b"%PDF-1.7"

    _stub_report(monkeypatch, render)
    monkeypatch.setattr(report_pdf, "upload_file", lambda **_kwargs: None)
    request_id = _add(ReportExportRequest(user_id=user_id, period="7d", sections=["vitals"], locale="vi"))

    _run(report_pdf.render_health_report_pdf, user_id, request_id)

    assert _state(ReportExportRequest, request_id) == ("completed", None)


def test_data_export_is_marked_failed_after_the_last_retry(monkeypatch, user_id):
    attempts = []

    def upload(**_kwargs):
        attempts.append(1)
        raise RuntimeError("storage down")

    monkeypatch.setattr(data_export, "upload_file", upload)
    request_id = _add(DataExportRequest(user_id=user_id))

    _run(data_export.build_user_export, user_id, request_id)

    assert len(attempts) == 3
    assert _state(DataExportRequest, request_id) == ("failed", "storage down")
