"""Prescription assets endpoints (B7 P4).

  * `POST   /v1/appointments/{id}/prescription/assets`           upload (multipart)
  * `GET    /v1/appointments/{id}/prescription/assets`           list metadata only
  * `GET    /v1/appointments/{id}/prescription/assets/{aid}/url` mint a 5-min signed GET
  * `DELETE /v1/appointments/{id}/prescription/assets/{aid}`     soft delete

Signed URLs are minted **only** on the `/url` endpoint and never embedded in
the list response; they are also never logged.
"""
from __future__ import annotations

import asyncio
import logging
import uuid
from typing import Annotated

from fastapi import APIRouter, Depends, File, Request, Response, UploadFile, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import get_db
from app.adapters.storage import DEFAULT_GET_EXPIRY_S, is_safe_storage_key, read_object_with_meta
from app.core.security import get_current_user
from app.exceptions import ApiException
from app.models.audit import AuditEventTypeEnum
from app.models.core import User
from app.schemas.common import ErrorResponse
from app.schemas.prescriptions import (
    PrescriptionAssetDTO,
    PrescriptionAssetListResponse,
    PrescriptionAssetResponse,
    SignedAssetUrlData,
    SignedAssetUrlResponse,
)
from app.services import prescription_assets as asset_svc
from app.services.audit import audit
from app.services.prescription_assets import AssetMimeNotAllowed, AssetTooLargeError
from app.services.upload_security import (
    INLINE_SAFE_DOCUMENT_MIME_TYPES,
    UploadTooLargeError,
    detect_prescription_mime,
    read_upload_bounded,
    stored_file_response_headers,
)
from app.services.security_logging import log_resource_access_denied

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/appointments", tags=["Prescriptions"])


@router.post(
    "/{appointment_id}/prescription/assets",
    response_model=PrescriptionAssetResponse,
    status_code=status.HTTP_201_CREATED,
    responses={
        401: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        413: {"model": ErrorResponse},
        415: {"model": ErrorResponse},
    },
    summary="Upload a prescription file (PDF / PNG / JPEG / WEBP, ≤10 MiB)",
)
async def upload_prescription_asset(
    appointment_id: uuid.UUID,
    request: Request,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
    file: UploadFile = File(...),
) -> PrescriptionAssetResponse:
    try:
        file_bytes = await read_upload_bounded(file, asset_svc.MAX_BYTES)
    except UploadTooLargeError as exc:
        raise ApiException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            code="PAYLOAD_TOO_LARGE",
            message=str(exc),
        ) from exc
    if not file_bytes:
        raise ApiException(
            status_code=status.HTTP_400_BAD_REQUEST,
            code="EMPTY_FILE",
            message="Uploaded file is empty.",
        )

    mime_type = detect_prescription_mime(file_bytes[:32], file.content_type)

    try:
        asset = await asset_svc.upload_asset(
            db=db,
            user=current_user,
            appointment_id=appointment_id,
            file_bytes=file_bytes,
            mime_type=mime_type,
            original_filename=file.filename,
        )
    except AssetTooLargeError as exc:
        raise ApiException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            code="PAYLOAD_TOO_LARGE",
            message=str(exc),
        ) from exc
    except AssetMimeNotAllowed as exc:
        raise ApiException(
            status_code=status.HTTP_415_UNSUPPORTED_MEDIA_TYPE,
            code="UNSUPPORTED_MEDIA_TYPE",
            message="Only PDF, PNG, JPEG, and WEBP are accepted.",
        ) from exc

    if asset is None:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Appointment not found.",
        )

    await audit(
        db=db,
        event_type=AuditEventTypeEnum.PRESCRIPTION_ASSET_UPLOADED,
        user_id=current_user.id,
        request=request,
        details={
            "appointment_id": str(appointment_id),
            "asset_id": str(asset.id),
            "mime_type": asset.mime_type,
            "size_bytes": asset.size_bytes,
        },
    )
    await db.commit()
    return PrescriptionAssetResponse(data=PrescriptionAssetDTO.model_validate(asset))


@router.get(
    "/{appointment_id}/prescription/assets",
    response_model=PrescriptionAssetListResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="List prescription file metadata (no signed URLs)",
)
async def list_prescription_assets(
    appointment_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> PrescriptionAssetListResponse:
    items = await asset_svc.list_assets(db=db, user=current_user, appointment_id=appointment_id)
    if items is None:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Appointment not found.",
        )
    return PrescriptionAssetListResponse(
        data=[PrescriptionAssetDTO.model_validate(item) for item in items]
    )


@router.get(
    "/{appointment_id}/prescription/assets/{asset_id}/url",
    response_model=SignedAssetUrlResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Mint a short-lived signed download URL for one asset",
)
async def get_prescription_asset_url(
    appointment_id: uuid.UUID,
    asset_id: uuid.UUID,
    request: Request,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> SignedAssetUrlResponse:
    asset = await asset_svc.get_asset(
        db=db, user=current_user, appointment_id=appointment_id, asset_id=asset_id
    )
    if asset is None:
        await log_resource_access_denied(
            user_id=current_user.id,
            module="prescriptions",
            resource_id=str(asset_id),
            http_method="GET",
            route="/appointments/{appointment_id}/prescription/assets/{asset_id}/url",
        )
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Asset not found.",
        )
    url = asset_svc.mint_signed_url(asset, expires_s=DEFAULT_GET_EXPIRY_S)
    await audit(
        db=db,
        event_type=AuditEventTypeEnum.PRESCRIPTION_ASSET_DOWNLOADED,
        user_id=current_user.id,
        request=request,
        details={"appointment_id": str(appointment_id), "asset_id": str(asset_id)},
    )
    await db.commit()
    return SignedAssetUrlResponse(
        data=SignedAssetUrlData(
            url=url,
            expires_in_s=DEFAULT_GET_EXPIRY_S,
            mime_type=asset.mime_type,
            original_filename=asset.original_filename,
        )
    )


@router.get(
    "/{appointment_id}/prescription/assets/{asset_id}/file",
    response_class=Response,
    responses={
        200: {
            "content": {"application/pdf": {}, "image/*": {}, "application/octet-stream": {}},
            "description": "The prescription asset bytes.",
        },
        401: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        503: {"model": ErrorResponse},
    },
    summary="Stream one prescription asset through the authenticated API",
)
async def get_prescription_asset_file(
    appointment_id: uuid.UUID,
    asset_id: uuid.UUID,
    request: Request,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> Response:
    asset = await asset_svc.get_asset(
        db=db, user=current_user, appointment_id=appointment_id, asset_id=asset_id
    )
    if asset is None:
        await log_resource_access_denied(
            user_id=current_user.id,
            module="prescriptions",
            resource_id=str(asset_id),
            http_method="GET",
            route="/appointments/{appointment_id}/prescription/assets/{asset_id}/file",
        )
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Asset not found.",
        )
    if not is_safe_storage_key(asset.key):
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Asset not found.")
    try:
        payload, stored_mime = await asyncio.to_thread(read_object_with_meta, asset.bucket, asset.key)
    except FileNotFoundError as exc:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Asset not found in storage.",
        ) from exc
    except RuntimeError as exc:
        raise ApiException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            code="STORAGE_UNAVAILABLE",
            message="Asset storage is temporarily unavailable.",
        ) from exc
    await audit(
        db=db,
        event_type=AuditEventTypeEnum.PRESCRIPTION_ASSET_DOWNLOADED,
        user_id=current_user.id,
        request=request,
        details={"appointment_id": str(appointment_id), "asset_id": str(asset_id), "via": "file_proxy"},
    )
    await db.commit()
    media_type, headers = stored_file_response_headers(
        asset.mime_type or stored_mime,
        allowed_inline=INLINE_SAFE_DOCUMENT_MIME_TYPES,
        filename=asset.original_filename,
        fallback_filename=f"prescription-{asset.id}",
        cache_control="private, no-store",
    )
    return Response(content=payload, media_type=media_type, headers=headers)


@router.delete(
    "/{appointment_id}/prescription/assets/{asset_id}",
    status_code=status.HTTP_204_NO_CONTENT,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Soft-delete a prescription asset",
)
async def delete_prescription_asset(
    appointment_id: uuid.UUID,
    asset_id: uuid.UUID,
    request: Request,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> None:
    removed = await asset_svc.soft_delete_asset(
        db=db, user=current_user, appointment_id=appointment_id, asset_id=asset_id
    )
    if not removed:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="Asset not found.",
        )
    await audit(
        db=db,
        event_type=AuditEventTypeEnum.PRESCRIPTION_ASSET_DELETED,
        user_id=current_user.id,
        request=request,
        details={"appointment_id": str(appointment_id), "asset_id": str(asset_id)},
    )
    await db.commit()
