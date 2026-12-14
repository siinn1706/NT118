"""Add sleep_schedule to user_preferences for the Smart Coach sleep window.

Revision ID: 055_user_preferences_sleep_schedule
Revises: 054_conversation_friendship_ended_at
Create Date: 2026-12-14
"""
from __future__ import annotations

from typing import Union

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "055_user_preferences_sleep_schedule"
down_revision: Union[str, None] = "054_conversation_friendship_ended_at"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "user_preferences",
        sa.Column("sleep_schedule", postgresql.JSONB(astext_type=sa.Text()), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("user_preferences", "sleep_schedule")
