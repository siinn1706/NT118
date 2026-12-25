"""B7 P10 — Celery task that renders a HealthReport snapshot as PDF.

B7 review P1-9: the task receives only `(user_id, request_id)` and rebuilds
the snapshot inside the worker (via `services/insights.get_health_report`)
through a fresh async session. The previous design serialised the entire
snapshot through the broker — a real risk for 90-day reports — and
double-counted DB load anyway because the endpoint had to build the
snapshot before queueing the task.

Rendering uses WeasyPrint when available (rich CSS). On import failure the
task records `status='failed'` with a clear message — operators see exactly
why and can install the system deps (Cairo / Pango).
"""
from __future__ import annotations

import asyncio
import datetime
import logging
import uuid
from pathlib import Path
from typing import Any

from sqlalchemy import select

from app.adapters.database import AsyncSessionLocal, get_sync_db_context
from app.adapters.storage import sha256_hex, upload_file
from app.core.config import settings
from app.core.metrics import time_pdf_render
from app.models.core import (
    Notification,
    NotificationKindEnum,
    ReportExportRequest,
    User,
)
from app.services.notification_text import notification_text, recipient_locale_sync
from app.tasks import celery_app
from app.templates.reports.i18n import build_report_view, i18n_for

logger = logging.getLogger(__name__)


EXPORT_TTL = datetime.timedelta(hours=24)
TEMPLATE_PATH = Path(__file__).resolve().parent.parent / "templates" / "reports" / "health-report.html.j2"


def _render_html(report_snapshot: dict, params: dict) -> str:
    from jinja2 import Environment, FileSystemLoader, select_autoescape

    env = Environment(
        loader=FileSystemLoader(str(TEMPLATE_PATH.parent)),
        autoescape=select_autoescape(["html", "j2"]),
    )
    template = env.get_template(TEMPLATE_PATH.name)
    i18n = i18n_for(params["locale"])
    view = build_report_view(report_snapshot, params, i18n)
    return template.render(report=report_snapshot, params=params, i18n=i18n, view=view)


class PdfResourceBlockedError(ValueError):
    """Raised when the rendered HTML tries to load an external resource."""


def _deny_all_url_fetcher(url: str, *args: Any, **kwargs: Any) -> dict:
    """WeasyPrint URL fetcher that refuses every resource load.

    The report template is fully self-contained (inline CSS, system fonts), so
    any `http(s)://`, `file://` or other URL reaching the fetcher can only come
    from injected content and would otherwise let the worker read local files
    or reach internal services.
    """
    raise PdfResourceBlockedError(f"External resource loading is disabled for report PDFs: {url[:80]}")


def _render_pdf_bytes(html: str) -> bytes:
    """Render `html` to PDF bytes via WeasyPrint.

    WeasyPrint loads Cairo/Pango at import time. A missing package raises
    ImportError and a missing system library OSError; both surface as
    ImportError so the caller marks the row failed instead of retrying.
    """
    try:
        from weasyprint import HTML  # noqa: WPS433 — defer heavy import to task time
    except OSError as exc:
        raise ImportError(str(exc)) from exc

    return HTML(string=html, url_fetcher=_deny_all_url_fetcher).write_pdf()


def _coerce_to_jsonable(value):
    """Pydantic / dict / list / datetime → JSON-safe primitives."""
    if hasattr(value, "model_dump"):
        return value.model_dump(mode="json")
    if isinstance(value, list):
        return [_coerce_to_jsonable(v) for v in value]
    if isinstance(value, dict):
        return {k: _coerce_to_jsonable(v) for k, v in value.items()}
    if isinstance(value, (datetime.datetime, datetime.date, datetime.time)):
        return value.isoformat()
    if isinstance(value, uuid.UUID):
        return str(value)
    return value


def _split_free_text(value: Any) -> list[str]:
    from app.services.emergency_profile import _split_free_text as split

    return split(value) if isinstance(value, str) else []


def _format_dose_time(reminder: Any) -> str | None:
    time_of_day = getattr(reminder, "time_of_day", None)
    if time_of_day is not None:
        return time_of_day.strftime("%H:%M")
    raw = getattr(reminder, "remind_time", None)
    return raw.strip() if isinstance(raw, str) and raw.strip() else None


async def _load_clinical_header(
    db: Any,
    user: User,
    *,
    include_sensitive: bool,
    include_medications: bool,
) -> dict[str, Any]:
    """Patient block for the PDF header.

    Basic demographics are always present. Emergency data (blood type,
    allergies, conditions, ICE contacts) and the active medication list are
    loaded only when the export explicitly opted into sensitive data, so a
    PDF requested without it never carries that PHI.
    """
    from sqlalchemy.orm import selectinload

    from app.models.core import MedicationPlan, MedicationPlanStatusEnum
    from app.models.emergency import EmergencyProfile

    profile = user.profile
    header: dict[str, Any] = {
        "full_name": (profile.full_name if profile else None) or user.display_name or user.username,
        "date_of_birth": profile.date_of_birth.isoformat() if profile and profile.date_of_birth else None,
        "gender": (
            getattr(profile.gender, "value", profile.gender) if profile and profile.gender else None
        ),
        "height_cm": float(profile.height_cm) if profile and profile.height_cm else None,
        "weight_kg": float(profile.weight_kg) if profile and profile.weight_kg else None,
        "include_sensitive": include_sensitive,
        "emergency": None,
        "medications": None,
    }
    if not include_sensitive:
        return header

    medical_info = profile.medical_info if profile and isinstance(profile.medical_info, dict) else {}
    emergency_profile = (
        await db.execute(select(EmergencyProfile).where(EmergencyProfile.user_id == user.id))
    ).scalar_one_or_none()
    contacts: list[dict[str, str | None]] = []
    raw_contacts = profile.emergency_contacts if profile and isinstance(profile.emergency_contacts, list) else []
    for contact in raw_contacts[:3]:
        if not isinstance(contact, dict):
            continue
        name = str(contact.get("name") or "").strip()
        phone = str(contact.get("phone") or "").strip()
        if not name and not phone:
            continue
        relationship = str(contact.get("relationship") or "").strip() or None
        contacts.append({"name": name or None, "phone": phone or None, "relationship": relationship})
    header["emergency"] = {
        "blood_type": (profile.blood_type or None) if profile else None,
        "allergies": _split_free_text(medical_info.get("allergies")),
        "nkda_confirmed": bool(emergency_profile.nkda_confirmed) if emergency_profile else False,
        "chronic_conditions": _split_free_text(medical_info.get("chronic_conditions")),
        "contacts": contacts,
    }

    if include_medications:
        plans = (
            await db.execute(
                select(MedicationPlan)
                .options(selectinload(MedicationPlan.reminders))
                .where(
                    MedicationPlan.user_id == user.id,
                    MedicationPlan.status == MedicationPlanStatusEnum.ACTIVE.value,
                )
                .order_by(MedicationPlan.name.asc())
            )
        ).scalars().all()
        medications: list[dict[str, Any]] = []
        for plan in plans:
            times = sorted(
                {
                    t
                    for t in (_format_dose_time(r) for r in plan.reminders if getattr(r, "is_active", True))
                    if t
                }
            )
            medications.append(
                {
                    "name": plan.name,
                    "strength": plan.strength,
                    "form": plan.form,
                    "instructions": plan.instructions,
                    "times": times,
                }
            )
        header["medications"] = medications
    return header


async def _build_snapshot_async(
    user_id: uuid.UUID,
    period: str,
    *,
    include_sensitive: bool = False,
    sections: list[str] | None = None,
) -> dict[str, Any]:
    """Run the async `get_health_report` against a fresh NullPool session.

    Called from the sync Celery worker via `asyncio.run`. Using a per-call
    NullPool engine ensures asyncpg connections are never cached across
    closed event loops between tasks/retries in a prefork worker.
    """
    from app.services import insights as insight_svc
    from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
    from sqlalchemy.orm import selectinload
    from sqlalchemy.pool import NullPool

    task_engine = create_async_engine(
        settings.database_url,
        poolclass=NullPool,
        hide_parameters=True,
    )
    task_session_factory = async_sessionmaker(task_engine, expire_on_commit=False)
    try:
        async with task_session_factory() as db:
            result = await db.execute(
                select(User).options(selectinload(User.profile)).where(User.id == user_id)
            )
            user = result.scalar_one_or_none()
            if user is None:
                raise RuntimeError(f"User {user_id} not found while building report snapshot")
            # The PDF never renders the AI narrative, so skip the LLM round-trip.
            snapshot = await insight_svc.get_health_report(db, user, period, include_ai_summary=False)
            snapshot["hydration"] = await insight_svc.get_hydration_summary(db, user.id, period)
            snapshot["clinical_header"] = await _load_clinical_header(
                db,
                user,
                include_sensitive=include_sensitive,
                include_medications="medication" in (sections or []),
            )
            return _coerce_to_jsonable(snapshot)
    finally:
        await task_engine.dispose()


@celery_app.task(name="app.tasks.report_pdf.render_health_report_pdf", bind=True, max_retries=2)
def render_health_report_pdf(self, user_id: str, request_id: str) -> dict:
    user_uuid = uuid.UUID(user_id)
    request_uuid = uuid.UUID(request_id)

    with get_sync_db_context() as db:
        req = db.get(ReportExportRequest, request_uuid)
        if req is None:
            return {"status": "missing"}
        if req.user_id != user_uuid:
            logger.warning(
                "render_health_report_pdf: user_id mismatch request=%s expected=%s got=%s",
                request_uuid,
                user_uuid,
                req.user_id,
            )
            return {"status": "forbidden"}
        req.status = "running"
        db.flush()

        try:
            # B7 review P1-9 — rebuild the snapshot in the worker so the
            # broker payload stays tiny (just two UUIDs).
            report_snapshot = asyncio.run(
                _build_snapshot_async(
                    user_uuid,
                    req.period,
                    include_sensitive=bool(req.include_sensitive),
                    sections=list(req.sections or []),
                )
            )

            params = {
                "locale": req.locale,
                "include_sensitive": req.include_sensitive,
                "sections": req.sections,
                "audit_id": str(req.id),
            }
            html = _render_html(report_snapshot, params)
            with time_pdf_render():
                payload = _render_pdf_bytes(html)
            digest = sha256_hex(payload)

            now = datetime.datetime.now(datetime.timezone.utc)
            key = f"reports/{user_uuid}/{request_uuid}.pdf"
            bucket = settings.storage_bucket_docs
            upload_file(bucket=bucket, key=key, file_bytes=payload, content_type="application/pdf")

            req.status = "completed"
            req.completed_at = now
            req.bucket = bucket
            req.key = key
            req.bytes = len(payload)
            req.sha256 = digest
            req.expires_at = now + EXPORT_TTL
            db.flush()

            notif = Notification(
                user_id=user_uuid,
                **notification_text(
                    "report_pdf_ready",
                    recipient_locale_sync(db, user_uuid),
                    days=req.period.removesuffix("d"),
                    size_kb=len(payload) // 1024,
                ),
                kind=NotificationKindEnum.REPORT_PDF.value,
                reference_id=request_uuid,
                link=f"/dashboard/reports?pdf={request_uuid}",
            )
            db.add(notif)
            db.flush()

            return {"status": "completed", "bytes": len(payload), "request_id": str(request_uuid)}
        except ImportError as exc:
            # WeasyPrint or its system deps (Cairo/Pango) are unavailable.
            # Mark the row clearly so operators don't waste time chasing the
            # generic "render failed" path. Don't retry — this isn't transient.
            logger.exception("WeasyPrint unavailable on this worker: %s", exc)
            req.status = "failed"
            req.error = (
                "PDF rendering library is not installed on this worker. "
                "Install WeasyPrint and its system dependencies (Cairo, Pango)."
            )
            db.flush()
            return {"status": "failed", "error": "weasyprint_unavailable"}
        except Exception as exc:  # noqa: BLE001
            logger.exception("Report PDF render failed for %s", request_uuid)
            if self.request.retries < self.max_retries:
                # Leaving the context by exception rolls back, so the row reads
                # `pending` until the next attempt.
                raise self.retry(exc=exc, countdown=60)
            # Out of attempts: return normally so the context commits `failed`.
            db.rollback()
            req = db.get(ReportExportRequest, request_uuid)
            if req is not None:
                req.status = "failed"
                req.error = str(exc)[:500]
            return {"status": "failed", "error": str(exc)}
