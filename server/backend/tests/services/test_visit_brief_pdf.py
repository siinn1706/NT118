"""The printed visit brief is read by a doctor: no internal codes, no UTC times."""
from __future__ import annotations

import datetime
import uuid

import pytest

from app.models.visit_briefs import SymptomEntry, TriageOutcome, VisitBrief
from app.services.triage_rules import ALL_RULES_BY_BUCKET
from app.services.visit_brief_pdf import render_html

RULE = ALL_RULES_BY_BUCKET[0][1][0]


def _brief() -> VisitBrief:
    evening_utc = datetime.datetime(2026, 12, 24, 23, 32, tzinfo=datetime.timezone.utc)
    brief = VisitBrief(id=uuid.uuid4(), visit_type="gp_routine", status="finalized", revision=1)
    brief.finalized_at = evening_utc
    brief.symptoms = [
        SymptomEntry(
            id=uuid.uuid4(), concern_text="Headache", concern_category="neuro", duration_value=3, duration_unit="days"
        )
    ]
    brief.triage_outcomes = [
        TriageOutcome(
            id=uuid.uuid4(),
            ruleset_version="v1",
            bucket="insufficient_info",
            matched_signals=[
                {"rule_id": RULE.id, "signal": "raw match"},
                {"rule_id": "removed-rule", "signal": "old match"},
            ],
            computed_at=evening_utc,
        )
    ]
    return brief


@pytest.mark.parametrize(
    ("locale", "expected"),
    [
        ("vi", ["Cần thêm thông tin", "3 ngày", "06:32 25/12/2026", RULE.description_vi, "old match"]),
        ("en", ["We need more information", "3 days", "12/25/2026 06:32", RULE.description_en, "old match"]),
    ],
)
def test_brief_is_written_in_the_readers_words_and_clock(locale: str, expected: list[str]) -> None:
    html = render_html(_brief(), locale=locale)

    for text in expected:
        assert text in html
    for code in ("insufficient info", "raw match", "2026-12-24T"):
        assert code not in html
