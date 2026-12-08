"""Default user_preferences.leaderboard_visibility to 'off' for new users.

Revision ID: 052_leaderboard_visibility_opt_in
Revises: 051_emergency_sos_audit_event
Create Date: 2026-12-08

Existing rows keep their current choice; only the column server default
changes so newly created accounts opt in explicitly before sharing step counts.
"""
from __future__ import annotations

from typing import Union

import sqlalchemy as sa
from alembic import op

revision: str = "052_leaderboard_visibility_opt_in"
down_revision: Union[str, None] = "051_emergency_sos_audit_event"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.alter_column(
        "user_preferences",
        "leaderboard_visibility",
        existing_type=sa.String(10),
        existing_nullable=False,
        server_default=sa.text("'off'"),
    )


def downgrade() -> None:
    op.alter_column(
        "user_preferences",
        "leaderboard_visibility",
        existing_type=sa.String(10),
        existing_nullable=False,
        server_default=sa.text("'friends'"),
    )
