"""Live online/offline frames reach friends only, never strangers who share a conversation room."""
from __future__ import annotations

import pytest

from app.ws.handlers import ConnectionManager


class _Socket:
    def __init__(self) -> None:
        self.frames: list[dict] = []

    async def send_json(self, message: dict) -> None:
        self.frames.append(message)


def _manager_with(*members: tuple[str, _Socket, list[str]]) -> ConnectionManager:
    manager = ConnectionManager()
    for user_id, ws, rooms in members:
        manager.user_connections.setdefault(user_id, set()).add(ws)
        manager.ws_to_user[ws] = user_id
        manager.ws_to_rooms[ws] = set()
        for room in rooms:
            manager.join_room(ws, room)
    return manager


FRAME = {"event": "user.status", "payload": {"user_id": "alice", "is_online": True}}


@pytest.mark.asyncio
async def test_room_presence_skips_strangers_in_the_same_room():
    alice, friend, stranger = _Socket(), _Socket(), _Socket()
    manager = _manager_with(
        ("alice", alice, ["conv:1"]),
        ("friend", friend, ["conv:1"]),
        ("stranger", stranger, ["conv:1"]),
    )

    await manager.broadcast("conv:1", FRAME, exclude_ws=alice, audience={"friend"})

    assert friend.frames == [FRAME]
    assert stranger.frames == []
    assert alice.frames == []


@pytest.mark.asyncio
async def test_broadcast_without_audience_still_reaches_everyone():
    a, b = _Socket(), _Socket()
    manager = _manager_with(("a", a, ["conv:1"]), ("b", b, ["conv:1"]))

    await manager.broadcast("conv:1", FRAME)

    assert a.frames == [FRAME]
    assert b.frames == [FRAME]


@pytest.mark.asyncio
async def test_offline_presence_goes_once_to_each_friend_socket_across_rooms():
    friend, stranger = _Socket(), _Socket()
    manager = _manager_with(
        ("friend", friend, ["conv:1", "conv:2", "user:friend"]),
        ("stranger", stranger, ["conv:1"]),
    )

    await manager.broadcast_presence_to_rooms(FRAME, {"friend"})

    assert friend.frames == [FRAME]
    assert stranger.frames == []
