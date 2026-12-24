"""SOS alert emails to the owner's emergency contacts.

The phone sends an SMS itself; this service covers the email half of the
alert. Contacts come from `user_profiles.emergency_contacts`, and only those
with an email address are written to. Nothing here stores the alert: Redis
keeps the per-event result (for idempotent retries) and the rate-limit bucket,
and the audit log records that an alert went out without any location.
"""
from __future__ import annotations

import datetime
import html
import json
import logging
import time
import uuid
from dataclasses import dataclass
from typing import Any, Optional
from zoneinfo import ZoneInfo

from fastapi.concurrency import run_in_threadpool
from redis.asyncio import Redis
from redis.exceptions import RedisError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters import email_client
from app.core.config import settings
from app.core.rate_limit import release_window_quota, take_window_quota
from app.models.core import User, UserProfile
from app.schemas.emergency import SosAlertRequest, SosAlertResult, SosDeliveryReport
from app.services import emergency_profile as emergency_svc

logger = logging.getLogger(__name__)

RATE_LIMIT_MAX = 3
# Contacts are typed by the account owner and never confirmed, so one alert
# writes to a handful of them at most.
MAX_RECIPIENTS = 5
RATE_LIMIT_WINDOW_S = 10 * 60
DAILY_WINDOW_S = 24 * 60 * 60
GLOBAL_HOURLY_WINDOW_S = 60 * 60
IDEMPOTENCY_TTL_S = 24 * 60 * 60
DISPLAY_TZ = ZoneInfo("Asia/Ho_Chi_Minh")
SOS_EMAIL_SUBJECT = "[SOS] Liên hệ khẩn cấp HealthOS cần hỗ trợ"

_RATE_KEY = "rl:emerg:sos:{user_id}"
_USER_DAILY_KEY = "rl:emerg:sos:daily:{user_id}"
_GLOBAL_HOURLY_KEY = "rl:emerg:sos:global:hourly"
_EVENT_KEY = "emerg:sos:{user_id}:{event_id}"
_DELIVERY_KEY = "emerg:sos:delivery:{user_id}:{event_id}"
_UNAVAIL_AUDIT_KEY = "emerg:sos:unavail:{user_id}:{event_id}"
_UNAVAIL_RATE_KEY = "rl:emerg:sos:unavail:{user_id}"
UNAVAIL_DEDUPE_TTL_S = 10 * 60
UNAVAIL_RATE_MAX = 10
UNAVAIL_RATE_WINDOW_S = 10 * 60
DELIVERY_BACKOFF_S = (2, 8)

_TRIGGER_TEXT = {
    "fall": "Điện thoại phát hiện một cú ngã và người dùng không hủy cảnh báo.",
    "manual": "Người dùng đã bấm nút SOS trên điện thoại.",
}


@dataclass(frozen=True)
class SosRecipient:
    name: str
    email: str


@dataclass(frozen=True)
class SosEmail:
    subject: str
    text_body: str
    html_body: str


class SosRateLimited(Exception):
    def __init__(self, retry_after_s: int) -> None:
        super().__init__("Too many SOS alerts")
        self.retry_after_s = retry_after_s


def event_key(user_id: uuid.UUID, client_event_id: str) -> str:
    return _EVENT_KEY.format(user_id=user_id, event_id=client_event_id)


def is_smtp_configured() -> bool:
    """Return True when the email adapter has SMTP credentials configured."""
    return email_client.is_smtp_configured()


async def previous_result(
    redis: Redis, user_id: uuid.UUID, client_event_id: str
) -> Optional[SosAlertResult]:
    raw = await redis.get(event_key(user_id, client_event_id))
    if raw is None:
        return None
    if isinstance(raw, bytes):
        raw = raw.decode()
    return SosAlertResult.model_validate(json.loads(raw))


async def claim_event(
    redis: Redis, user_id: uuid.UUID, client_event_id: str, result: SosAlertResult
) -> bool:
    """Record the result for this event; False when another request already did."""
    stored = await redis.set(
        event_key(user_id, client_event_id),
        result.model_dump_json(),
        nx=True,
        ex=IDEMPOTENCY_TTL_S,
    )
    return bool(stored)


async def release_event(redis: Redis, user_id: uuid.UUID, client_event_id: str) -> None:
    """Forget a claimed event whose alert did not go out, so a retry sends it."""
    await redis.delete(event_key(user_id, client_event_id))


def summarize_delivery(counts: dict[str, int]) -> SosDeliveryReport:
    """Turn `deliver`'s counts into the state shown to the owner."""
    sent, failed, maybe_sent = counts["sent"], counts["failed"], counts["maybe_sent"]
    if failed == 0 and maybe_sent == 0:
        state = "sent"
    elif sent == 0 and maybe_sent == 0:
        state = "failed"
    else:
        state = "unconfirmed"
    return SosDeliveryReport(state=state, sent=sent, failed=failed, maybe_sent=maybe_sent)


async def delivery_report(
    redis: Redis, user_id: uuid.UUID, client_event_id: str
) -> Optional[SosDeliveryReport]:
    """The delivery outcome of an accepted SOS; None when no such event was accepted."""
    accepted = await previous_result(redis, user_id, client_event_id)
    if accepted is None:
        return None
    if accepted.emailed == 0:
        return SosDeliveryReport(state="skipped")
    raw = await redis.get(_DELIVERY_KEY.format(user_id=user_id, event_id=client_event_id))
    if raw is None:
        return SosDeliveryReport(state="pending")
    return SosDeliveryReport.model_validate_json(raw)


async def deliver_and_report(
    redis: Redis,
    recipients: list[SosRecipient],
    email: SosEmail,
    *,
    user_id: uuid.UUID,
    client_event_id: str,
) -> None:
    """Send the emails, then keep the real outcome for `delivery_report`."""
    counts = await run_in_threadpool(
        deliver, recipients, email, user_id=user_id, client_event_id=client_event_id
    )
    try:
        await redis.set(
            _DELIVERY_KEY.format(user_id=user_id, event_id=client_event_id),
            summarize_delivery(counts).model_dump_json(),
            ex=IDEMPOTENCY_TTL_S,
        )
    except RedisError as exc:
        # The phone keeps showing "not confirmed", which is all it can know then.
        logger.warning(
            "SOS delivery outcome not stored for event %s: %s", client_event_id, type(exc).__name__
        )


async def take_rate_slot(
    redis: Redis, user_id: uuid.UUID, *, has_recipients: bool = False
) -> None:
    """Enforce the per-user burst, per-user daily and global hourly SOS limits.

    Every limit counts alerts (one per accepted SOS event), never emails, so a
    user with five contacts gets the same number of alerts as a user with one.
    The daily and global caps only apply to alerts that email someone. A
    user's first alert in their 24 h window is never rejected by the global
    cap, so a flood from other accounts cannot block someone's first real SOS;
    it is still counted toward the global total.

    Raises SosRateLimited without leaving partial increments on earlier buckets
    when any limit is exceeded.
    """
    burst_key = _RATE_KEY.format(user_id=user_id)
    burst = await take_window_quota(
        redis, burst_key, max_count=RATE_LIMIT_MAX, window_seconds=RATE_LIMIT_WINDOW_S
    )
    if not burst.allowed:
        raise SosRateLimited(burst.retry_after_s)

    if not has_recipients:
        return

    daily_key = _USER_DAILY_KEY.format(user_id=user_id)
    daily = await take_window_quota(
        redis,
        daily_key,
        max_count=settings.sos_daily_alert_cap,
        window_seconds=DAILY_WINDOW_S,
    )
    if not daily.allowed:
        await release_window_quota(redis, burst_key)
        raise SosRateLimited(daily.retry_after_s)

    first_alert_today = daily.count == 1
    global_quota = await take_window_quota(
        redis,
        _GLOBAL_HOURLY_KEY,
        max_count=None if first_alert_today else settings.sos_global_hourly_alert_cap,
        window_seconds=GLOBAL_HOURLY_WINDOW_S,
    )
    if not global_quota.allowed:
        await release_window_quota(redis, daily_key)
        await release_window_quota(redis, burst_key)
        raise SosRateLimited(global_quota.retry_after_s)


async def release_rate_slot(
    redis: Redis, user_id: uuid.UUID, *, has_recipients: bool = False
) -> None:
    """Return the slots taken by `take_rate_slot` for an alert that did not go out."""
    await release_window_quota(redis, _RATE_KEY.format(user_id=user_id))
    if has_recipients:
        await release_window_quota(redis, _USER_DAILY_KEY.format(user_id=user_id))
        await release_window_quota(redis, _GLOBAL_HOURLY_KEY)


async def should_audit_unavailable(
    redis: Redis, user_id: uuid.UUID, client_event_id: str
) -> bool:
    """Dedupe and rate-limit audit rows on the SMTP-unavailable path without claiming."""
    dedupe_key = _UNAVAIL_AUDIT_KEY.format(user_id=user_id, event_id=client_event_id)
    first = await redis.set(dedupe_key, "1", nx=True, ex=UNAVAIL_DEDUPE_TTL_S)
    if not first:
        return False
    quota = await take_window_quota(
        redis,
        _UNAVAIL_RATE_KEY.format(user_id=user_id),
        max_count=UNAVAIL_RATE_MAX,
        window_seconds=UNAVAIL_RATE_WINDOW_S,
    )
    return bool(quota.allowed)


async def forget_unavailable_audit(
    redis: Redis, user_id: uuid.UUID, client_event_id: str
) -> None:
    """Undo `should_audit_unavailable`'s dedupe mark when the audit row could not be written."""
    await redis.delete(_UNAVAIL_AUDIT_KEY.format(user_id=user_id, event_id=client_event_id))


def split_contacts(contacts: Optional[list[dict[str, Any]]]) -> tuple[list[SosRecipient], int]:
    """Contacts with an email (at most MAX_RECIPIENTS), and how many were skipped for having none."""
    recipients: list[SosRecipient] = []
    skipped = 0
    seen: set[str] = set()
    for contact in contacts or []:
        if not isinstance(contact, dict):
            continue
        email = str(contact.get("email") or "").strip()
        if not email or "@" not in email:
            skipped += 1
            continue
        if email.lower() in seen or len(recipients) >= MAX_RECIPIENTS:
            continue
        seen.add(email.lower())
        name = str(contact.get("name") or "").strip() or email
        recipients.append(SosRecipient(name=name, email=email))
    return recipients, skipped


async def load_owner(
    db: AsyncSession, user: User
) -> tuple[str, Optional[list[dict[str, Any]]]]:
    """The name to put in the alert and the stored emergency contacts."""
    profile = (
        await db.execute(select(UserProfile).where(UserProfile.user_id == user.id))
    ).scalar_one_or_none()
    name = (profile.full_name if profile else "") or getattr(user, "display_name", "") or user.username
    return name.strip(), profile.emergency_contacts if profile else None


async def verified_card_url(
    db: AsyncSession, user_id: uuid.UUID, card_url: Optional[str]
) -> Optional[str]:
    """`card_url` when it is this app's share URL for an active token of the user."""
    if not card_url:
        return None
    prefix = f"{settings.app_url.rstrip('/')}/e/"
    if not card_url.startswith(prefix):
        return None
    token = await emergency_svc.lookup_active_token(db, plaintext_token=card_url[len(prefix):])
    if token is None or token.user_id != user_id:
        return None
    return card_url


def maps_url(lat: float, lng: float) -> str:
    return f"https://maps.google.com/?q={lat:.6f},{lng:.6f}"


def compose_email(
    owner_name: str, body: SosAlertRequest, card_url: Optional[str]
) -> SosEmail:
    owner_name = " ".join(owner_name.split())
    occurred = body.occurred_at
    if occurred.tzinfo is None:
        occurred = occurred.replace(tzinfo=datetime.timezone.utc)
    when = occurred.astimezone(DISPLAY_TZ).strftime("%H:%M ngày %d/%m/%Y")
    reason = _TRIGGER_TEXT[body.trigger]

    lines = [
        f"{owner_name} cần hỗ trợ khẩn cấp.",
        "",
        reason,
        f"Thời điểm: {when} (giờ Việt Nam).",
    ]
    if body.lat is not None and body.lng is not None:
        location = maps_url(body.lat, body.lng)
        accuracy = f" (sai số khoảng {round(body.accuracy_m)} m)" if body.accuracy_m is not None else ""
        lines.append(f"Vị trí: {location}{accuracy}")
    else:
        location = None
        lines.append("Vị trí: điện thoại chưa lấy được vị trí.")
    if card_url:
        lines.append(f"Thẻ y tế khẩn cấp: {card_url}")
    lines += [
        "",
        "Hãy gọi cho người này ngay. Nếu không liên lạc được, gọi cấp cứu 115.",
        "",
        "Email này được HealthOS gửi tự động vì bạn là liên hệ khẩn cấp của người dùng.",
    ]

    name_html = html.escape(owner_name)
    rows = [
        f"<p>{html.escape(reason)}</p>",
        f"<p><strong>Thời điểm:</strong> {when} (giờ Việt Nam)</p>",
    ]
    if location:
        accuracy_html = (
            f" (sai số khoảng {round(body.accuracy_m)} m)" if body.accuracy_m is not None else ""
        )
        rows.append(
            f'<p><strong>Vị trí:</strong> <a href="{html.escape(location)}">Mở bản đồ</a>{accuracy_html}</p>'
        )
    else:
        rows.append("<p><strong>Vị trí:</strong> điện thoại chưa lấy được vị trí.</p>")
    if card_url:
        rows.append(
            f'<p><strong>Thẻ y tế khẩn cấp:</strong> <a href="{html.escape(card_url)}">Xem thẻ</a></p>'
        )
    html_body = f"""
<!DOCTYPE html>
<html>
  <head><meta charset="utf-8"></head>
  <body style="font-family: Arial, sans-serif; line-height: 1.6; color: #111827;">
    <div style="max-width: 600px; margin: 0 auto; padding: 20px;">
      <h2 style="color: #b91c1c; margin: 0 0 16px 0;">{name_html} cần hỗ trợ khẩn cấp</h2>
      {"".join(rows)}
      <p><strong>Hãy gọi cho người này ngay.</strong> Nếu không liên lạc được, gọi cấp cứu 115.</p>
      <hr style="border: none; border-top: 1px solid #e5e7eb; margin: 28px 0;">
      <p style="font-size: 12px; color: #6b7280;">Email này được HealthOS gửi tự động vì bạn là liên hệ khẩn cấp của người dùng.</p>
    </div>
  </body>
</html>
""".strip()

    return SosEmail(
        subject=SOS_EMAIL_SUBJECT,
        text_body="\n".join(lines),
        html_body=html_body,
    )


def _record_delivery_audit(
    user_id: uuid.UUID,
    client_event_id: str | None,
    *,
    sent: int,
    failed: int,
    maybe_sent: int,
) -> None:
    """Best-effort sync audit row recording real delivery outcomes per event."""
    try:
        from app.adapters.database import get_sync_db_context
        from app.models.audit import AuditEventTypeEnum, AuditLog

        with get_sync_db_context() as db:
            db.add(
                AuditLog(
                    user_id=user_id,
                    event_type=AuditEventTypeEnum.EMERGENCY_SOS_SENT,
                    details={
                        "phase": "delivery",
                        "client_event_id": client_event_id,
                        "sent": sent,
                        "failed": failed,
                        "maybe_sent": maybe_sent,
                    },
                )
            )
    except Exception as exc:  # noqa: BLE001 - never fail delivery over the audit row
        logger.warning(
            "SOS delivery audit not recorded for event %s: %s", client_event_id, type(exc).__name__
        )


def deliver(
    recipients: list[SosRecipient],
    email: SosEmail,
    *,
    user_id: uuid.UUID | None = None,
    client_event_id: str | None = None,
) -> dict[str, int]:
    """Send one email per contact with bounded retries on pre-DATA failures only."""
    sent = 0
    failed = 0
    maybe_sent = 0
    max_attempts = len(DELIVERY_BACKOFF_S) + 1

    for index, recipient in enumerate(recipients):
        for attempt in range(max_attempts):
            try:
                email_client.send_email(
                    recipient.email,
                    email.subject,
                    email.text_body,
                    email.html_body,
                )
                sent += 1
                break
            except email_client.SmtpPreDataError as exc:
                if attempt < len(DELIVERY_BACKOFF_S):
                    time.sleep(DELIVERY_BACKOFF_S[attempt])
                    continue
                failed += 1
                logger.warning(
                    "SOS email to emergency contact #%d failed before DATA: %s",
                    index,
                    type(exc).__name__,
                )
            except email_client.SmtpPostDataError as exc:
                maybe_sent += 1
                logger.warning(
                    "SOS email to emergency contact #%d maybe sent (error after DATA): %s",
                    index,
                    type(exc).__name__,
                )
                break
            except Exception as exc:  # noqa: BLE001 - log and keep alerting the other contacts
                # SMTP errors quote the address, so only the error type is logged.
                failed += 1
                logger.warning(
                    "SOS email to emergency contact #%d failed: %s",
                    index,
                    type(exc).__name__,
                )
                break

    logger.info(
        "SOS email delivery summary event=%s sent=%d failed=%d maybe_sent=%d",
        client_event_id,
        sent,
        failed,
        maybe_sent,
    )
    if user_id is not None:
        _record_delivery_audit(
            user_id,
            client_event_id,
            sent=sent,
            failed=failed,
            maybe_sent=maybe_sent,
        )
    return {"sent": sent, "failed": failed, "maybe_sent": maybe_sent}
