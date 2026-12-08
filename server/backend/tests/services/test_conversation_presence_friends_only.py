"""Conversation payloads show a participant's online status to friends only.

Sharing a conversation is not enough: anyone can open a direct conversation
with a stranger, so a conversation DTO that echoed the live presence map would
let them poll ``GET /v1/conversations/{id}`` to see when that person is online.
"""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select

from app.adapters.database import AsyncSessionLocal, engine, get_db
from app.core.config import settings
from app.core.security import get_current_user
from app.main import app
from app.models.core import Conversation, ConversationMember, ConversationTypeEnum, User
from app.models.social import Friendship
from app.services import chat as chat_svc
from app.services import friends as friends_svc

NOW = datetime.datetime(2026, 12, 8, 8, 0, tzinfo=datetime.timezone.utc)

needs_pg = pytest.mark.skipif(not settings.database_url, reason="needs real Postgres")


class _EmptyResultSession:
    """Answers the last-message and unread-count queries with "nothing"."""

    async def execute(self, _stmt):
        return SimpleNamespace(scalar_one_or_none=lambda: None, scalar_one=lambda: 0)


def _member(user_id: uuid.UUID, name: str) -> SimpleNamespace:
    user = SimpleNamespace(display_name=name, profile=None, is_system=False)
    return SimpleNamespace(
        user_id=user_id,
        user=user,
        role="member",
        is_muted=False,
        is_pinned=False,
        theme_id=None,
        last_read_at=None,
    )


def _direct_conv(me: uuid.UUID, other: uuid.UUID) -> SimpleNamespace:
    return SimpleNamespace(
        id=uuid.uuid4(),
        type=ConversationTypeEnum.DIRECT,
        title=None,
        avatar_url=None,
        members=[_member(me, "Me"), _member(other, "Other")],
        created_at=NOW,
        updated_at=NOW,
    )


def _online(dto) -> dict[uuid.UUID, bool]:
    return {p.id: p.is_online for p in dto.participants}


def _friends(monkeypatch, *ids: uuid.UUID) -> None:
    async def fake_friend_ids(_db, _me):
        return list(ids)

    monkeypatch.setattr(friends_svc, "friend_ids", fake_friend_ids)


@pytest.mark.asyncio
async def test_stranger_in_direct_conversation_never_shows_online(monkeypatch):
    me, stranger = uuid.uuid4(), uuid.uuid4()
    _friends(monkeypatch)
    presence = {str(me): True, str(stranger): True}

    dto = await chat_svc._build_conversation_dto(
        _EmptyResultSession(), _direct_conv(me, stranger), me, presence
    )

    assert _online(dto) == {me: True, stranger: False}


@pytest.mark.asyncio
async def test_friend_in_direct_conversation_shows_online(monkeypatch):
    me, friend = uuid.uuid4(), uuid.uuid4()
    _friends(monkeypatch, friend)

    dto = await chat_svc._build_conversation_dto(
        _EmptyResultSession(), _direct_conv(me, friend), me, {str(friend): True}
    )

    assert _online(dto) == {me: False, friend: True}


@pytest.mark.asyncio
async def test_visible_presence_skips_friend_query_when_nobody_else_is_online(monkeypatch):
    me = uuid.uuid4()

    async def must_not_query(*_args):
        raise AssertionError("friend list read although no one else is online")

    monkeypatch.setattr(friends_svc, "friend_ids", must_not_query)

    assert await chat_svc.visible_presence_map(_EmptyResultSession(), me, None) == {}
    assert await chat_svc.visible_presence_map(_EmptyResultSession(), me, {}) == {}
    assert await chat_svc.visible_presence_map(
        _EmptyResultSession(), me, {str(me): True, str(uuid.uuid4()): False}
    ) == {str(me): True}


@pytest.mark.asyncio
async def test_get_conversation_endpoint_hides_stranger_presence(monkeypatch):
    from app.api.v1.endpoints import conversations as conversations_ep

    me, stranger = uuid.uuid4(), uuid.uuid4()
    conv = _direct_conv(me, stranger)
    _friends(monkeypatch)

    async def fake_get(_db, conversation_id, user_id):
        assert conversation_id == conv.id and user_id == me
        return conv

    async def fake_assert_member(*_args):
        return None

    async def override_db():
        yield _EmptyResultSession()

    monkeypatch.setattr(chat_svc, "get_conversation_by_id", fake_get)
    monkeypatch.setattr(chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(
        conversations_ep.ws_manager, "get_presence_map", lambda: {str(stranger): True}
    )
    app.dependency_overrides[get_current_user] = lambda: SimpleNamespace(id=me)
    app.dependency_overrides[get_db] = override_db
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            res = await client.get(f"/v1/conversations/{conv.id}")
    finally:
        app.dependency_overrides.clear()

    assert res.status_code == 200
    participants = {p["id"]: p["is_online"] for p in res.json()["data"]["participants"]}
    assert participants[str(stranger)] is False


# ── Real Postgres ─────────────────────────────────────────────────────────────


@pytest_asyncio.fixture
async def pg_pair():
    created: list[uuid.UUID] = []
    tag = uuid.uuid4().hex[:10]
    async with AsyncSessionLocal() as db:
        users = []
        for name in ("alice", "bob"):
            user = User(
                email=f"presence-{name}-{tag}@test.local",
                username=f"pr{name}{tag}",
                display_name=f"{name.title()} {tag}",
                hashed_password="x",
                has_password=True,
            )
            db.add(user)
            await db.flush()
            created.append(user.id)
            users.append(user)
        await db.commit()
        yield db, users[0], users[1]
    async with AsyncSessionLocal() as cleanup:
        conv_ids = (
            await cleanup.execute(
                select(ConversationMember.conversation_id).where(
                    ConversationMember.user_id.in_(created)
                )
            )
        ).scalars().all()
        if conv_ids:
            await cleanup.execute(delete(Conversation).where(Conversation.id.in_(conv_ids)))
        await cleanup.execute(delete(User).where(User.id.in_(created)))
        await cleanup.commit()
    await engine.dispose()


@needs_pg
@pytest.mark.asyncio
async def test_pg_presence_appears_only_after_friendship(pg_pair):
    db, alice, bob = pg_pair
    conv = await chat_svc.create_direct_conversation(db, alice.id, bob.id)
    await db.commit()
    presence = {str(bob.id): True}

    stranger_view = await chat_svc._build_conversation_dto(db, conv, alice.id, presence)
    assert _online(stranger_view)[bob.id] is False
    listed = await chat_svc.get_conversations(db, alice.id, presence)
    direct = next(c for c in listed if c.id == conv.id)
    assert _online(direct)[bob.id] is False

    db.add(Friendship(requester_id=alice.id, addressee_id=bob.id, status="accepted"))
    await db.commit()

    friend_view = await chat_svc._build_conversation_dto(db, conv, alice.id, presence)
    assert _online(friend_view)[bob.id] is True
    listed = await chat_svc.get_conversations(db, alice.id, presence)
    direct = next(c for c in listed if c.id == conv.id)
    assert _online(direct)[bob.id] is True
