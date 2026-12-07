"""Add the SOS alert audit event enum value.

Revision ID: 051_emergency_sos_audit_event
Revises: 050_leaderboard_visibility
Create Date: 2026-12-07
"""
from __future__ import annotations

from typing import Union

from alembic import op

revision: str = "051_emergency_sos_audit_event"
down_revision: Union[str, None] = "050_leaderboard_visibility"
branch_labels = None
depends_on = None


def upgrade() -> None:
    with op.get_context().autocommit_block():
        op.execute("ALTER TYPE audit_event_type_enum ADD VALUE IF NOT EXISTS 'emergency_sos_sent'")


def downgrade() -> None:
    # PostgreSQL cannot remove enum values without rebuilding the type.
    pass
