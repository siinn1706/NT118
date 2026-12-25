"""Meals endpoints."""
from __future__ import annotations

import asyncio
import datetime
import hashlib
import logging
import uuid
from typing import Annotated

from fastapi import APIRouter, Depends, File, Form, Query, Request, Response, UploadFile, status
from pydantic import BaseModel, ValidationError
from redis.asyncio import Redis
from sqlalchemy import delete, func, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.adapters.storage import (
    delete_object,
    parse_owned_meal_object,
    read_object_with_meta,
    storage_url_to_bucket_key,
    upload_file,
)
from app.core.config import settings
from app.core.security import get_current_user
from app.exceptions import ApiException
from app.models.core import Meal, MealStatusEnum, User
from app.schemas.common import DataResponse, ErrorResponse, PaginationMeta
from app.schemas.meals import (
    MealCreateBody,
    MealDataResponse,
    MealIngredientItem,
    MealIngredientListResponse,
    MealListResponse,
    MealResponse,
    MealUpdateBody,
    check_meal_name,
    clean_meal_name,
)
from app.core.metrics import record_idempotency_outcome
from app.core.rate_limit import rate_limit_meal_create
from app.services import idempotency as idem_svc
from app.services import meals as meal_svc
from app.services.ai_worker_health import assert_ai_worker_ready_for_meal_analysis
from app.services.idempotency import IdempotencyOutcome
from app.services.local_day import day_end, day_start, local_time_sql
from app.services.upload_security import (
    UploadTooLargeError,
    detect_image_mime,
    extension_for_mime,
    normalize_content_type,
    read_upload_bounded,
)
from app.tasks.meal_analysis import DEFAULT_PHOTO_MEAL_NAME, analyze_meal_image

router = APIRouter(prefix="/meals", tags=["Meals"])
logger = logging.getLogger(__name__)

_MAX_UPLOAD_BYTES = 10 * 1024 * 1024  # 10 MiB
_ALLOWED_IMAGE_TYPES = {"image/jpeg", "image/png", "image/webp", "image/gif"}
_MAX_MEAL_DATE_RANGE_DAYS = 366


def _validate_date_range(
    date_from: datetime.date | None,
    date_to: datetime.date | None,
) -> None:
    if date_from is not None and date_to is not None:
        if date_from > date_to:
            raise ApiException(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                code="INVALID_DATE_RANGE",
                message="date_from must be on or before date_to.",
            )
        if (date_to - date_from).days > _MAX_MEAL_DATE_RANGE_DAYS:
            raise ApiException(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                code="DATE_RANGE_TOO_LARGE",
                message=f"Date range cannot exceed {_MAX_MEAL_DATE_RANGE_DAYS} days.",
            )


def _bad_request(message: str) -> ApiException:
    return ApiException(
        status_code=status.HTTP_400_BAD_REQUEST,
        code="VALIDATION_ERROR",
        message=message,
    )


def _analysis_enqueue_error() -> ApiException:
    return ApiException(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        code="MEAL_ANALYSIS_ENQUEUE_FAILED",
        message="Meal analysis could not be queued. Please try again.",
    )


def _to_meal_response(meal: Meal) -> MealResponse:
    response = MealResponse.model_validate(meal)
    if response.image_url:
        response.image_url = f"/v1/meals/{meal.id}/image"
    return response


def _delete_meal_image_object(image_url: str | None) -> None:
    parsed = storage_url_to_bucket_key(image_url)
    if parsed is None:
        return
    bucket, key = parsed
    try:
        delete_object(bucket, key)
    except Exception:
        logger.warning("Deleted meal row but failed to remove meal image object", exc_info=True)


async def _read_validated_meal_image(image: UploadFile) -> tuple[bytes, str, str]:
    try:
        image_bytes = await read_upload_bounded(image, _MAX_UPLOAD_BYTES)
    except UploadTooLargeError as exc:
        raise ApiException(status_code=413, code="FILE_TOO_LARGE", message="File too large. Maximum 10 MiB.") from exc
    if not image_bytes:
        raise _bad_request("image file is empty")

    detected_mime = detect_image_mime(image_bytes[:32])
    if detected_mime not in _ALLOWED_IMAGE_TYPES:
        raise ApiException(status_code=422, code="INVALID_IMAGE", message="Invalid image content detected.")

    declared_mime = normalize_content_type(image.content_type)
    if declared_mime and declared_mime not in _ALLOWED_IMAGE_TYPES:
        raise ApiException(status_code=415, code="UNSUPPORTED_MEDIA_TYPE", message=f"Unsupported file type: {declared_mime}")
    if declared_mime and declared_mime != detected_mime:
        raise ApiException(status_code=422, code="CONTENT_TYPE_MISMATCH", message="Image content does not match declared Content-Type.")

    return image_bytes, detected_mime, extension_for_mime(detected_mime, "jpg")


_FINGERPRINT_CHUNK_BYTES = 64 * 1024


def _strip_strings(value: object) -> object:
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, dict):
        return {key: _strip_strings(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_strip_strings(item) for item in value]
    return value


async def _meal_create_fingerprint(
    request: Request,
    content_type: str,
    *,
    name: str | None,
    notes: str | None,
    logged_at: datetime.datetime | None,
    image: UploadFile | None,
) -> str:
    """Fingerprint the meal-create payload so an Idempotency-Key is bound to one body.

    JSON bodies hash the validated meal, so field order, an explicit null for an
    omitted field, the spelling of a timestamp and whitespace around text do not
    count as a different meal; a body that does not validate hashes as parsed.
    Multipart bodies hash the form fields plus the image bytes instead of the raw
    body, because every retry gets a fresh multipart boundary.
    """
    if "application/json" in content_type:
        try:
            body: object = await request.json()
        except ValueError:
            body = (await request.body()).decode("utf-8", errors="replace")
        try:
            parsed = MealCreateBody.model_validate(body)
            # The same instant written with another offset ("+07:00" vs "Z") is the same meal.
            if parsed.logged_at is not None and parsed.logged_at.tzinfo is not None:
                parsed = parsed.model_copy(
                    update={"logged_at": parsed.logged_at.astimezone(datetime.timezone.utc)}
                )
            body = _strip_strings(parsed.model_dump(mode="json"))
        except ValidationError:
            pass
        return idem_svc.fingerprint_payload({"json": body})

    image_digest: str | None = None
    if image is not None and image.filename:
        hasher = hashlib.sha256()
        hashed = 0
        while chunk := await image.read(_FINGERPRINT_CHUNK_BYTES):
            hashed += len(chunk)
            # Stop at the upload limit instead of hashing an oversized file that will be rejected anyway.
            if hashed > _MAX_UPLOAD_BYTES:
                raise ApiException(status_code=413, code="FILE_TOO_LARGE", message="File too large. Maximum 10 MiB.")
            hasher.update(chunk)
        await image.seek(0)
        image_digest = hasher.hexdigest()
    # Normalized as the JSON path is: the same instant in another offset and whitespace around notes are one meal.
    if logged_at is not None and logged_at.tzinfo is not None:
        logged_at = logged_at.astimezone(datetime.timezone.utc)
    return idem_svc.fingerprint_payload(
        {
            "name": name,
            "notes": notes.strip() if notes is not None else None,
            "logged_at": logged_at.isoformat() if logged_at else None,
            "image_sha256": image_digest,
        }
    )


@router.get(
    "",
    response_model=MealListResponse,
    responses={401: {"model": ErrorResponse}},
    summary="List meal logs",
)
async def list_meals(
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
    page: int = Query(default=1, ge=1),
    per_page: int = Query(default=20, ge=1, le=100),
    date_from: datetime.date | None = None,
    date_to: datetime.date | None = None,
) -> MealListResponse:
    _validate_date_range(date_from, date_to)
    meals, total = await meal_svc.list_meals(
        db=db,
        user_id=current_user.id,
        page=page,
        per_page=per_page,
        date_from=date_from,
        date_to=date_to,
    )
    return MealListResponse(
        data=[_to_meal_response(item) for item in meals],
        meta=PaginationMeta(page=page, per_page=per_page, total=total),
    )


@router.post(
    "",
    response_model=MealDataResponse,
    status_code=status.HTTP_201_CREATED,
    responses={400: {"model": ErrorResponse}, 401: {"model": ErrorResponse}, 422: {"model": ErrorResponse}},
    summary="Create a meal log (with optional image upload)",
    dependencies=[Depends(rate_limit_meal_create)],
)
async def create_meal(
    request: Request,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
    redis: Annotated[Redis, Depends(get_redis)],
    name_form: Annotated[str | None, Form(alias="name")] = None,
    notes_form: Annotated[str | None, Form(alias="notes")] = None,
    logged_at_form: Annotated[datetime.datetime | None, Form(alias="logged_at")] = None,
    image: UploadFile | None = File(default=None),
) -> MealDataResponse:
    # Multipart names skip MealCreateBody, so trim them here; a blank one is rejected below.
    name_form = clean_meal_name(name_form)
    # The IndexedDB offline queue retries the same payload with the same key after
    # a network blip; we want a single
    # logical meal row per key. We use `acquire_or_wait` so two concurrent
    # retries don't both proceed (TOCTOU race the previous code had).
    idem_key = request.headers.get("idempotency-key") or request.headers.get("Idempotency-Key")
    idem_scope = "meals.create"
    content_type = request.headers.get("content-type", "")
    idem_fingerprint: str | None = None
    if idem_key:
        idem_fingerprint = await _meal_create_fingerprint(
            request,
            content_type,
            name=name_form,
            notes=notes_form,
            logged_at=logged_at_form,
            image=image,
        )
        idem_result = await idem_svc.acquire_or_wait(
            redis, idem_key, idem_scope, user_id=current_user.id, fingerprint=idem_fingerprint
        )
        record_idempotency_outcome(idem_scope, idem_result.outcome.value)
        if idem_result.outcome == IdempotencyOutcome.REPLAY and idem_result.payload is not None:
            return MealDataResponse.model_validate(idem_result.payload)
        if idem_result.outcome == IdempotencyOutcome.MISMATCH:
            raise ApiException(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                code="IDEMPOTENCY_KEY_REUSED",
                message=(
                    "This Idempotency-Key was already used for a different meal. "
                    "Send a new key for a new request."
                ),
            )
        if idem_result.outcome == IdempotencyOutcome.CONFLICT:
            raise ApiException(
                status_code=status.HTTP_409_CONFLICT,
                code="IDEMPOTENT_INFLIGHT",
                message=(
                    "A previous request with this Idempotency-Key is still being "
                    "processed. Retry in a moment."
                ),
            )
        # Otherwise OWN — we hold the slot; on any error path below we must
        # release the slot so the next retry isn't permanently stuck waiting.

    name: str | None = None
    logged_at: datetime.datetime | None = None
    image_url: str | None = None
    job_id: str | None = None
    nutrition_result: dict | None = None
    multipart_notes: dict | None = None
    committed = False

    try:
        if "application/json" in content_type:
            body = await request.json()
            try:
                parsed = MealCreateBody.model_validate(body)
            except Exception as exc:  # pragma: no cover - defensive
                raise _bad_request("Invalid JSON body for meal creation.") from exc
            name = parsed.name
            logged_at = parsed.logged_at
            nutrition_result = meal_svc.build_manual_nutrition_result(
                name=parsed.name,
                notes=parsed.notes,
                meal_type=parsed.meal_type,
                ingredients=parsed.ingredients,
            )
        else:
            name = name_form
            if name:
                try:
                    check_meal_name(name)
                except ValueError as exc:
                    raise _bad_request(str(exc)) from exc
            logged_at = logged_at_form
            if image:
                multipart_notes = meal_svc.build_manual_nutrition_result(
                    name=name or "",
                    notes=notes_form,
                    meal_type=None,
                    ingredients=[],
                )

        if not name:
            raise _bad_request("name is required")

        # Handle image upload
        if image and image.filename:
            image_bytes, content_type, file_ext = await _read_validated_meal_image(image)
            await assert_ai_worker_ready_for_meal_analysis()
            key = f"{current_user.id}/{uuid.uuid4()}.{file_ext}"
            image_url = upload_file(
                bucket=settings.storage_bucket_meals,
                key=key,
                file_bytes=image_bytes,
                content_type=content_type,
            )

        # Create meal first
        pre_job_id = str(uuid.uuid4()) if image_url else None
        meal = await meal_svc.create_meal(
            db=db,
            user_id=current_user.id,
            name=name,
            logged_at=logged_at,
            image_url=image_url,
            job_id=None,
            nutrition_result=multipart_notes if image_url else nutrition_result,
        )

        # If image was uploaded, commit PENDING meal BEFORE enqueuing Celery so
        # a fast worker can never read an uncommitted row (RT#9).
        if image_url:
            meal.status = MealStatusEnum.PENDING
            meal.job_id = pre_job_id
            await db.commit()
            try:
                job = analyze_meal_image.apply_async(
                    args=(str(meal.id), image_url),
                    task_id=pre_job_id,
                )
            except Exception as exc:
                try:
                    await db.execute(delete(Meal).where(Meal.id == meal.id))
                    await db.commit()
                except Exception:
                    logger.warning("Failed to roll back committed PENDING meal %s after enqueue error", meal.id, exc_info=True)
                _delete_meal_image_object(image_url)
                raise _analysis_enqueue_error() from exc

            committed = True
            meal_id = meal.id
            enqueued_job_id = getattr(job, "id", None) or pre_job_id
            fallback_meal_response = _to_meal_response(meal)
            try:
                stmt = (
                    update(Meal)
                    .where(Meal.id == meal_id, Meal.status == MealStatusEnum.PENDING)
                    .values(job_id=enqueued_job_id, status=MealStatusEnum.PROCESSING)
                )
                upd = await db.execute(stmt)
                await db.commit()
                if upd.rowcount:
                    meal.job_id = enqueued_job_id
                    meal.status = MealStatusEnum.PROCESSING
                    meal_response = _to_meal_response(meal)
                else:
                    refreshed = await meal_svc.get_meal_by_id(db, current_user.id, meal_id)
                    if refreshed is not None:
                        meal = refreshed
                    meal_response = _to_meal_response(meal)
            except Exception:
                logger.warning(
                    "Failed to update committed meal %s from PENDING to PROCESSING after enqueue",
                    meal_id,
                    exc_info=True,
                )
                try:
                    await db.rollback()
                except Exception:
                    pass
                meal_response = fallback_meal_response
        else:
            await db.commit()
            committed = True
            meal_response = _to_meal_response(meal)

        response = MealDataResponse(data=meal_response)
        if idem_key:
            # Cache the response envelope so subsequent retries with the same key
            # (within 24h, per api-conventions.md) collapse to this exact result.
            await idem_svc.store(
                redis,
                idem_key,
                idem_scope,
                response.model_dump(mode="json"),
                user_id=current_user.id,
                fingerprint=idem_fingerprint,
            )
        return response
    except Exception:
        # Release the idempotency slot so the next retry isn't permanently
        # stuck waiting on a pending marker that will never become an envelope.
        if idem_key and not committed:
            try:
                await idem_svc.release(redis, idem_key, idem_scope, user_id=current_user.id)
            except Exception:
                pass
        raise


class CalorieSummaryPoint(BaseModel):
    date: str
    total_calories: float


@router.get(
    "/calories-summary",
    response_model=DataResponse[list[CalorieSummaryPoint]],
    responses={401: {"model": ErrorResponse}},
    summary="Get daily calorie totals for a date range",
)
async def get_calories_summary(
    date_from: datetime.date,
    date_to: datetime.date,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> DataResponse[list[CalorieSummaryPoint]]:
    """Returns calorie totals per local day, both ends included."""
    from sqlalchemy import and_

    _validate_date_range(date_from, date_to)

    start_dt = day_start(date_from)
    end_dt = day_end(date_to)
    local_day = func.date(local_time_sql(Meal.logged_at))

    stmt = (
        select(
            local_day.label("d"),
            func.coalesce(
                func.sum(Meal.nutrition_result["calories"].as_float()),
                0.0,
            ).label("total_calories"),
        )
        .where(
            and_(
                Meal.user_id == current_user.id,
                Meal.logged_at >= start_dt,
                Meal.logged_at <= end_dt,
            )
        )
        .group_by("d")
        .order_by("d")
    )
    rows = (await db.execute(stmt)).mappings().all()
    return DataResponse(
        data=[
            CalorieSummaryPoint(
                date=r.d.isoformat() if hasattr(r.d, "isoformat") else str(r.d),
                total_calories=float(r.total_calories),
            )
            for r in rows
        ]
    )


@router.get(
    "/{meal_id}/image",
    responses={
        200: {"content": {"image/jpeg": {}, "image/png": {}, "image/webp": {}, "image/gif": {}}},
        401: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        503: {"model": ErrorResponse},
    },
    summary="Stream an owned meal's stored image through the authenticated API",
)
async def get_meal_image(
    meal_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> Response:
    meal = await meal_svc.get_meal_by_id(db, current_user.id, meal_id)
    if meal is None or not meal.image_url:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal image not found.")
    parsed = parse_owned_meal_object(current_user.id, meal.image_url)
    if parsed is None:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal image not found.")
    bucket, key = parsed
    try:
        data, content_type = await asyncio.to_thread(read_object_with_meta, bucket, key)
    except FileNotFoundError as exc:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal image object not found.") from exc
    except RuntimeError as exc:
        raise ApiException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            code="STORAGE_UNAVAILABLE",
            message="Meal image storage is temporarily unavailable.",
        ) from exc

    media_type = content_type if content_type in _ALLOWED_IMAGE_TYPES else "application/octet-stream"
    return Response(
        content=data,
        media_type=media_type,
        headers={
            "Cache-Control": "private, max-age=86400",
            "X-Content-Type-Options": "nosniff",
        },
    )


@router.get(
    "/{meal_id}",
    response_model=MealDataResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Get single meal with nutrition result",
)
async def get_meal(
    meal_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> MealDataResponse:
    meal = await meal_svc.get_meal_by_id(db, current_user.id, meal_id)
    if meal is None:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal not found.")
    return MealDataResponse(data=_to_meal_response(meal))

@router.patch(
    "/{meal_id}",
    response_model=MealDataResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Update a meal log",
)
async def update_meal(
    meal_id: uuid.UUID,
    body: MealUpdateBody,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> MealDataResponse:
    nutrition_result = (
        body.nutrition_result.model_dump(mode="json", exclude_none=True)
        if body.nutrition_result is not None
        else None
    )
    meal = await meal_svc.update_meal(
        db=db,
        user_id=current_user.id,
        meal_id=meal_id,
        name=body.name,
        logged_at=body.logged_at,
        nutrition_result=nutrition_result,
    )
    if meal is None:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal not found.")
    await db.commit()
    return MealDataResponse(data=_to_meal_response(meal))


@router.delete(
    "/{meal_id}",
    status_code=status.HTTP_204_NO_CONTENT,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Delete a meal log",
)
async def delete_meal(
    meal_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> Response:
    meal = await meal_svc.delete_meal(
        db=db,
        user_id=current_user.id,
        meal_id=meal_id,
    )
    if meal is None:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal not found.")
    image_url = meal.image_url
    await db.commit()
    _delete_meal_image_object(image_url)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get(
    "/{meal_id}/ingredients",
    response_model=MealIngredientListResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Get ingredient-level meal breakdown",
)
async def get_meal_ingredients(
    meal_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> MealIngredientListResponse:
    items = await meal_svc.get_meal_ingredients(
        db=db,
        user_id=current_user.id,
        meal_id=meal_id,
    )
    if items is None:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal not found.")
    return MealIngredientListResponse(
        data=[MealIngredientItem.model_validate(item) for item in items]
    )


class MealAnalysisError(BaseModel):
    code: str  # AI_WORKER_FAILED | AI_WORKER_TIMEOUT | UNKNOWN
    message: str


class AnalysisJobResponse(BaseModel):
    job_id: str
    status: str
    meal_id: uuid.UUID | None = None
    nutrition_result: dict | None = None
    result: dict | None = None  # alias of nutrition_result; remove after FE migrates
    error: MealAnalysisError | None = None


@router.post(
    "/analyze-photo",
    response_model=AnalysisJobResponse,
    status_code=status.HTTP_202_ACCEPTED,
    responses={400: {"model": ErrorResponse}, 401: {"model": ErrorResponse}},
    summary="Analyze meal photo - starts async job",
)
async def analyze_meal_photo(
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
    name: str | None = Form(default=None),
    image: UploadFile = File(...),
) -> AnalysisJobResponse:
    """Upload meal photo for AI analysis."""
    if not image.filename:
        raise _bad_request("image file is required")

    meal_name = (name or "").strip() or DEFAULT_PHOTO_MEAL_NAME
    image_bytes, content_type, file_ext = await _read_validated_meal_image(image)
    await assert_ai_worker_ready_for_meal_analysis()
    key = f"{current_user.id}/{uuid.uuid4()}.{file_ext}"
    image_url = upload_file(
        bucket=settings.storage_bucket_meals,
        key=key,
        file_bytes=image_bytes,
        content_type=content_type,
    )

    # Create and commit PENDING meal BEFORE enqueuing Celery (RT#9)
    pre_job_id = str(uuid.uuid4())
    meal = await meal_svc.create_meal(
        db=db,
        user_id=current_user.id,
        name=meal_name,
        logged_at=datetime.datetime.now(datetime.timezone.utc),
        image_url=image_url,
    )
    meal.status = MealStatusEnum.PENDING
    meal.job_id = pre_job_id
    await db.commit()

    # Trigger async analysis
    try:
        job = analyze_meal_image.apply_async(
            args=(str(meal.id), image_url),
            task_id=pre_job_id,
        )
    except Exception as exc:
        try:
            await db.execute(delete(Meal).where(Meal.id == meal.id))
            await db.commit()
        except Exception:
            logger.warning("Failed to roll back committed PENDING meal %s after enqueue error", meal.id, exc_info=True)
        _delete_meal_image_object(image_url)
        raise _analysis_enqueue_error() from exc

    enqueued_job_id = getattr(job, "id", None) or pre_job_id
    # Guard status transition so a fast worker's ANALYZED write is never clobbered
    stmt = (
        update(Meal)
        .where(Meal.id == meal.id, Meal.status == MealStatusEnum.PENDING)
        .values(job_id=enqueued_job_id, status=MealStatusEnum.PROCESSING)
    )
    upd = await db.execute(stmt)
    await db.commit()
    if upd.rowcount:
        meal.job_id = enqueued_job_id
        meal.status = MealStatusEnum.PROCESSING

    return AnalysisJobResponse(job_id=enqueued_job_id, status="processing", meal_id=meal.id)


@router.get(
    "/analyze-photo/{job_id}",
    response_model=AnalysisJobResponse,
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Get analysis job status by job_id",
)
async def get_analysis_status_by_job(
    job_id: str,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> AnalysisJobResponse:
    """Get the status of an analysis job by job_id."""
    from app.models.core import Meal

    stmt = select(Meal).where(Meal.job_id == job_id, Meal.user_id == current_user.id)
    meal = (await db.execute(stmt)).scalar_one_or_none()

    if not meal:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Analysis job not found.")

    nutrition_result: dict | None = None
    result: dict | None = None
    error: MealAnalysisError | None = None

    if meal.status == MealStatusEnum.ANALYZED:
        # Strip any accidental __error__ key from success rows
        nr = {k: v for k, v in (meal.nutrition_result or {}).items() if k != "__error__"}
        nutrition_result = nr or None
        result = nutrition_result
    elif meal.status == MealStatusEnum.FAILED:
        raw_err = (meal.nutrition_result or {}).get("__error__")
        if isinstance(raw_err, dict):
            allowed_codes = {"AI_WORKER_FAILED", "AI_WORKER_TIMEOUT", "UNKNOWN"}
            code = raw_err.get("code", "UNKNOWN")
            if code not in allowed_codes:
                code = "UNKNOWN"
            error = MealAnalysisError(
                code=code,
                message=raw_err.get("message", "Analysis failed"),
            )
        else:
            error = MealAnalysisError(code="UNKNOWN", message="Analysis failed")

    return AnalysisJobResponse(
        job_id=job_id,
        status=meal.status.value,
        meal_id=meal.id,
        nutrition_result=nutrition_result,
        result=result,
        error=error,
    )


@router.get(
    "/{meal_id}/analysis-status",
    responses={401: {"model": ErrorResponse}, 404: {"model": ErrorResponse}},
    summary="Get analysis status for a meal",
)
async def get_meal_analysis_status(
    meal_id: uuid.UUID,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> dict:
    """Get the analysis status for a specific meal."""
    status_info = await meal_svc.get_meal_analysis_status(db, current_user.id, meal_id)
    if not status_info:
        raise ApiException(status_code=status.HTTP_404_NOT_FOUND, code="NOT_FOUND", message="Meal not found.")
    return status_info
