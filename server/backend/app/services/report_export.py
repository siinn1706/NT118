"""B7 P10 — Report PDF export service.

Tracks PDF report jobs. The rendered blob is streamed to clients through the
authenticated `/reports/export-pdf/{id}/file` route; object-storage URLs are
never handed out because storage is only reachable inside the deployment.
"""
from __future__ import annotations

import logging
import uuid
from typing import Optional

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models.core import ReportExportRequest

logger = logging.getLogger(__name__)


async def request_report_export(
    db: AsyncSession,
    *,
    user_id: uuid.UUID,
    period: str,
    sections: list[str],
    locale: str,
    include_sensitive: bool,
) -> ReportExportRequest:
    req = ReportExportRequest(
        user_id=user_id,
        status="pending",
        period=period,
        sections=sections,
        locale=locale,
        include_sensitive=include_sensitive,
    )
    db.add(req)
    await db.flush()
    return req


async def get_report_request(
    db: AsyncSession,
    user_id: uuid.UUID,
    request_id: uuid.UUID,
) -> Optional[ReportExportRequest]:
    result = await db.execute(
        select(ReportExportRequest).where(
            ReportExportRequest.id == request_id,
            ReportExportRequest.user_id == user_id,
        )
    )
    return result.scalar_one_or_none()

