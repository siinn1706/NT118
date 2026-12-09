"""Add grace_used column to refresh_token_sessions for single-use replay grace.

Revision ID: 053_refresh_token_grace_used
Revises: 052_leaderboard_visibility_opt_in
Create Date: 2026-12-09
"""
from __future__ import annotations

from typing import Union

import sqlalchemy as sa
from alembic import op

revision: str = "053_refresh_token_grace_used"
down_revision: Union[str, None] = "052_leaderboard_visibility_opt_in"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "refresh_token_sessions",
        sa.Column(
            "grace_used",
            sa.Boolean(),
            nullable=False,
            server_default=sa.text("false"),
        ),
    )


def downgrade() -> None:
    op.drop_column("refresh_token_sessions", "grace_used")
