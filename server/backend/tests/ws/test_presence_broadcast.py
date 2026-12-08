"""`user.status` frames reach only the viewers allowed to see the user's presence.

A viewer sees a member's presence only when they are friends or every member
of the conversation has accepted it, and only in conversations the user is a
member of. Covers the presence helper directly and the global `/ws`
disconnect path end to end.
"""
from __future__ import annotations

import asyncio
import json
import uuid

import pytest
import pytest_asyncio
from sqlalchemy import delete
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from starlette.testclient import TestClient

from app.adapters.database import engine as app_engine
from app.core.config import settings as app_settings
from app.core.security import create_ws_ticket
from app.main import app
from app.models.core import Conversation, ConversationMember, ConversationTypeEnum, User
from app.models.social import Friendship
from app.ws.handlers import ConnectionManager
from app.ws.presence import broadcast_user_status

pytestmark = pytest.mark.skipif(not app_settings.database_url, reason="needs real Postgres")


@pytest_asyncio.fixture()
async def committed_db():
    """Committed session (the WS handler reads through its own connection) with cleanup."""
    engine = create_async_engine(app_settings.database_url, echo=False)
    session_factory = async_sessionmaker(engine, expire_on_commit=False)
    created: dict[str, list[uuid.UUID]] = {"users": [], "conversations": []}
    async with session_factory() as session:
        yield session, created
        await session.rollback()
        if created["conversations"]:
            await session.execute(
                delete(Conversation).where(Conversation.id.in_(created["conversations"]))
            )
        if created["users"]:
            await session.execute(delete(User).where(User.id.in_(created["users"])))
        await session.commit()
    await engine.dispose()


async def _users(session: AsyncSession, created: dict, *labels: str) -> list[User]:
    users = []
    for label in labels:
        tag = uuid.uuid4().hex[:10]
        users.append(
            User(
                email=f"presence-{label}-{tag}@test.local",
                username=f"pr_{label}_{tag}",
                display_name=f"Presence {label}",
                hashed_password="x",
                has_password=True,
            )
        )
    session.add_all(users)
    await session.flush()
    created["users"].extend(u.id for u in users)
    return users


async def _conversation(
    session: AsyncSession, created: dict, owner: User, members: dict[User, bool]
) -> Conversation:
    conv = Conversation(
        id=uuid.uuid4(),
        type=ConversationTypeEnum.GROUP,
        title="Presence test",
        created_by=owner.id,
    )
    session.add(conv)
    await session.flush()
    created["conversations"].append(conv.id)
    session.add_all(
        ConversationMember(
            conversation_id=conv.id,
            user_id=user.id,
            role="owner" if user is owner else "member",
            is_accepted=accepted,
        )
        for user, accepted in members.items()
    )
    await session.flush()
    return conv


async def _befriend(session: AsyncSession, a: User, b: User) -> None:
    session.add(Friendship(requester_id=a.id, addressee_id=b.id, status="accepted"))
    await session.flush()


class _Socket:
    def __init__(self) -> None:
        self.frames: list[dict] = []

    async def send_json(self, frame: dict) -> None:
        self.frames.append(frame)


def _attach(manager: ConnectionManager, user: User, *convs: Conversation) -> _Socket:
    ws = _Socket()
    user_key = str(user.id)
    manager.user_connections.setdefault(user_key, set()).add(ws)
    manager.ws_to_user[ws] = user_key
    manager.ws_to_rooms[ws] = set()
    for conv in convs:
        manager.join_room(ws, f"conv:{conv.id}")
    return ws


def _statuses(ws: _Socket) -> list[dict]:
    return [frame["payload"] for frame in ws.frames if frame["event"] == "user.status"]


@pytest.mark.asyncio
async def test_status_reaches_only_friends_or_fully_accepted_conversations(committed_db):
    session, created = committed_db
    me, friend, stranger, pending, peer, outsider = await _users(
        session, created, "me", "friend", "stranger", "pending", "peer", "outsider"
    )
    await _befriend(session, friend, me)
    half_accepted = await _conversation(
        session, created, me, {me: True, friend: True, stranger: True, pending: False}
    )
    all_accepted = await _conversation(session, created, me, {me: True, friend: True, peer: True})
    not_mine = await _conversation(session, created, outsider, {outsider: True})

    manager = ConnectionManager()
    my_other_device = _attach(manager, me, half_accepted)
    friend_ws = _attach(manager, friend, half_accepted, all_accepted)
    stranger_ws = _attach(manager, stranger, half_accepted)
    peer_ws = _attach(manager, peer, all_accepted)
    outsider_ws = _attach(manager, outsider, not_mine)
    manager.presence[str(me.id)] = {"is_online": False, "last_seen_at": "2026-12-08T16:00:00+00:00"}

    await broadcast_user_status(session, manager, me.id, is_online=False)

    expected = {
        "user_id": str(me.id),
        "is_online": False,
        "last_seen_at": "2026-12-08T16:00:00+00:00",
    }
    assert _statuses(friend_ws) == [expected]  # once, although it shares two rooms
    assert _statuses(peer_ws) == [expected]
    assert _statuses(my_other_device) == [expected]
    assert _statuses(stranger_ws) == []
    assert _statuses(outsider_ws) == []


@pytest.mark.asyncio
async def test_status_limited_to_given_conversation_and_skips_excluded_socket(committed_db):
    session, created = committed_db
    me, peer = await _users(session, created, "me", "peer")
    first = await _conversation(session, created, me, {me: True, peer: True})
    second = await _conversation(session, created, me, {me: True, peer: True})

    manager = ConnectionManager()
    joining_ws = _attach(manager, me, first)
    first_peer_ws = _attach(manager, peer, first)
    second_peer_ws = _attach(manager, peer, second)

    await broadcast_user_status(
        session, manager, me.id, is_online=True, conversation_ids=[first.id], exclude_ws=joining_ws
    )

    assert [s["is_online"] for s in _statuses(first_peer_ws)] == [True]
    assert _statuses(second_peer_ws) == []
    assert _statuses(joining_ws) == []


def _disconnect_scenario(me_ticket: str, friend_ticket: str, stranger_ticket: str,
                         outsider_ticket: str, shared_conv: str, outsider_conv: str) -> tuple:
    # One client context runs every socket on a single event loop, so the
    # shared database pool is never used across loops.
    with TestClient(app) as client:
        return _run_disconnect_scenario(
            client, me_ticket, friend_ticket, stranger_ticket, outsider_ticket,
            shared_conv, outsider_conv,
        )


def _run_disconnect_scenario(client: TestClient, me_ticket: str, friend_ticket: str,
                             stranger_ticket: str, outsider_ticket: str, shared_conv: str,
                             outsider_conv: str) -> tuple:
    opened = []

    def connect(ticket: str, conv_id: str | None):
        ws = client.websocket_connect("/ws")
        session = ws.__enter__()
        opened.append(ws)
        session.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        if conv_id:
            session.send_text(json.dumps({"event": "conv:join", "payload": {"conversation_id": conv_id}}))
            assert next_frame(session)["event"] == "conv:joined"
        return session

    def next_frame(session) -> dict:
        while True:
            frame = json.loads(session.receive_text())
            if frame.get("event") != "ping":  # heartbeat
                return frame

    try:
        friend = connect(friend_ticket, shared_conv)
        stranger = connect(stranger_ticket, shared_conv)
        outsider = connect(outsider_ticket, outsider_conv)
        me = connect(me_ticket, None)
        me.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        assert next_frame(me)["event"] == "server:hello"

        # A client-side close lets the server run its disconnect handler to the end.
        me.close(1000)
        friend_frame = next_frame(friend)
        # Sends in one broadcast do not yield between sockets, so any frame for
        # the others is already queued ahead of their hello reply.
        next_frames = []
        for session in (stranger, outsider):
            session.send_text(json.dumps({"event": "client:hello", "payload": {}}))
            next_frames.append(next_frame(session))
        return friend_frame, next_frames
    finally:
        for ws in reversed(opened):
            ws.__exit__(None, None, None)


@pytest.mark.asyncio
async def test_ws_disconnect_tells_friends_but_not_strangers_or_other_rooms(committed_db):
    session, created = committed_db
    me, friend, stranger, pending, outsider = await _users(
        session, created, "me", "friend", "stranger", "pending", "outsider"
    )
    await _befriend(session, me, friend)
    shared = await _conversation(
        session, created, me, {me: True, friend: True, stranger: True, pending: False}
    )
    elsewhere = await _conversation(session, created, outsider, {outsider: True})
    await session.commit()
    # Drop pooled connections opened on this loop before the app's loop uses the pool.
    await app_engine.dispose()

    friend_frame, (stranger_next, outsider_next) = await asyncio.to_thread(
        _disconnect_scenario,
        create_ws_ticket(me.id),
        create_ws_ticket(friend.id),
        create_ws_ticket(stranger.id),
        create_ws_ticket(outsider.id),
        str(shared.id),
        str(elsewhere.id),
    )

    assert friend_frame["event"] == "user.status"
    assert friend_frame["payload"]["user_id"] == str(me.id)
    assert friend_frame["payload"]["is_online"] is False
    assert friend_frame["payload"]["last_seen_at"] is not None
    assert stranger_next["event"] == "server:hello"
    assert outsider_next["event"] == "server:hello"
