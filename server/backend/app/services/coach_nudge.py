"""Smart Coach nudge: one short sentence for a moment the phone already chose.

The phone decides when to speak and what about; the LLM only writes the wording.
Anything that goes wrong (budget, Redis, timeout, unsafe text) degrades to the
rule copy, so the caller always gets a usable nudge.
"""
from __future__ import annotations

import asyncio
import datetime
import hashlib
import json
import logging
import re
import unicodedata
import uuid
from typing import Any

from sqlalchemy import and_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters import redis_client
from app.core.rate_limit import _INCR_WITH_WINDOW_TTL_LUA
from app.models.core import Meal, User
from app.schemas.coach import (
    CoachActionType,
    CoachFacts,
    CoachMoment,
    CoachNudgeDTO,
    CoachNudgeRequest,
)
from app.schemas.dashboard import DashboardAiAdviceEvidenceDTO
from app.services import ai_chat_context, dashboard as dashboard_svc
from app.services.dashboard_ai_advice import (
    _UNSAFE_TEXT_MARKERS,
    _call_ai_worker_health_advice,
    _disclaimer,
    _sanitize_profile,
    contains_unsafe_medical_text,
    normalize_safety_text,
)

_LOGGER = logging.getLogger(__name__)

TITLE_MAX = 40
BODY_MAX = 140
_CACHE_TTL_SECONDS = 45 * 60
_RULE_AFTER_AI_FAILURE_TTL_SECONDS = 10 * 60
_AI_CALL_TIMEOUT_SECONDS = 3.25
_MAX_VALID_WINDOW = datetime.timedelta(hours=24)

# Live LLM budget per user. The route itself is limited separately (30/hour).
_LLM_HOURLY_MAX = 6
_LLM_DAILY_MAX = 12

_ACTION_BY_MOMENT: dict[CoachMoment, CoachActionType] = {
    CoachMoment.BEDTIME_WINDDOWN: "sleep_hygiene",
    CoachMoment.PRE_EVENT_FUEL: "log_meal",
    CoachMoment.HEAT_HYDRATION: "log_water",
    CoachMoment.HYDRATION_GAP: "log_water",
    CoachMoment.MEAL_BREAKFAST: "log_meal",
    CoachMoment.MEAL_LUNCH: "log_meal",
    CoachMoment.MEAL_DINNER: "log_meal",
    CoachMoment.MOVE_NUDGE: "walk",
    CoachMoment.MORNING_BRIEF: "open_chat",
    CoachMoment.DAY_RECAP: "open_chat",
    CoachMoment.STEADY: "none",
}

# ── Output filter ────────────────────────────────────────────────────────────

_URL_RE = re.compile(r"(https?:|www\.|\b[a-z0-9-]+\.(com|vn|net|org|io|app|me|ly)\b)", re.I)
_EMAIL_RE = re.compile(r"\S+@\S+")
_PHONE_RE = re.compile(r"\+?\d[\d\s().-]{5,}\d")
_ISO_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_NUMERIC_RANGE_RE = re.compile(r"^\d{1,3}(?:\.\d{3})+\s*-\s*\d{1,3}(?:\.\d{3})+$")


def normalize_text(value: str) -> str:
    """Lower-case, strip diacritics and map đ→d so 'ngung thuoc' matches 'ngừng thuốc'."""
    return normalize_safety_text(value)


_NORMALIZED_UNSAFE_MARKERS = tuple(normalize_text(marker) for marker in _UNSAFE_TEXT_MARKERS)


def _contains_phone_number(text: str) -> bool:
    for match in _PHONE_RE.finditer(text):
        candidate = match.group(0).strip()
        if _ISO_DATE_RE.fullmatch(candidate) or _NUMERIC_RANGE_RE.fullmatch(candidate):
            continue
        if sum(ch.isdigit() for ch in candidate) >= 8:
            return True
    return False


def is_safe_copy(title: str, body: str) -> bool:
    text = f"{title} {body}"
    if _URL_RE.search(text) or _EMAIL_RE.search(text) or _contains_phone_number(text):
        return False
    return not contains_unsafe_medical_text(text)


def is_valid_copy(title: str, body: str) -> bool:
    return (
        0 < len(title) <= TITLE_MAX
        and 0 < len(body) <= BODY_MAX
        and is_safe_copy(title, body)
    )


# ── Rule fallback ────────────────────────────────────────────────────────────

_RULE_COPY: dict[str, dict[CoachMoment, tuple[str, str]]] = {
    "vi": {
        CoachMoment.BEDTIME_WINDDOWN: ("Sắp đến giờ ngủ", "Hạ ánh sáng, cất điện thoại và thư giãn để dễ vào giấc hơn."),
        CoachMoment.PRE_EVENT_FUEL: ("Ăn nhẹ trước khi đi", "Sắp đến giờ rồi, một bữa nhẹ trước khi đi sẽ giúp bạn đủ sức tập trung."),
        CoachMoment.HEAT_HYDRATION: ("Trời nóng, nhớ uống nước", "Hôm nay khá nóng, hãy uống thêm vài cốc nước để giữ cơ thể đủ nước."),
        CoachMoment.HYDRATION_GAP: ("Đến lúc uống nước", "Đã một lúc bạn chưa uống nước. Làm một cốc nước nhé."),
        CoachMoment.MEAL_BREAKFAST: ("Bữa sáng nhẹ nhàng", "Bắt đầu ngày mới với bữa sáng có đạm và chút rau hoặc trái cây."),
        CoachMoment.MEAL_LUNCH: ("Đến giờ ăn trưa", "Bữa trưa cân bằng gồm cơm vừa phải, đạm và nhiều rau sẽ giữ bạn tỉnh táo."),
        CoachMoment.MEAL_DINNER: ("Gợi ý bữa tối", "Bữa tối nhẹ với cá hoặc đậu phụ và rau là vừa đẹp."),
        CoachMoment.MOVE_NUDGE: ("Đi bộ một chút", "Bước chân hôm nay còn ít, một vòng đi bộ nhẹ sẽ rất tốt."),
        CoachMoment.MORNING_BRIEF: ("Chào buổi sáng", "Một ly nước và vài động tác giãn cơ là khởi đầu ngày mới tuyệt vời."),
        CoachMoment.DAY_RECAP: ("Nhìn lại hôm nay", "Xem nhanh ngày hôm nay và chuẩn bị nhẹ nhàng cho giấc ngủ."),
        CoachMoment.STEADY: ("Mọi thứ đang ổn", "Bạn đang giữ nhịp tốt. Cứ tiếp tục ghi lại thói quen mỗi ngày."),
    },
    "en": {
        CoachMoment.BEDTIME_WINDDOWN: ("Bedtime is near", "Dim the lights, put the phone away and unwind for easier sleep."),
        CoachMoment.PRE_EVENT_FUEL: ("Light bite before you go", "Almost time. A light snack now will help you stay focused."),
        CoachMoment.HEAT_HYDRATION: ("Hot day, drink up", "It is hot today. Have a few extra glasses of water."),
        CoachMoment.HYDRATION_GAP: ("Time for water", "It has been a while since your last drink. Have a glass."),
        CoachMoment.MEAL_BREAKFAST: ("Easy breakfast", "Start the day with protein and some fruit or vegetables."),
        CoachMoment.MEAL_LUNCH: ("Lunch time", "A balanced lunch with protein and plenty of vegetables keeps you sharp."),
        CoachMoment.MEAL_DINNER: ("Dinner idea", "A light dinner with fish or tofu and vegetables fits well."),
        CoachMoment.MOVE_NUDGE: ("Take a short walk", "Steps are low today. A gentle walk will help."),
        CoachMoment.MORNING_BRIEF: ("Good morning", "A glass of water and a light stretch make a great start."),
        CoachMoment.DAY_RECAP: ("Review your day", "Take a quick look at today and ease into the evening."),
        CoachMoment.STEADY: ("All steady", "You are keeping a good rhythm. Keep logging your habits."),
    },
}


def rule_copy(moment: CoachMoment, locale: str, facts: CoachFacts) -> tuple[str, str]:
    table = _RULE_COPY.get(locale, _RULE_COPY["vi"])
    title, body = table[moment]
    if moment is CoachMoment.MEAL_DINNER and facts.kcal_left is not None and facts.kcal_left > 0:
        if locale == "en":
            body = f"About {facts.kcal_left} kcal left today; a light dinner with fish or tofu fits well."
        else:
            body = f"Còn {facts.kcal_left} kcal cho hôm nay, bữa tối nhẹ với cá hoặc đậu phụ và rau là vừa đẹp."
    if moment is CoachMoment.MOVE_NUDGE and facts.indoor_only:
        body = "Ngoài trời đang không tốt, hãy đi lại nhẹ trong nhà." if locale != "en" else "Outdoor air is poor, so keep moving gently indoors."
    return title, body


# ── Cache + budget ───────────────────────────────────────────────────────────


def _round_to(value: float | int | None, step: int) -> int | None:
    if value is None:
        return None
    return int(round(value / step)) * step


def _facts_fingerprint(facts: CoachFacts) -> str:
    rounded = {
        "kcal_left": _round_to(facts.kcal_left, 100),
        "water_ml": _round_to(facts.water_ml, 250),
        "water_target_ml": _round_to(facts.water_target_ml, 250),
        "minutes_since_water": _round_to(facts.minutes_since_water, 30),
        "steps": _round_to(facts.steps, 1000),
        "step_goal": _round_to(facts.step_goal, 1000),
        "apparent_temp_c": _round_to(facts.apparent_temp_c, 1),
        "outdoor_warning": facts.outdoor_warning,
        "event_kind": facts.event_kind,
        "event_starts_in_min": _round_to(facts.event_starts_in_min, 15),
        "event_duration_min": _round_to(facts.event_duration_min, 30),
        "meals_logged": sorted(facts.meals_logged),
        "indoor_only": facts.indoor_only,
    }
    raw = json.dumps(rounded, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(raw.encode()).hexdigest()[:16]


def _cache_key(user_id: uuid.UUID, locale: str, moment: CoachMoment, facts: CoachFacts) -> str:
    return f"ai:coach_nudge:{user_id}:{locale}:{moment.value}:{_facts_fingerprint(facts)}"


async def _read_cache(key: str) -> dict[str, str] | None:
    try:
        redis = await redis_client.get_redis()
        cached = await redis.get(key)
        if not cached:
            return None
        data = json.loads(cached)
        if data.get("source") in ("ai", "rule") and is_valid_copy(str(data.get("title")), str(data.get("body"))):
            return {"title": data["title"], "body": data["body"], "source": data["source"]}
    except Exception as exc:  # noqa: BLE001
        _LOGGER.debug("coach_nudge_cache_read_failed reason=%s", exc)
    return None


async def _write_cache(key: str, title: str, body: str, source: str, ttl_seconds: int) -> None:
    if ttl_seconds <= 0:
        return
    try:
        redis = await redis_client.get_redis()
        payload = json.dumps({"title": title, "body": body, "source": source}, ensure_ascii=False)
        await redis.setex(key, ttl_seconds, payload)
    except Exception as exc:  # noqa: BLE001
        _LOGGER.debug("coach_nudge_cache_write_failed reason=%s", exc)


async def _llm_budget_allows(user_id: uuid.UUID) -> bool:
    """Hourly and daily live-LLM budget. Fails CLOSED: Redis trouble means rule copy."""
    try:
        redis = await redis_client.get_redis()
        for window, limit in ((3600, _LLM_HOURLY_MAX), (86400, _LLM_DAILY_MAX)):
            key = f"rate:coach_nudge_llm:{window}:{user_id}"
            count = int(await redis.eval(_INCR_WITH_WINDOW_TTL_LUA, 1, key, str(window)))
            if count > limit:
                return False
        return True
    except Exception as exc:  # noqa: BLE001
        _LOGGER.warning("coach_nudge_budget_failed reason=%s fallback=rule", exc)
        return False


# ── Server-side context ──────────────────────────────────────────────────────


async def _kcal_eaten_on_local_day(db: AsyncSession, user_id: uuid.UUID, local_now: datetime.datetime) -> int:
    start = datetime.datetime.combine(local_now.date(), datetime.time.min, tzinfo=local_now.tzinfo)
    end = start + datetime.timedelta(days=1)
    rows = (
        await db.execute(
            select(Meal).where(and_(Meal.user_id == user_id, Meal.logged_at >= start, Meal.logged_at < end))
        )
    ).scalars().all()
    return round(dashboard_svc._sum_nutrition_value(list(rows), "calories"))


def _safe_profile(user: User) -> dict[str, Any]:
    try:
        return _sanitize_profile(ai_chat_context._profile_snapshot(user))
    except Exception as exc:  # noqa: BLE001
        _LOGGER.debug("coach_nudge_profile_failed reason=%s", exc)
        return {}


def _evidence(facts: CoachFacts) -> list[DashboardAiAdviceEvidenceDTO]:
    items: list[tuple[str, Any, str | None]] = [
        ("kcal_left", facts.kcal_left, "kcal"),
        ("water_ml", facts.water_ml, "ml"),
        ("water_target_ml", facts.water_target_ml, "ml"),
        ("minutes_since_water", facts.minutes_since_water, "min"),
        ("steps", facts.steps, "steps"),
        ("apparent_temp_c", facts.apparent_temp_c, "C"),
        ("event_kind", facts.event_kind, None),
        ("event_starts_in_min", facts.event_starts_in_min, "min"),
    ]
    return [
        DashboardAiAdviceEvidenceDTO(metric=name, value=value, unit=unit, comparison=None)
        for name, value, unit in items
        if value is not None
    ]


# ── Public entry point ───────────────────────────────────────────────────────


class InvalidCoachWindow(ValueError):
    """valid_until is not after local_datetime, or is more than 24 h away."""


def _build(
    request: CoachNudgeRequest, title: str, body: str, source: str
) -> CoachNudgeDTO:
    return CoachNudgeDTO(
        moment=request.moment,
        title=title,
        body=body,
        action=_ACTION_BY_MOMENT[request.moment],
        source=source,  # type: ignore[arg-type]
        expires_at=request.valid_until,
        disclaimer=_disclaimer(request.locale),
    )


async def get_coach_nudge(*, db: AsyncSession, user: User, request: CoachNudgeRequest) -> CoachNudgeDTO:
    window = request.valid_until - request.local_datetime
    if window <= datetime.timedelta(0) or window > _MAX_VALID_WINDOW:
        raise InvalidCoachWindow("valid_until must be within 24 hours after local_datetime")

    ttl = min(_CACHE_TTL_SECONDS, int(window.total_seconds()))
    key = _cache_key(user.id, request.locale, request.moment, request.facts)

    cached = await _read_cache(key)
    if cached is not None:
        return _build(request, cached["title"], cached["body"], cached["source"])

    fallback_title, fallback_body = rule_copy(request.moment, request.locale, request.facts)

    if not await _llm_budget_allows(user.id):
        return _build(request, fallback_title, fallback_body, "rule")

    try:
        kcal_eaten = await _kcal_eaten_on_local_day(db, user.id, request.local_datetime)
        context = {
            "profile": _safe_profile(user),
            "kcal_eaten_today": kcal_eaten,
            "local_hour": request.local_datetime.hour,
        }
        raw = await asyncio.wait_for(
            _call_ai_worker_health_advice(
                context=context,
                signal=request.moment.value,
                evidence=_evidence(request.facts),
                rag_context={},
                locale=request.locale,
                surface="coach",
            ),
            timeout=_AI_CALL_TIMEOUT_SECONDS,
        )
        payload = raw.get("advice") if isinstance(raw.get("advice"), dict) else raw
        title = " ".join(str(payload.get("title") or "").split())
        body = " ".join(str(payload.get("body") or "").split())
        if not is_valid_copy(title, body):
            raise ValueError("coach copy failed validation")
    except Exception as exc:  # noqa: BLE001
        _LOGGER.warning("coach_nudge_ai_failed moment=%s reason=%s fallback=rule", request.moment.value, exc)
        await _write_cache(key, fallback_title, fallback_body, "rule", min(ttl, _RULE_AFTER_AI_FAILURE_TTL_SECONDS))
        return _build(request, fallback_title, fallback_body, "rule")

    await _write_cache(key, title, body, "ai", ttl)
    return _build(request, title, body, "ai")
