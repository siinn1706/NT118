"""Ingredient catalog service.

Search supports both name columns so a Vietnamese-locale user typing
"cơm" gets `Cơm trắng` while an English-locale user typing "rice" gets
the same row. Results are bilingual (both names always returned), and the FE
locale picks which to display.
"""
from __future__ import annotations

import logging
import unicodedata
import uuid
from typing import Optional

from sqlalchemy import func, or_, select
from sqlalchemy.sql.elements import ColumnElement
from sqlalchemy.ext.asyncio import AsyncSession

from app.models.core import Ingredient

logger = logging.getLogger(__name__)


MAX_PER_PAGE = 100

# Vietnamese letters with diacritics, upper and lower case. Postgres translate() maps each to its base letter, so
# "trung" finds "Trứng" without the unaccent extension (which needs elevated rights to install).
_VI_ACCENTED = "".join(
    sorted(
        set(
            "àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ"
            + "àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ".upper()
        )
    )
)


def fold_vietnamese(text: str) -> str:
    """Lower-case [text] without Vietnamese diacritics ("Đậu phụ" is "dau phu")."""
    decomposed = unicodedata.normalize("NFD", text.replace("đ", "d").replace("Đ", "D"))
    return "".join(char for char in decomposed if not unicodedata.combining(char)).lower()


_VI_BASE = "".join(fold_vietnamese(char) for char in _VI_ACCENTED)


def _folded(column) -> ColumnElement:
    return func.lower(func.translate(column, _VI_ACCENTED, _VI_BASE))


async def search_ingredients(
    db: AsyncSession,
    *,
    query: Optional[str] = None,
    category: Optional[str] = None,
    page: int = 1,
    per_page: int = 20,
) -> tuple[list[Ingredient], int]:
    """Substring match on either localized name, ignoring case and Vietnamese diacritics."""
    per_page = max(1, min(per_page, MAX_PER_PAGE))
    page = max(1, page)

    base = select(Ingredient)
    if query:
        like = f"%{fold_vietnamese(query.strip())}%"
        base = base.where(
            or_(
                _folded(Ingredient.name_vi).like(like),
                _folded(Ingredient.name_en).like(like),
                _folded(Ingredient.slug).like(like),
            )
        )
    if category:
        base = base.where(Ingredient.category == category)

    total_stmt = select(func.count()).select_from(base.subquery())
    total = int((await db.execute(total_stmt)).scalar_one())

    rows = (
        await db.execute(
            base.order_by(Ingredient.name_vi.asc())
            .offset((page - 1) * per_page)
            .limit(per_page)
        )
    ).scalars().all()
    return list(rows), total


async def get_by_id(db: AsyncSession, ingredient_id: uuid.UUID) -> Optional[Ingredient]:  # idor-ok: ingredients are shared catalog rows with no user ownership
    return (
        await db.execute(select(Ingredient).where(Ingredient.id == ingredient_id))
    ).scalar_one_or_none()


async def get_by_slug(db: AsyncSession, slug: str) -> Optional[Ingredient]:
    return (
        await db.execute(select(Ingredient).where(Ingredient.slug == slug))
    ).scalar_one_or_none()
