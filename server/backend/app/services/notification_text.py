"""Text of the notifications the server writes, in the language of the reader."""
from __future__ import annotations

import datetime
import uuid

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import Session

from app.models.core import UserPreference

DEFAULT_LOCALE = "vi"

# key -> locale -> (title, body)
_TEXT: dict[str, dict[str, tuple[str, str]]] = {
    "friend_request_received": {
        "en": ("New friend request", "{name} sent you a friend request."),
        "vi": ("Lời mời kết bạn mới", "{name} đã gửi cho bạn lời mời kết bạn."),
    },
    "friend_request_accepted": {
        "en": ("Friend request accepted", "{name} accepted your friend request."),
        "vi": ("Đã chấp nhận lời mời kết bạn", "{name} đã chấp nhận lời mời kết bạn của bạn."),
    },
    "account_deletion_scheduled": {
        "en": (
            "Your account is scheduled for deletion",
            "You can restore your account at any time within the next 30 days "
            "by signing in and choosing 'Restore account'.",
        ),
        "vi": (
            "Tài khoản của bạn sắp bị xoá",
            "Trong 30 ngày tới, bạn có thể khôi phục tài khoản bất cứ lúc nào "
            "bằng cách đăng nhập và chọn khôi phục.",
        ),
    },
    "emergency_card_scanned_heavily": {
        "en": (
            "Emergency QR card scanned heavily",
            "Your emergency card '{label}' has been scanned {count}+ times. If this is unexpected, "
            "review the access log and revoke the card.",
        ),
        "vi": (
            "Thẻ QR khẩn cấp bị quét nhiều lần",
            "Thẻ khẩn cấp '{label}' đã bị quét hơn {count} lần. Nếu bạn thấy bất thường, "
            "hãy xem nhật ký truy cập và thu hồi thẻ.",
        ),
    },
    "data_export_ready": {
        "en": ("Your data export is ready", "Your archive ({size_kb} KB) is available for the next 24 hours."),
        "vi": ("Dữ liệu của bạn đã sẵn sàng", "Tệp dữ liệu ({size_kb} KB) tải được trong 24 giờ tới."),
    },
    "report_pdf_ready": {
        "en": (
            "Your PDF report is ready",
            "Your {days}-day health report ({size_kb} KB) is ready. The download link expires in 24 hours.",
        ),
        "vi": (
            "Báo cáo PDF đã sẵn sàng",
            "Báo cáo sức khoẻ {days} ngày ({size_kb} KB) đã xong. Đường dẫn tải hết hạn sau 24 giờ.",
        ),
    },
    "refill_due": {
        "en": ("Refill due soon", "{plan}: about {days} day(s) of supply remaining."),
        "vi": ("Sắp hết thuốc", "{plan}: còn đủ dùng khoảng {days} ngày."),
    },
    "refill_overdue": {
        "en": ("Refill overdue", "{plan}: supply exhausted. Refill before your next dose."),
        "vi": ("Đã hết thuốc", "{plan}: đã hết thuốc. Hãy mua thêm trước liều kế tiếp."),
    },
    "review_due": {
        "en": ("Review due soon", "It's almost time to review {plan} with your doctor (due {date})."),
        "vi": ("Sắp đến hạn tái khám", "Sắp đến lúc xem lại {plan} với bác sĩ (hạn {date})."),
    },
}

_REMINDER_BODY = {"en": "Time for: {title}", "vi": "Đến giờ: {title}"}


def _known(locale: str | None) -> str:
    return locale if locale in ("en", "vi") else DEFAULT_LOCALE


def notification_text(key: str, locale: str | None, **values: object) -> dict[str, str]:
    """`title` and `body`, ready to be passed to a notification."""
    title, body = _TEXT[key][_known(locale)]
    return {"title": title, "body": body.format(**values)}


def notification_titles(key: str) -> list[str]:
    """The title in every language, to recognise a notification already sent."""
    return [title for title, _ in _TEXT[key].values()]


def reminder_body(title: str, locale: str | None) -> str:
    return _REMINDER_BODY[_known(locale)].format(title=title)


def local_date_text(day: datetime.date, locale: str | None) -> str:
    return day.strftime("%d/%m/%Y") if _known(locale) == "vi" else day.isoformat()


async def recipient_locale(db: AsyncSession, user_id: uuid.UUID) -> str:
    locale = (
        await db.execute(select(UserPreference.locale).where(UserPreference.user_id == user_id))
    ).scalar_one_or_none()
    return _known(locale)


def recipient_locale_sync(db: Session, user_id: uuid.UUID) -> str:
    """For Celery tasks, which hold a synchronous session."""
    return _known(
        db.execute(select(UserPreference.locale).where(UserPreference.user_id == user_id)).scalar_one_or_none()
    )
