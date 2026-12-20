"""Pydantic schemas for user preferences."""
from __future__ import annotations

import re
from typing import Literal, Optional

from pydantic import BaseModel, Field, field_validator

from app.schemas.common import DataResponse
from app.schemas.leaderboard import LeaderboardVisibility

# App background style; mirrors the Android BackgroundStyle enum (lowercased).
BackgroundStyle = Literal["aurora", "soft", "solid"]


class AppearanceData(BaseModel):
    background: BackgroundStyle = "aurora"


class AppearanceUpdate(BaseModel):
    """Partial appearance update; omitted keys keep their stored value."""

    background: Optional[BackgroundStyle] = None


_HHMM = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")


def _validate_hhmm(value: str) -> str:
    if not isinstance(value, str) or not _HHMM.match(value):
        raise ValueError("time must be HH:MM (24-hour)")
    return value


class SleepSchedule(BaseModel):
    bedtime: str
    wake_time: str

    _check_bedtime = field_validator("bedtime")(_validate_hhmm)
    _check_wake_time = field_validator("wake_time")(_validate_hhmm)


class SleepScheduleUpdate(BaseModel):
    """Partial update; omitted keys keep their stored value."""

    bedtime: Optional[str] = None
    wake_time: Optional[str] = None

    @field_validator("bedtime", "wake_time")
    @classmethod
    def _check_time(cls, v: Optional[str]) -> Optional[str]:
        return v if v is None else _validate_hhmm(v)


class UserPreferenceData(BaseModel):
    theme_mode: str = "system"
    accent_color: Optional[str] = None
    locale: str = "en"
    appearance: AppearanceData = Field(default_factory=AppearanceData)
    leaderboard_visibility: LeaderboardVisibility = "off"
    sleep_schedule: Optional[SleepSchedule] = None


class UserPreferenceResponse(DataResponse[UserPreferenceData]):
    ...


class UserPreferenceUpdate(BaseModel):
    theme_mode: Optional[Literal["system", "light", "dark"]] = None
    accent_color: Optional[str] = Field(None, max_length=7)
    locale: Optional[Literal["en", "vi"]] = None
    appearance: Optional[AppearanceUpdate] = None
    leaderboard_visibility: Optional[LeaderboardVisibility] = None
    sleep_schedule: Optional[SleepScheduleUpdate] = None
    clear_sleep_schedule: bool = False

    @field_validator("accent_color", mode="before")
    @classmethod
    def validate_accent_color(cls, v: object) -> object:
        if v is None:
            return v
        if not isinstance(v, str) or not re.match(r"^#[0-9A-Fa-f]{6}$", v):
            raise ValueError("accent_color must be a valid hex color (#RRGGBB)")
        return v.upper()
