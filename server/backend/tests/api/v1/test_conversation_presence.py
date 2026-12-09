"""Presence visibility tests for direct and group conversations."""
from __future__ import annotations

import uuid

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select

from app.adapters.database import AsyncSessionLocal, engine
from app.adapters.redis_client import get_redis
from app.api.v1.endpoints import conversations as conv_ep
from app.core.security import create_access_token
from app.main import app
from app.models.core import Conversation, ConversationMember, ConversationTypeEnum, User
from app.models.social import Friendship
from app.services import chat as chat_svc
from app.services import friends as friends_svc
from app.ws import presence as presence_mod
from app.ws.handlers import ConnectionManager

_NEEDS_PG = pytest.mark.skipif(
    not __import__("app.core.config", fromlist=["settings"]).settings.database_url,
    reason="needs real Postgres",
)


class _MemoryRedis:
    def __init__(self) -> None:
        self.values: dict[str, str] = {}

    async def exists(self, _key: str) -> int:
        return 0

    async def get(self, key: str):
        return self.values.get(key)

    async def set(self, key: str, value, ex=None, nx=False):
        if nx and key in self.values:
            return None
        self.values[key] = str(value)
        return True

    async def eval(self, _script: str, _numkeys: int, key: str, *_args):
        count = int(self.values.get(key, "0")) + 1
        self.values[key] = str(count)
        return count


async def _create_user(db, label: str, ids: list[uuid.UUID]) -> User:
    tag = uuid.uuid4().hex[:10]
    user = User(
        email=f"presence-{label}-{tag}@test.local",
        username=f"pres_{label}_{tag}",
        display_name=f"Pres {label} {tag}",
        hashed_password="x",
        has_password=True,
    )
    db.add(user)
    await db.flush()
    ids.append(user.id)
    return user


@pytest_asyncio.fixture
async def presence_env():
    user_ids: list[uuid.UUID] = []
    redis = _MemoryRedis()

    async with AsyncSessionLocal() as db:
        alice = await _create_user(db, "alice", user_ids)
        bob = await _create_user(db, "bob", user_ids)
        carol = await _create_user(db, "carol", user_ids)
        await db.commit()

    app.dependency_overrides[get_redis] = lambda: redis
    try:
        yield alice, bob, carol
    finally:
        app.dependency_overrides.pop(get_redis, None)
        async with AsyncSessionLocal() as cleanup:
            conv_ids = (
                await cleanup.execute(
                    select(ConversationMember.conversation_id).where(
                        ConversationMember.user_id.in_(user_ids)
                    )
                )
            ).scalars().all()
            if conv_ids:
                await cleanup.execute(delete(Conversation).where(Conversation.id.in_(conv_ids)))
            await cleanup.execute(delete(User).where(User.id.in_(user_ids)))
            await cleanup.commit()
        await engine.dispose()


def _auth_header(user: User) -> dict[str, str]:
    return {"Authorization": f"Bearer {create_access_token(user.id)}"}


def _participant_map(conv_data: dict) -> dict[str, dict]:
    return {p["id"]: p for p in conv_data["participants"]}


@_NEEDS_PG
@pytest.mark.asyncio
async def test_dm_presence_follows_acceptance_for_strangers_and_friendship_after_unfriend(
    presence_env, monkeypatch
):
    alice, bob, _ = presence_env
    monkeypatch.setattr(
        conv_ep.ws_manager,
        "get_presence_map",
        lambda: {str(alice.id): True, str(bob.id): True},
    )

    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        create_res = await client.post(
            "/v1/conversations/direct",
            json={"target_user_id": str(bob.id)},
            headers=_auth_header(alice),
        )
        assert create_res.status_code == 201
        conv_id = create_res.json()["data"]["id"]

        accept_res = await client.post(
            f"/v1/conversations/{conv_id}/accept",
            headers=_auth_header(bob),
        )
        assert accept_res.status_code == 204

        # Users who were never friends keep the stranger-request rules: an accepted chat shows presence.
        after_detail = await client.get(
            f"/v1/conversations/{conv_id}",
            headers=_auth_header(alice),
        )
        assert after_detail.status_code == 200
        assert _participant_map(after_detail.json()["data"])[str(bob.id)]["is_online"] is True

        # Once they were friends and unfriended, the chat needs the friendship back.
        async with AsyncSessionLocal() as db:
            db.add(Friendship(requester_id=alice.id, addressee_id=bob.id, status="accepted"))
            await db.commit()
            await friends_svc.unfriend(db, alice.id, bob.id)
            await db.commit()

        unfriended_detail = await client.get(
            f"/v1/conversations/{conv_id}",
            headers=_auth_header(alice),
        )
        assert _participant_map(unfriended_detail.json()["data"])[str(bob.id)]["is_online"] is False

        # Becoming friends again exposes presence without any extra step.
        async with AsyncSessionLocal() as db:
            db.add(Friendship(requester_id=alice.id, addressee_id=bob.id, status="accepted"))
            await db.commit()

        friends_detail = await client.get(
            f"/v1/conversations/{conv_id}",
            headers=_auth_header(alice),
        )
        assert _participant_map(friends_detail.json()["data"])[str(bob.id)]["is_online"] is True


@_NEEDS_PG
@pytest.mark.asyncio
async def test_group_with_pending_stranger_shows_only_accepted_friend_presence(
    presence_env, monkeypatch
):
    alice, bob, carol = presence_env
    async with AsyncSessionLocal() as db:
        db.add(Friendship(requester_id=alice.id, addressee_id=bob.id, status="accepted"))
        await db.commit()

    monkeypatch.setattr(
        conv_ep.ws_manager,
        "get_presence_map",
        lambda: {str(alice.id): True, str(bob.id): True, str(carol.id): True},
    )

    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        group_res = await client.post(
            "/v1/conversations",
            json={"title": "Mixed Group", "member_ids": [str(bob.id), str(carol.id)]},
            headers=_auth_header(alice),
        )
        assert group_res.status_code == 201
        conv_id = group_res.json()["data"]["id"]

        detail = await client.get(f"/v1/conversations/{conv_id}", headers=_auth_header(alice))
        assert detail.status_code == 200
        participants = _participant_map(detail.json()["data"])
        # Bob is an accepted friend of Alice -> online; Carol is a pending stranger -> offline.
        assert participants[str(bob.id)]["is_online"] is True
        assert participants[str(carol.id)]["is_online"] is False


@pytest.mark.asyncio
async def test_connection_manager_disconnect_broadcasts_offline_only_on_last_socket(monkeypatch):
    import asyncio
    from types import SimpleNamespace
    from starlette.websockets import WebSocketState
    from app.adapters import database as db_mod

    class _FakeWs:
        def __init__(self, *, fail_send: bool = False):
            self.client_state = WebSocketState.CONNECTED
            self.fail_send = fail_send

        async def send_json(self, _data):
            if self.fail_send:
                raise RuntimeError("socket gone")

    broadcasts: list[tuple[uuid.UUID, bool]] = []

    class _FakeAsyncSession:
        async def __aenter__(self):
            return SimpleNamespace()

        async def __aexit__(self, *args):
            return False

    async def fake_broadcast_user_status(_db, _manager, uid, *, is_online, **_kwargs):
        broadcasts.append((uid, is_online))

    monkeypatch.setattr(db_mod, "AsyncSessionLocal", lambda: _FakeAsyncSession())
    monkeypatch.setattr(presence_mod, "broadcast_user_status", fake_broadcast_user_status)

    mgr = ConnectionManager()
    uid = uuid.uuid4()
    ws1 = _FakeWs()
    ws2 = _FakeWs()
    assert await mgr.connect(ws1, str(uid)) is True
    assert await mgr.connect(ws2, str(uid)) is True

    # Closing first socket does NOT go offline.
    disconnected_1, went_offline_1 = mgr.disconnect(ws1)
    assert disconnected_1 == str(uid)
    assert went_offline_1 is False
    await asyncio.sleep(0)
    assert broadcasts == []

    # Closing second socket goes offline and broadcasts once.
    disconnected_2, went_offline_2 = mgr.disconnect(ws2)
    assert disconnected_2 == str(uid)
    assert went_offline_2 is True
    await asyncio.sleep(0)
    assert broadcasts == [(uid, False)]

    # send_to_ws failure on the only socket also broadcasts offline once.
    broadcasts.clear()
    failing_ws = _FakeWs(fail_send=True)
    assert await mgr.connect(failing_ws, str(uid)) is True
    await mgr.send_to_ws(failing_ws, {"event": "ping"})
    await asyncio.sleep(0)
    assert broadcasts == [(uid, False)]


@pytest.mark.asyncio
async def test_former_friends_direct_chat_requires_friendship_for_presence_and_sending(monkeypatch):
    import datetime
    from contextlib import asynccontextmanager
    from types import SimpleNamespace
    from starlette.websockets import WebSocketState
    from app.core.security import get_current_user
    from app.adapters.database import get_db

    alice_id = uuid.uuid4()
    bob_id = uuid.uuid4()
    conv_id = uuid.uuid4()
    are_friends_flag = False

    async def fake_are_friends(_db, _a, _b):
        return are_friends_flag

    async def fake_friend_ids(_db, _me):
        return [bob_id] if are_friends_flag else []

    monkeypatch.setattr("app.services.friends.are_friends", fake_are_friends)
    monkeypatch.setattr(presence_mod, "friend_ids", fake_friend_ids)

    ended_at = datetime.datetime.now(datetime.timezone.utc)

    # 1) WS presence broadcast skips a former friend even if both accepted the DIRECT chat.
    mgr = ConnectionManager()

    class _FakeWs:
        def __init__(self):
            self.client_state = WebSocketState.CONNECTED
            self.frames: list[dict] = []

        async def send_json(self, data):
            self.frames.append(data)

    bob_ws = _FakeWs()
    await mgr.connect(bob_ws, str(bob_id))
    mgr.join_room(bob_ws, f"conv:{conv_id}")

    class _RowsResult:
        def __init__(self, rows):
            self._rows = rows

        def all(self):
            return self._rows

    class _PresenceDb:
        def __init__(self, friendship_ended_at):
            self._ended = friendship_ended_at

        async def execute(self, _stmt):
            return _RowsResult([
                (conv_id, alice_id, True, ConversationTypeEnum.DIRECT, self._ended),
                (conv_id, bob_id, True, ConversationTypeEnum.DIRECT, self._ended),
            ])

    # Never friends: an accepted stranger chat shares presence.
    await presence_mod.broadcast_user_status(_PresenceDb(None), mgr, alice_id, is_online=True)
    assert len(bob_ws.frames) == 1
    bob_ws.frames.clear()

    await presence_mod.broadcast_user_status(_PresenceDb(ended_at), mgr, alice_id, is_online=True)
    assert bob_ws.frames == []

    are_friends_flag = True
    await presence_mod.broadcast_user_status(_PresenceDb(ended_at), mgr, alice_id, is_online=True)
    assert len(bob_ws.frames) == 1
    assert bob_ws.frames[0]["payload"]["is_online"] is True

    # 2) Sending DM raises PermissionError -> 403 CHAT_FORBIDDEN after unfriend, succeeds on re-friend.
    async def fake_assert_member(_db, _cid, _uid):
        return SimpleNamespace(user_id=_uid)

    monkeypatch.setattr(chat_svc, "assert_member", fake_assert_member)
    fake_conv = SimpleNamespace(
        id=conv_id,
        type=ConversationTypeEnum.DIRECT,
        members=[SimpleNamespace(user_id=alice_id), SimpleNamespace(user_id=bob_id)],
        updated_at=None,
        friendship_ended_at=ended_at,
    )

    class _ScalarRes:
        def __init__(self, val):
            self._val = val

        def scalar_one_or_none(self):
            return self._val

        def scalar_one(self):
            return self._val

    class _SendDb:
        async def execute(self, _stmt):
            return _ScalarRes(fake_conv)

        def add(self, _obj):
            return None

        async def flush(self):
            return None

        async def commit(self):
            return None

    are_friends_flag = False
    alice_user = SimpleNamespace(id=alice_id, email="a@test.local", hashed_password="x")
    app.dependency_overrides[get_current_user] = lambda: alice_user

    async def override_db():
        yield _SendDb()

    app.dependency_overrides[get_db] = override_db
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as c:
            res = await c.post(
                f"/v1/conversations/{conv_id}/messages",
                json={"content": "hi after unfriend"},
            )
        assert res.status_code == 403
        assert res.json()["error"]["code"] == "CHAT_FORBIDDEN"

        # History remains readable (get_messages does not gate on friendship).
        are_friends_flag = True

        async def fake_load_msg(_db, _mid, _cid):
            return SimpleNamespace(model_dump=lambda mode=None: {})

        monkeypatch.setattr(chat_svc, "_load_message_dto", fake_load_msg)
        msg = await chat_svc.send_message(_SendDb(), conv_id, alice_id, "hi again")
        assert msg is not None
    finally:
        app.dependency_overrides.clear()
