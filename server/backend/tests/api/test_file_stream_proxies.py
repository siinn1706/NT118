"""Authenticated `/file` stream endpoints: ownership, lifecycle, storage errors, safe headers.

The web BFF streams these through `coreFetchStream(..., { binary: true })`, so
the Core responses must carry the bytes themselves (never a presigned
`http://minio:9000/...` URL) plus `nosniff` and a safe content type.
"""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from app.api.v1.endpoints import appointment_assets as appointment_assets_ep
from app.api.v1.endpoints import prescriptions as prescriptions_ep
from app.api.v1.endpoints import users as users_ep
from app.exceptions import ApiException

GZIP_BYTES = b"\x1f\x8b\x08\x00fake-archive"
PDF_BYTES = b"%PDF-1.7 fake"


def _http_request():
    return SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={})


def _no_presigned_url(resp) -> None:
    assert b"minio:9000" not in resp.body
    assert "minio" not in resp.headers.get("location", "")


# ── GDPR data export archive ──────────────────────────────────────────────


@pytest.fixture
def export_env(monkeypatch):
    uid = uuid.uuid4()
    req_id = uuid.uuid4()
    now = datetime.datetime.now(datetime.timezone.utc)
    export_req = SimpleNamespace(
        id=req_id,
        user_id=uid,
        status="completed",
        expires_at=now + datetime.timedelta(hours=1),
        bucket="medical-docs",
        key=f"exports/{uid}/{req_id}.tar.gz",
    )
    get_request = AsyncMock(return_value=export_req)
    audit = AsyncMock()
    denied = AsyncMock()
    monkeypatch.setattr(users_ep.export_svc, "get_request", get_request)
    monkeypatch.setattr(users_ep, "audit", audit)
    monkeypatch.setattr(users_ep, "log_resource_access_denied", denied)
    monkeypatch.setattr(users_ep, "read_object_with_meta", lambda b, k: (GZIP_BYTES, "application/gzip"))
    db = SimpleNamespace(commit=AsyncMock())
    return SimpleNamespace(
        uid=uid, req_id=req_id, req=export_req, get_request=get_request,
        audit=audit, denied=denied, db=db, now=now,
    )


async def _call_export(env, user_id=None):
    return await users_ep.get_data_export_file(
        request_id=env.req_id,
        request=_http_request(),
        current_user=SimpleNamespace(id=user_id or env.uid),
        db=env.db,
    )


@pytest.mark.asyncio
async def test_data_export_file_streams_gzip_archive_to_owner(export_env):
    resp = await _call_export(export_env)
    assert resp.status_code == 200
    assert resp.body == GZIP_BYTES
    assert resp.media_type == "application/gzip"
    assert resp.headers["content-disposition"] == (
        f'attachment; filename="healthos-export-{export_env.req_id}.tar.gz"'
    )
    assert resp.headers["x-content-type-options"] == "nosniff"
    assert "no-store" in resp.headers["cache-control"]
    _no_presigned_url(resp)
    export_env.audit.assert_awaited_once()
    assert export_env.db.commit.await_count == 1


@pytest.mark.asyncio
async def test_data_export_file_rejects_stranger_pending_and_expired(export_env):
    export_env.get_request.return_value = None
    with pytest.raises(ApiException) as stranger:
        await _call_export(export_env, user_id=uuid.uuid4())
    assert stranger.value.status_code == 404
    export_env.denied.assert_awaited_once()

    export_env.get_request.return_value = export_env.req
    export_env.req.status = "running"
    with pytest.raises(ApiException) as pending:
        await _call_export(export_env)
    assert pending.value.status_code == 404

    export_env.req.status = "completed"
    export_env.req.expires_at = export_env.now - datetime.timedelta(seconds=1)
    with pytest.raises(ApiException) as expired:
        await _call_export(export_env)
    assert expired.value.status_code == 410
    export_env.audit.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("error", "status_code"),
    [(FileNotFoundError("gone"), 404), (RuntimeError("Storage read failed"), 503)],
)
async def test_data_export_file_maps_storage_errors(export_env, monkeypatch, error, status_code):
    def failing_read(bucket, key):
        raise error

    monkeypatch.setattr(users_ep, "read_object_with_meta", failing_read)
    with pytest.raises(ApiException) as exc:
        await _call_export(export_env)
    assert exc.value.status_code == status_code
    export_env.audit.assert_not_awaited()


@pytest.mark.asyncio
async def test_data_export_file_rejects_unsafe_storage_key(export_env):
    export_env.req.key = "../other-user/export.tar.gz"
    with pytest.raises(ApiException) as exc:
        await _call_export(export_env)
    assert exc.value.status_code == 404


# ── Appointment + prescription assets ─────────────────────────────────────

_ASSET_ENDPOINTS = [
    pytest.param(appointment_assets_ep, "get_appointment_asset_file", id="appointment-asset"),
    pytest.param(prescriptions_ep, "get_prescription_asset_file", id="prescription-asset"),
]


def _asset(mime_type: str, filename: str = "scan.pdf"):
    asset_id = uuid.uuid4()
    return SimpleNamespace(
        id=asset_id,
        kind="attachment",
        bucket="medical-docs",
        key=f"appointments/{uuid.uuid4()}/{asset_id}.bin",
        mime_type=mime_type,
        original_filename=filename,
    )


async def _call_asset(module, func_name, asset, monkeypatch, *, payload=PDF_BYTES, read=None):
    monkeypatch.setattr(module.asset_svc, "get_asset", AsyncMock(return_value=asset))
    monkeypatch.setattr(module, "audit", AsyncMock())
    monkeypatch.setattr(module, "log_resource_access_denied", AsyncMock())
    monkeypatch.setattr(
        module,
        "read_object_with_meta",
        read or (lambda b, k: (payload, asset.mime_type if asset else "application/pdf")),
    )
    db = SimpleNamespace(commit=AsyncMock())
    resp = await getattr(module, func_name)(
        appointment_id=uuid.uuid4(),
        asset_id=asset.id if asset else uuid.uuid4(),
        request=_http_request(),
        current_user=SimpleNamespace(id=uuid.uuid4()),
        db=db,
    )
    return resp, db


@pytest.mark.asyncio
@pytest.mark.parametrize(("module", "func_name"), _ASSET_ENDPOINTS)
async def test_asset_file_streams_pdf_inline_with_nosniff(module, func_name, monkeypatch):
    resp, db = await _call_asset(module, func_name, _asset("application/pdf"), monkeypatch)
    assert resp.status_code == 200
    assert resp.body == PDF_BYTES
    assert resp.media_type == "application/pdf"
    assert resp.headers["content-disposition"] == 'inline; filename="scan.pdf"'
    assert resp.headers["x-content-type-options"] == "nosniff"
    _no_presigned_url(resp)
    assert db.commit.await_count == 1


@pytest.mark.asyncio
@pytest.mark.parametrize(("module", "func_name"), _ASSET_ENDPOINTS)
async def test_asset_file_downgrades_unexpected_mime_to_attachment(module, func_name, monkeypatch):
    asset = _asset("text/html", filename='evil".html')
    resp, _ = await _call_asset(module, func_name, asset, monkeypatch, payload=b"<script>x</script>")
    assert resp.media_type == "application/octet-stream"
    assert resp.headers["content-disposition"].startswith("attachment;")
    assert '"evil_.html"' in resp.headers["content-disposition"]
    assert resp.headers["x-content-type-options"] == "nosniff"


@pytest.mark.asyncio
@pytest.mark.parametrize(("module", "func_name"), _ASSET_ENDPOINTS)
async def test_asset_file_hides_assets_of_other_users(module, func_name, monkeypatch):
    with pytest.raises(ApiException) as exc:
        await _call_asset(module, func_name, None, monkeypatch)
    assert exc.value.status_code == 404
    module.log_resource_access_denied.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize(("module", "func_name"), _ASSET_ENDPOINTS)
@pytest.mark.parametrize(
    ("error", "status_code"),
    [(FileNotFoundError("gone"), 404), (RuntimeError("Storage read failed"), 503)],
)
async def test_asset_file_maps_storage_errors(module, func_name, error, status_code, monkeypatch):
    def failing_read(bucket, key):
        raise error

    with pytest.raises(ApiException) as exc:
        await _call_asset(module, func_name, _asset("image/png", "x.png"), monkeypatch, read=failing_read)
    assert exc.value.status_code == status_code
    module.audit.assert_not_awaited()
