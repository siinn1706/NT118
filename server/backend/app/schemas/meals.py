from __future__ import annotations

import datetime
import unicodedata
import uuid
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.schemas.common import DataResponse, PaginatedResponse


MEAL_NAME_MAX_LENGTH = 255


def _no_lone_surrogates(value: str | None) -> str | None:
    """JSON may carry an unpaired surrogate ("\\ud800"), which no database text column can store."""
    if value is not None and any("\ud800" <= char <= "\udfff" for char in value):
        raise ValueError("text contains an invalid character")
    return value


class NutritionResult(BaseModel):
    dish_name: str | None = None
    serving_type: str | None = None
    meal_type: str | None = None
    calories: float | None = None
    protein_g: float | None = None
    carbs_g: float | None = None
    fat_g: float | None = None
    saturates_g: float | None = None
    sugar_g: float | None = None
    salt_g: float | None = None
    calorie_min: float | None = None
    calorie_max: float | None = None
    confidence: float | None = None
    source: str | None = None
    portion_estimate: str | None = None
    portion_options: list[dict[str, Any]] | None = None
    warnings: list[str] | None = None
    notes: str | None = None
    ingredients: list[dict[str, Any]] | None = None


class MealCreateIngredient(BaseModel):
    ingredient_name: str = Field(min_length=1, max_length=100)
    ingredient_name_en: str | None = Field(default=None, max_length=100)
    ingredient_id: uuid.UUID | None = None
    grams: float = Field(ge=0, le=5000)
    manual_calories: float | None = Field(default=None, ge=0, le=10000)
    calories: float | None = Field(default=None, ge=0, le=10000)
    kcal: float | None = Field(default=None, ge=0, le=10000)
    carbs_g: float | None = Field(default=None, ge=0, le=10000)
    protein_g: float | None = Field(default=None, ge=0, le=10000)
    fat_g: float | None = Field(default=None, ge=0, le=10000)
    is_matched: bool | None = None

    _valid_text = field_validator("ingredient_name", "ingredient_name_en")(_no_lone_surrogates)


# Characters that print as nothing but are not format characters: Braille blank and the Hangul fillers.
_BLANK_GLYPHS = frozenset("\u2800\u3164\u115f\u1160\uffa0")


def _is_blank_char(char: str) -> bool:
    return char.isspace() or char in _BLANK_GLYPHS


def clean_meal_name(value: str | None) -> str | None:
    """A meal name in NFC without invisible characters ("" when nothing visible is left).

    Format characters (zero-width spaces and joiners, soft hyphens, BOM) are dropped anywhere in the name. Spaces
    and blank glyphs are trimmed from both ends, and combining marks from the start, where they have no letter to
    sit on ("\u0301Pho", or "\u0301" alone). NFC makes "Phở" one value however it was typed.
    """
    if value is None:
        return None
    visible = "".join(char for char in value if unicodedata.category(char) != "Cf")
    start, end = 0, len(visible)
    while start < end and (_is_blank_char(visible[start]) or unicodedata.category(visible[start]) in ("Mn", "Me")):
        start += 1
    while end > start and _is_blank_char(visible[end - 1]):
        end -= 1
    return unicodedata.normalize("NFC", visible[start:end])


def check_meal_name(name: str) -> str:
    """Raise ValueError unless an already cleaned name can be stored; NFC can lengthen a name past the limit."""
    if name == "":
        raise ValueError("name must not be blank")
    _no_lone_surrogates(name)
    if len(name) > MEAL_NAME_MAX_LENGTH:
        raise ValueError(f"name must be at most {MEAL_NAME_MAX_LENGTH} characters")
    return name


def _required_name(value: str | None) -> str | None:
    """Store the name cleaned; a name of only blank characters is no name."""
    cleaned = clean_meal_name(value)
    return None if cleaned is None else check_meal_name(cleaned)


class MealCreateBody(BaseModel):
    name: str = Field(min_length=1, max_length=255)
    notes: str | None = Field(default=None, max_length=500)
    logged_at: datetime.datetime | None = None
    meal_type: Literal["breakfast", "lunch", "dinner", "snack"] | None = None
    ingredients: list[MealCreateIngredient] = Field(default_factory=list, max_length=100)

    _valid_notes = field_validator("notes")(_no_lone_surrogates)

    _name_has_text = field_validator("name")(_required_name)


class MealResponse(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: uuid.UUID
    name: str
    image_url: str | None = None
    job_id: str | None = None
    status: str
    nutrition_result: NutritionResult | None = None
    logged_at: datetime.datetime
    created_at: datetime.datetime


class MealUpdateBody(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=255)
    logged_at: datetime.datetime | None = None

    _name_has_text = field_validator("name")(_required_name)
    nutrition_result: NutritionResult | None = None


class MealIngredientItem(BaseModel):
    name: str
    grams: float = Field(ge=0)
    kcal: float = Field(ge=0)
    carbs_g: float = Field(ge=0)
    protein_g: float = Field(ge=0)
    fat_g: float = Field(ge=0)


class MealDataResponse(DataResponse[MealResponse]):
    ...


class MealListResponse(PaginatedResponse[MealResponse]):
    ...


class MealIngredientListResponse(DataResponse[list[MealIngredientItem]]):
    ...
