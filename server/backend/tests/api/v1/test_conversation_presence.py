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
from app.models.core import Conversation, ConversationMember, User
from app.models.social import Friendship

pytestmark = pytest.mark.skipif(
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


@pytest.mark.asyncio
async def test_stranger_dm_hides_presence_until_accepted(presence_env, monkeypatch):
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

        # While Bob has not accepted the DM request, Alice must see Bob as offline.
        detail_res = await client.get(
            f"/v1/conversations/{conv_id}",
            headers=_auth_header(alice),
        )
        assert detail_res.status_code == 200
        participants = _participant_map(detail_res.json()["data"])
        assert participants[str(bob.id)]["is_online"] is False
        assert participants[str(alice.id)]["is_online"] is True

        list_res = await client.get("/v1/conversations", headers=_auth_header(alice))
        assert list_res.status_code == 200
        dm = next(c for c in list_res.json()["data"] if c["id"] == conv_id)
        assert _participant_map(dm)[str(bob.id)]["is_online"] is False

        # Once Bob accepts the conversation, all members are accepted so presence is visible.
        accept_res = await client.post(
            f"/v1/conversations/{conv_id}/accept",
            headers=_auth_header(bob),
        )
        assert accept_res.status_code == 204

        after_detail = await client.get(
            f"/v1/conversations/{conv_id}",
            headers=_auth_header(alice),
        )
        assert after_detail.status_code == 200
        assert _participant_map(after_detail.json()["data"])[str(bob.id)]["is_online"] is True

        after_list = await client.get("/v1/conversations", headers=_auth_header(alice))
        dm_after = next(c for c in after_list.json()["data"] if c["id"] == conv_id)
        assert _participant_map(dm_after)[str(bob.id)]["is_online"] is True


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
