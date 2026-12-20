"""GET /reports/export-pdf/{id}/download never exposes object-storage URLs.

It redirects (307) to the authenticated `/file` stream for the same export,
after the same ownership / readiness / expiry checks as `/file`.
"""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.adapters.database import get_db
from app.api.v1.endpoints import reports as reports_ep
from app.core.security import get_current_user
from app.main import app

_PDF = b"%PDF-1.7 test report"


class _Db:
    async def commit(self) -> None:
        return None


@pytest_asyncio.fixture
async def report_env(monkeypatch: pytest.MonkeyPatch):
    owner = SimpleNamespace(id=uuid.uuid4())
    now = datetime.datetime.now(datetime.timezone.utc)
    requests: dict[uuid.UUID, SimpleNamespace] = {}

    def add(status: str = "completed", expires_in: datetime.timedelta = datetime.timedelta(days=1)) -> uuid.UUID:
        request_id = uuid.uuid4()
        requests[request_id] = SimpleNamespace(
            id=request_id,
            user_id=owner.id,
            status=status,
            period="7d",
            bucket="reports",
            key=f"{owner.id}/{request_id}.pdf",
            bytes=len(_PDF),
            completed_at=now,
            expires_at=now + expires_in,
        )
        return request_id

    async def fake_get_report_request(_db, user_id, request_id):
        req = requests.get(request_id)
        return req if req is not None and req.user_id == user_id else None

    async def fake_db():
        yield _Db()

    monkeypatch.setattr(reports_ep.report_export_svc, "get_report_request", fake_get_report_request)
    monkeypatch.setattr(reports_ep, "read_object_with_meta", lambda _bucket, _key: (_PDF, {}))
    monkeypatch.setattr(reports_ep, "audit", AsyncMock())
    monkeypatch.setattr(reports_ep, "log_resource_access_denied", AsyncMock())
    current = {"user": owner}
    app.dependency_overrides[get_current_user] = lambda: current["user"]
    app.dependency_overrides[get_db] = fake_db
    try:
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
            yield SimpleNamespace(client=client, add=add, current=current)
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_download_redirects_to_authenticated_file_stream(report_env):
    request_id = report_env.add()

    res = await report_env.client.get(f"/v1/reports/export-pdf/{request_id}/download")

    assert res.status_code == 307
    assert res.headers["location"] == f"/v1/reports/export-pdf/{request_id}/file"
    assert "minio" not in res.text.lower()
    assert "x-amz" not in res.text.lower()

    followed = await report_env.client.get(
        f"/v1/reports/export-pdf/{request_id}/download", follow_redirects=True
    )
    assert followed.status_code == 200
    assert followed.headers["content-type"] == "application/pdf"
    assert followed.content == _PDF


@pytest.mark.asyncio
async def test_download_keeps_ownership_and_readiness_checks(report_env):
    pending = report_env.add(status="processing")
    expired = report_env.add(expires_in=datetime.timedelta(seconds=-1))
    owned = report_env.add()

    not_ready = await report_env.client.get(f"/v1/reports/export-pdf/{pending}/download")
    assert not_ready.status_code == 404
    assert not_ready.json()["error"]["code"] == "EXPORT_NOT_READY"

    gone = await report_env.client.get(f"/v1/reports/export-pdf/{expired}/download")
    assert gone.status_code == 410
    assert gone.json()["error"]["code"] == "EXPORT_EXPIRED"

    report_env.current["user"] = SimpleNamespace(id=uuid.uuid4())
    stranger = await report_env.client.get(f"/v1/reports/export-pdf/{owned}/download")
    assert stranger.status_code == 404
    assert stranger.json()["error"]["code"] == "NOT_FOUND"
    assert "location" not in stranger.headers
