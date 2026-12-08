"""SOS alert email endpoint (router prefix `/emergency`).

  POST /sos — email every emergency contact that has an address.

Requires an authenticated session. Idempotent on `client_event_id` for 24
hours, so the phone's offline outbox can retry freely; at most 3 new alerts
per user every 10 minutes.

Emails are also capped per account per day and system-wide per hour
(`SOS_EMAIL_DAILY_CAP_PER_USER`, `SOS_EMAIL_HOURLY_CAP_GLOBAL`). Past a cap the
request still succeeds with fewer emails, so the phone's SMS path never waits
on it. `emailed` counts the emails queued for sending when the response is
built; they go out in a background task after it, and a delivery failure is
only logged.
"""
from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, BackgroundTasks, Depends, Request, status
from redis.asyncio import Redis
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import get_db
from app.adapters.redis_client import get_redis
from app.core.security import get_current_user
from app.exceptions import ApiException
from app.models.audit import AuditEventTypeEnum
from app.models.core import User
from app.schemas.common import ErrorResponse
from app.schemas.emergency import SosAlertRequest, SosAlertResponse, SosAlertResult
from app.services import emergency_sos as sos_svc
from app.services.audit import audit

router = APIRouter(prefix="/emergency", tags=["Emergency SOS"])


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
    result = SosAlertResult(emailed=len(recipients), skipped_no_email=skipped)

    if not await sos_svc.claim_event(redis, current_user.id, body.client_event_id, result):
        # A concurrent retry of the same event won the claim and sends the emails.
        stored = await sos_svc.previous_result(redis, current_user.id, body.client_event_id)
        return SosAlertResponse(data=stored or result)

    # From here on, any failure releases the claim (and the rate slot and email
    # budget) so the phone's retry of this event sends the alert instead of
    # replaying a result.
    slot_taken = False
    budget = 0
    try:
        await sos_svc.take_rate_slot(redis, current_user.id)
        slot_taken = True
        budget = await sos_svc.take_email_budget(redis, current_user.id, len(recipients))
        capped = len(recipients) - budget
        if capped:
            recipients = recipients[:budget]
            result = SosAlertResult(emailed=budget, skipped_no_email=skipped)
            await sos_svc.update_result(redis, current_user.id, body.client_event_id, result)
        email = None
        if recipients:
            card_url = await sos_svc.verified_card_url(db, current_user.id, body.card_url)
            email = sos_svc.compose_email(owner_name, body, card_url)
        await audit(
            db=db,
            event_type=AuditEventTypeEnum.EMERGENCY_SOS_SENT,
            user_id=current_user.id,
            request=request,
            details={
                "trigger": body.trigger,
                "emailed": result.emailed,
                "skipped_no_email": result.skipped_no_email,
                "capped_emails": capped,
                "has_location": body.lat is not None and body.lng is not None,
            },
        )
    except sos_svc.SosRateLimited as exc:
        await sos_svc.release_event(redis, current_user.id, body.client_event_id)
        raise ApiException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            code="RATE_LIMITED",
            message="Too many SOS alerts. Please call your contacts directly.",
            details=f"retry_after_s={exc.retry_after_s}",
        ) from exc
    except Exception:
        await sos_svc.release_event(redis, current_user.id, body.client_event_id)
        if slot_taken:
            await sos_svc.release_rate_slot(redis, current_user.id)
        await sos_svc.release_email_budget(redis, current_user.id, budget)
        raise

    if email is not None:
        background_tasks.add_task(sos_svc.deliver, recipients, email)
    return SosAlertResponse(data=result)
