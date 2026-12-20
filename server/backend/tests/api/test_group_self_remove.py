"""Removing yourself from a group (DELETE /members/{self}) behaves like leaving."""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest

from app.api.v1.endpoints import conversations as conv_ep
from app.models.core import ConversationTypeEnum
from app.schemas.chat import ConversationDTO
from app.services import chat as chat_svc


def _dto(conversation_id: uuid.UUID, participants: list | None = None) -> ConversationDTO:
    now = datetime.datetime.now(datetime.timezone.utc)
    return ConversationDTO(
        id=conversation_id,
        type="group",
        title="Walkers",
        participants=participants or [],
        created_at=now,
        updated_at=now,
    )


class _Result:
    def __init__(self, value) -> None:
        self._value = value

    def scalar_one_or_none(self):
        return self._value


@pytest.mark.asyncio
async def test_service_self_remove_returns_reloaded_dto(monkeypatch):
    conversation_id = uuid.uuid4()
    actor_id = uuid.uuid4()
    calls: list[str] = []

    async def fake_assert_member(_db, _cid, _uid):
        return SimpleNamespace(role="member")

    async def fake_leave(_db, cid, uid):
        calls.append(f"leave:{cid}:{uid}")

    reloaded = SimpleNamespace(id=conversation_id)

    async def fake_reload(_db, cid):
        calls.append(f"reload:{cid}")
        return reloaded

    async def fake_build(_db, conv, uid):
        assert conv is reloaded and uid == actor_id
        return _dto(conversation_id)

    monkeypatch.setattr(chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(chat_svc, "leave_group", fake_leave)
    monkeypatch.setattr(chat_svc, "_reload_conversation", fake_reload)
    monkeypatch.setattr(chat_svc, "_build_conversation_dto", fake_build)
    db = MagicMock()
    db.execute = AsyncMock(return_value=_Result(SimpleNamespace(type=ConversationTypeEnum.GROUP)))

    dto = await chat_svc.remove_group_member(db, conversation_id, actor_id, actor_id)

    assert isinstance(dto, ConversationDTO)
    assert calls == [f"leave:{conversation_id}:{actor_id}", f"reload:{conversation_id}"]


@pytest.mark.asyncio
@pytest.mark.parametrize("members_left", [True, False])
async def test_endpoint_self_remove_returns_204_like_leave_and_leaves_ws_room(monkeypatch, members_left):
    conversation_id = uuid.uuid4()
    user = SimpleNamespace(id=uuid.uuid4())
    participants = [{"id": str(uuid.uuid4()), "display_name": "Bao"}] if members_left else []
    dto = ConversationDTO.model_validate({**_dto(conversation_id).model_dump(), "participants": participants})

    monkeypatch.setattr(conv_ep.chat_svc, "remove_group_member", AsyncMock(return_value=dto))
    ws = MagicMock()
    ws.send_to_user = AsyncMock()
    monkeypatch.setattr(conv_ep, "ws_manager", ws)
    notify = AsyncMock()
    notify_members = AsyncMock()
    monkeypatch.setattr(conv_ep, "_notify_conversation", notify)
    monkeypatch.setattr(conv_ep, "_notify_conversation_members", notify_members)
    db = MagicMock()
    db.commit = AsyncMock()

    response = await conv_ep.remove_group_member(conversation_id, user.id, user, db)

    assert response.status_code == 204
    assert response.body == b""
    db.commit.assert_awaited_once()
    ws.leave_user_room.assert_called_once_with(str(user.id), f"conv:{conversation_id}")
    assert notify.await_count == (1 if members_left else 0)
    assert notify_members.await_count == (1 if members_left else 0)
