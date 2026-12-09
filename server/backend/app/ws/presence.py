"""Realtime `user.status` fan-out that follows the conversation presence rule.

A viewer may see another member's online state only when they are friends or
every member of the conversation has accepted it (the same rule as the
participant list in `_build_conversation_dto`). Status frames therefore go
only to conversations the user belongs to, and inside each room only to the
sockets of viewers that rule allows.
"""
from __future__ import annotations

import datetime
import logging
import uuid
from collections.abc import Iterable

from fastapi import WebSocket
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models.core import Conversation, ConversationMember, ConversationTypeEnum
from app.services.friends import friend_ids
from app.ws.handlers import ConnectionManager

logger = logging.getLogger("healthos.ws.presence")

_CONV_ROOM_PREFIX = "conv:"


def _room_conversation_id(room: str) -> uuid.UUID | None:
    if not room.startswith(_CONV_ROOM_PREFIX):
        return None
    try:
        return uuid.UUID(room[len(_CONV_ROOM_PREFIX):])
    except ValueError:
        return None


async def broadcast_user_status(
    db: AsyncSession,
    manager: ConnectionManager,
    user_id: uuid.UUID,
    *,
    is_online: bool,
    conversation_ids: Iterable[uuid.UUID] | None = None,
    exclude_ws: WebSocket | None = None,
) -> None:
    """Send `user_id`'s presence to the members allowed to see it.

    ``conversation_ids`` limits the fan-out to those conversations; by default
    every conversation room with a live socket is considered. Rooms of
    conversations the user is not a member of are always skipped. Each socket
    receives the frame at most once. Presence is best effort, so a failure is
    logged and never raised into the socket lifecycle.
    """
    try:
        await _broadcast(db, manager, user_id, is_online, conversation_ids, exclude_ws)
    except Exception:  # noqa: BLE001 - a lost status frame must not break connect/disconnect
        logger.exception("user.status broadcast failed for user=%s", user_id)


async def _broadcast(
    db: AsyncSession,
    manager: ConnectionManager,
    user_id: uuid.UUID,
    is_online: bool,
    conversation_ids: Iterable[uuid.UUID] | None,
    exclude_ws: WebSocket | None,
) -> None:
    if conversation_ids is None:
        candidates = {
            conv_id
            for room in list(manager.room_connections)
            if (conv_id := _room_conversation_id(room)) is not None
        }
    else:
        candidates = set(conversation_ids)
    if not candidates:
        return

    rows = (
        await db.execute(
            select(
                ConversationMember.conversation_id,
                ConversationMember.user_id,
                ConversationMember.is_accepted,
                Conversation.type,
                Conversation.friendship_ended_at,
            )
            .join(Conversation, Conversation.id == ConversationMember.conversation_id)
            .where(
                ConversationMember.conversation_id.in_(
                    select(ConversationMember.conversation_id).where(
                        ConversationMember.user_id == user_id,
                        ConversationMember.conversation_id.in_(candidates),
                    )
                )
            )
        )
    ).all()
    if not rows:
        return

    members: dict[uuid.UUID, dict[str, bool]] = {}
    gated_convs: set[uuid.UUID] = set()
    for conv_id, member_id, accepted, conv_type, friendship_ended_at in rows:
        members.setdefault(conv_id, {})[str(member_id)] = bool(accepted)
        if conv_type == ConversationTypeEnum.DIRECT and friendship_ended_at is not None:
            gated_convs.add(conv_id)
    friends = {str(fid) for fid in await friend_ids(db, user_id)}

    subject = str(user_id)
    presence = manager.get_presence(subject)
    frame = {
        "event": "user.status",
        "payload": {
            "user_id": subject,
            "is_online": is_online,
            "last_seen_at": presence.get("last_seen_at"),
        },
        "timestamp": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    }

    delivered: set[WebSocket] = set()
    for conv_id, conv_members in members.items():
        all_accepted = all(conv_members.values())
        gated = conv_id in gated_convs
        room = f"{_CONV_ROOM_PREFIX}{conv_id}"
        for ws in list(manager.room_connections.get(room, set())):
            if ws is exclude_ws or ws in delivered:
                continue
            viewer = manager.ws_to_user.get(ws)
            if viewer is None or viewer not in conv_members:
                continue
            if viewer == subject or viewer in friends or (not gated and all_accepted):
                delivered.add(ws)
                await manager.send_to_ws(ws, frame)

