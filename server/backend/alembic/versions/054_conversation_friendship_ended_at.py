"""Add friendship_ended_at to conversations for the former-friends chat gate.

Revision ID: 054_conversation_friendship_ended_at
Revises: 053_refresh_token_grace_used
Create Date: 2026-12-09
"""
from __future__ import annotations

from typing import Union

import sqlalchemy as sa
from alembic import op

revision: str = "054_conversation_friendship_ended_at"
down_revision: Union[str, None] = "053_refresh_token_grace_used"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "conversations",
        sa.Column("friendship_ended_at", sa.DateTime(timezone=True), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("conversations", "friendship_ended_at")
