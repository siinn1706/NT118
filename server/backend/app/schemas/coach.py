"""Smart Coach nudge contract.

The phone decides WHEN to speak and WHAT about; the server only writes the
wording. Every model forbids extra fields so a calendar title (or any other
free text) sent by mistake is rejected instead of silently reaching the LLM.
"""
from __future__ import annotations

from enum import Enum
from typing import Annotated, Literal

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field

from app.schemas.common import DataResponse


class CoachMoment(str, Enum):
    BEDTIME_WINDDOWN = "BEDTIME_WINDDOWN"
    PRE_EVENT_FUEL = "PRE_EVENT_FUEL"
    HEAT_HYDRATION = "HEAT_HYDRATION"
    HYDRATION_GAP = "HYDRATION_GAP"
    MEAL_BREAKFAST = "MEAL_BREAKFAST"
    MEAL_LUNCH = "MEAL_LUNCH"
    MEAL_DINNER = "MEAL_DINNER"
    MOVE_NUDGE = "MOVE_NUDGE"
    MORNING_BRIEF = "MORNING_BRIEF"
    DAY_RECAP = "DAY_RECAP"
    STEADY = "STEADY"


CoachActionType = Literal["log_water", "log_meal", "open_chat", "walk", "sleep_hygiene", "none"]
CoachSource = Literal["ai", "rule"]
CoachLocale = Literal["vi", "en"]



class CoachFacts(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kcal_left: Annotated[int, Field(ge=-5000, le=10000)] | None = None
    water_ml: Annotated[int, Field(ge=0, le=10000)] | None = None
    water_target_ml: Annotated[int, Field(ge=0, le=10000)] | None = None
    minutes_since_water: Annotated[int, Field(ge=0, le=1440)] | None = None
    steps: Annotated[int, Field(ge=0, le=100000)] | None = None
    step_goal: Annotated[int, Field(ge=0, le=100000)] | None = None
    apparent_temp_c: Annotated[float, Field(ge=-30, le=60)] | None = None
    outdoor_warning: Literal["NONE", "HIGH_AQI", "HIGH_UV", "HIGH_AQI_AND_UV"] = "NONE"
    event_kind: Literal["CLASS", "EXAM", "WORKOUT", "MEETING", "OTHER"] | None = None
    event_starts_in_min: Annotated[int, Field(ge=0, le=180)] | None = None
    event_duration_min: Annotated[int, Field(ge=0, le=720)] | None = None
    meals_logged: list[Literal["BREAKFAST", "LUNCH", "DINNER"]] = Field(default_factory=list, max_length=3)
    indoor_only: bool = False


class CoachNudgeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    moment: CoachMoment
    locale: CoachLocale = "vi"
    # ISO 8601 with offset, e.g. 2026-12-14T06:40:00+07:00. The server stores no
    # timezone, so this is the only basis for "today's meals" and cache TTLs.
    local_datetime: AwareDatetime
    valid_until: AwareDatetime
    facts: CoachFacts = Field(default_factory=CoachFacts)


class CoachNudgeDTO(BaseModel):
    moment: CoachMoment
    title: str = Field(max_length=40)
    body: str = Field(max_length=140)
    action: CoachActionType = "none"
    source: CoachSource
    expires_at: AwareDatetime
    disclaimer: str


class CoachNudgeResponse(DataResponse[CoachNudgeDTO]):
    ...
