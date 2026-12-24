"""SOS alert email endpoint (router prefix `/emergency`).

  POST /sos — email every emergency contact that has an address.
  GET /sos/{client_event_id} — whether those emails really went out.

Requires an authenticated session. Idempotent on `client_event_id` for 24
hours, so the phone's offline outbox can retry freely; at most 3 new alerts
per user every 10 minutes and, by default, 10 emailed alerts per user a day.
"""
from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, BackgroundTasks, Depends, Path, Request, status
from redis.asyncio import Redis
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.core.security import get_current_user
from app.exceptions import ApiException
from app.models.audit import AuditEventTypeEnum
from app.models.core import User
from app.schemas.common import ErrorResponse
from app.schemas.emergency import (
    SosAlertRequest,
    SosAlertResponse,
    SosAlertResult,
    SosDeliveryReportResponse,
)
from app.services import emergency_sos as sos_svc
from app.services.audit import audit

router = APIRouter(prefix="/emergency", tags=["Emergency SOS"])


async def _audit_alert(
    db: AsyncSession,
    request: Request,
    user: User,
    body: SosAlertRequest,
    result: SosAlertResult,
) -> None:
    """Record that an SOS was raised; counts and flags only, never the location."""
    await audit(
        db=db,
        event_type=AuditEventTypeEnum.EMERGENCY_SOS_SENT,
        user_id=user.id,
        request=request,
        details={
            "trigger": body.trigger,
            "delivery": result.delivery,
            "emailed": result.emailed,
            "skipped_no_email": result.skipped_no_email,
            "has_location": body.lat is not None and body.lng is not None,
        },
    )


@router.post(
    "/sos",
    response_model=SosAlertResponse,
    responses={
        401: {"model": ErrorResponse},
        422: {"model": ErrorResponse},
        429: {"model": ErrorResponse},
    },
    summary="Email the caller's emergency contacts about an SOS raised on the phone.",
)
async def send_sos_alert(
    body: SosAlertRequest,
    request: Request,
    background_tasks: BackgroundTasks,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
    redis: Annotated[Redis, Depends(get_redis)],
) -> SosAlertResponse:
    previous = await sos_svc.previous_result(redis, current_user.id, body.client_event_id)
    if previous is not None:
        return SosAlertResponse(data=previous)

    owner_name, contacts = await sos_svc.load_owner(db, current_user)
    recipients, skipped = sos_svc.split_contacts(contacts)
    if not sos_svc.is_smtp_configured():
        # Nothing is claimed, so a retry after SMTP is configured still sends;
        # the attempt itself is audited at most once per event and bounded per user.
        unavailable = SosAlertResult(emailed=0, skipped_no_email=skipped, delivery="unavailable")
        if await sos_svc.should_audit_unavailable(redis, current_user.id, body.client_event_id):
            try:
                await _audit_alert(db, request, current_user, body, unavailable)
            except Exception:
                # Let a retry of this event write the row instead of it being deduped away.
                await sos_svc.forget_unavailable_audit(redis, current_user.id, body.client_event_id)
                raise
        return SosAlertResponse(data=unavailable)
    result = SosAlertResult(
        emailed=len(recipients), skipped_no_email=skipped, delivery="queued"
    )

    if not await sos_svc.claim_event(redis, current_user.id, body.client_event_id, result):
        # A concurrent retry of the same event won the claim and sends the emails.
        stored = await sos_svc.previous_result(redis, current_user.id, body.client_event_id)
        return SosAlertResponse(data=stored or result)

    # From here on, any failure releases the claim (and the rate slot) so the
    # phone's retry of this event sends the alert instead of replaying a result.
    slot_taken = False
    has_recipients = bool(recipients)
    try:
        await sos_svc.take_rate_slot(redis, current_user.id, has_recipients=has_recipients)
        slot_taken = True
        email = None
        if recipients:
            card_url = await sos_svc.verified_card_url(db, current_user.id, body.card_url)
            email = sos_svc.compose_email(owner_name, body, card_url)
        await _audit_alert(db, request, current_user, body, result)
    except sos_svc.SosRateLimited as exc:
        await sos_svc.release_event(redis, current_user.id, body.client_event_id)
        raise ApiException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            code="RATE_LIMITED",
            message="Too many SOS alerts. Please call your contacts directly.",
            details=f"retry_after_s={exc.retry_after_s}",
            headers={"Retry-After": str(exc.retry_after_s)},
        ) from exc
    except Exception:
        await sos_svc.release_event(redis, current_user.id, body.client_event_id)
        if slot_taken:
            await sos_svc.release_rate_slot(redis, current_user.id, has_recipients=has_recipients)
        raise

    if email is not None:
        background_tasks.add_task(
            sos_svc.deliver_and_report,
            redis,
            recipients,
            email,
            user_id=current_user.id,
            client_event_id=body.client_event_id,
        )
    return SosAlertResponse(data=result)


@router.get(
    "/sos/{client_event_id}",
    response_model=SosDeliveryReportResponse,
    responses={
        401: {"model": ErrorResponse},
        404: {"model": ErrorResponse},
        422: {"model": ErrorResponse},
    },
    summary="Whether the emails of an SOS the caller raised really went out.",
)
async def get_sos_delivery(
    client_event_id: Annotated[
        str, Path(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    ],
    current_user: Annotated[User, Depends(get_current_user)],
    redis: Annotated[Redis, Depends(get_redis)],
) -> SosDeliveryReportResponse:
    report = await sos_svc.delivery_report(redis, current_user.id, client_event_id)
    if report is None:
        raise ApiException(
            status_code=status.HTTP_404_NOT_FOUND,
            code="NOT_FOUND",
            message="SOS alert not found.",
        )
    return SosDeliveryReportResponse(data=report)
