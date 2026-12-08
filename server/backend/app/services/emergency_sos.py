"""SOS alert emails to the owner's emergency contacts.

The phone sends an SMS itself; this service covers the email half of the
alert. Contacts come from `user_profiles.emergency_contacts`, and only those
with an email address are written to. Nothing here stores the alert: Redis
keeps the per-event result (for idempotent retries), the rate-limit bucket and
the email budgets, and the audit log records that an alert went out without any location.
"""
from __future__ import annotations

import datetime
import html
import json
import logging
import uuid
from dataclasses import dataclass
from typing import Any, Optional
from zoneinfo import ZoneInfo

from redis.asyncio import Redis
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters import email_client
from app.core.config import settings
from app.models.core import User, UserProfile
from app.schemas.emergency import SosAlertRequest, SosAlertResult
from app.services import emergency_profile as emergency_svc

logger = logging.getLogger(__name__)

RATE_LIMIT_MAX = 3
# Contacts are typed by the account owner and never confirmed, so one alert
# writes to a handful of them at most; the rate limit counts alerts, not emails.
MAX_RECIPIENTS = 5
RATE_LIMIT_WINDOW_S = 10 * 60
IDEMPOTENCY_TTL_S = 24 * 60 * 60
DISPLAY_TZ = ZoneInfo("Asia/Ho_Chi_Minh")

_RATE_KEY = "rl:emerg:sos:{user_id}"
_EVENT_KEY = "emerg:sos:{user_id}:{event_id}"
# Email budgets, separate from the alert rate limit: contacts are never
# confirmed, so these caps bound how much mail one account, and the whole
# system, can send to arbitrary addresses. The phone's SMS is not counted.
_USER_EMAIL_KEY = "rl:emerg:sos:email:user:{user_id}"
_GLOBAL_EMAIL_KEY = "rl:emerg:sos:email:global"
USER_EMAIL_WINDOW_S = 24 * 60 * 60
GLOBAL_EMAIL_WINDOW_S = 60 * 60

# Each script runs atomically in Redis, so a counter is never left without its
# window TTL (a counter with no TTL would lock the user out of SOS for good).
# A key found without a TTL, e.g. left by an older non-atomic version, gets one.
_TAKE_SLOT_LUA = """
local c = redis.call('INCR', KEYS[1])
if c == 1 or redis.call('TTL', KEYS[1]) < 0 then
  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
end
if c > tonumber(ARGV[2]) then
  redis.call('DECR', KEYS[1])
  return -redis.call('TTL', KEYS[1])
end
return c
"""

# Gives back up to ARGV[1] units, only while the window is still open: once the
# key has expired there is nothing to give back, and DECRBY would recreate it
# without a TTL.
_RELEASE_LUA = """
for i, key in ipairs(KEYS) do
  if redis.call('EXISTS', key) == 1 then
    redis.call('DECRBY', key, tonumber(ARGV[1]))
  end
end
return 0
"""

# Grants up to ARGV[1] emails within both the per-user (ARGV[2] per ARGV[3] s)
# and the global (ARGV[4] per ARGV[5] s) budgets, and returns how many it granted.
_TAKE_EMAIL_BUDGET_LUA = """
local want = tonumber(ARGV[1])
local user_left = tonumber(ARGV[2]) - tonumber(redis.call('GET', KEYS[1]) or '0')
local global_left = tonumber(ARGV[4]) - tonumber(redis.call('GET', KEYS[2]) or '0')
local grant = math.max(0, math.min(want, user_left, global_left))
if grant > 0 then
  redis.call('INCRBY', KEYS[1], grant)
  if redis.call('TTL', KEYS[1]) < 0 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[3])) end
  redis.call('INCRBY', KEYS[2], grant)
  if redis.call('TTL', KEYS[2]) < 0 then redis.call('EXPIRE', KEYS[2], tonumber(ARGV[5])) end
end
return grant
"""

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


async def update_result(
    redis: Redis, user_id: uuid.UUID, client_event_id: str, result: SosAlertResult
) -> None:
    """Replace the result stored by `claim_event`, so retries replay the final counts."""
    await redis.set(
        event_key(user_id, client_event_id),
        result.model_dump_json(),
        xx=True,
        ex=IDEMPOTENCY_TTL_S,
    )


async def release_event(redis: Redis, user_id: uuid.UUID, client_event_id: str) -> None:
    """Forget a claimed event whose alert did not go out, so a retry sends it."""
    await redis.delete(event_key(user_id, client_event_id))


async def take_rate_slot(redis: Redis, user_id: uuid.UUID) -> None:
    """Count one new alert; raise SosRateLimited (without counting it) past the limit."""
    key = _RATE_KEY.format(user_id=user_id)
    outcome = int(
        await redis.eval(_TAKE_SLOT_LUA, 1, key, str(RATE_LIMIT_WINDOW_S), str(RATE_LIMIT_MAX))
    )
    if outcome <= 0:
        # The script returns minus the remaining window when the limit is reached.
        raise SosRateLimited(max(1, -outcome))


async def release_rate_slot(redis: Redis, user_id: uuid.UUID) -> None:
    await redis.eval(_RELEASE_LUA, 1, _RATE_KEY.format(user_id=user_id), "1")


def _email_keys(user_id: uuid.UUID) -> tuple[str, str]:
    return _USER_EMAIL_KEY.format(user_id=user_id), _GLOBAL_EMAIL_KEY


async def take_email_budget(redis: Redis, user_id: uuid.UUID, wanted: int) -> int:
    """How many of `wanted` SOS emails may go out now; that many are counted."""
    if wanted <= 0:
        return 0
    user_key, global_key = _email_keys(user_id)
    granted = await redis.eval(
        _TAKE_EMAIL_BUDGET_LUA,
        2,
        user_key,
        global_key,
        str(wanted),
        str(settings.sos_email_daily_cap_per_user),
        str(USER_EMAIL_WINDOW_S),
        str(settings.sos_email_hourly_cap_global),
        str(GLOBAL_EMAIL_WINDOW_S),
    )
    granted = max(0, min(wanted, int(granted)))
    if granted < wanted:
        logger.warning("SOS email cap reached: %d of %d emails withheld", wanted - granted, wanted)
    return granted


async def release_email_budget(redis: Redis, user_id: uuid.UUID, count: int) -> None:
    """Give back emails counted for an alert that did not go out."""
    if count <= 0:
        return
    await redis.eval(_RELEASE_LUA, 2, *_email_keys(user_id), str(count))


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
    # One line: a line break in the name would be rejected as a header in the subject.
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
        subject=f"[SOS] {owner_name} cần hỗ trợ",
        text_body="\n".join(lines),
        html_body=html_body,
    )


def deliver(recipients: list[SosRecipient], email: SosEmail) -> None:
    """Send one email per contact. Runs as a background task; one failure does not stop the rest."""
    for index, recipient in enumerate(recipients):
        try:
            email_client.send_email(recipient.email, email.subject, email.text_body, email.html_body)
        except Exception as exc:  # noqa: BLE001 - log and keep alerting the other contacts
            # SMTP errors quote the address, so only the error type is logged.
            logger.warning("SOS email to emergency contact #%d failed: %s", index, type(exc).__name__)
