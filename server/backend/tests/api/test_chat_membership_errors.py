"""Non-members get 403 CHAT_FORBIDDEN (not 400 CHAT_ERROR) from conversation routes.

The real chat service runs against a session whose membership lookups find no
row, so each case exercises the service's not-a-member path end to end without
a database.
"""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest
from fastapi import HTTPException

from app.api.v1 import chat_rest
from app.api.v1.endpoints import conversations as conv_ep
from app.models.core import ConversationTypeEnum
from app.schemas.chat import AddMembersBody, ConversationDTO, ConversationSettingsBody, UpdateGroupMetadataBody
from app.services import chat as chat_svc


class _Result:
    def __init__(self, value) -> None:
        self._value = value

    def scalar_one_or_none(self):
        return self._value


def _non_member_db() -> MagicMock:
    """Session where every single-row lookup (membership included) finds nothing."""
    db = MagicMock()
    db.execute = AsyncMock(return_value=_Result(None))
    db.commit = AsyncMock()
    db.flush = AsyncMock()
    return db


def _user():
    return SimpleNamespace(id=uuid.uuid4())


def _assert_forbidden(exc: HTTPException) -> None:
    assert exc.status_code == 403
    assert exc.detail["code"] == "CHAT_FORBIDDEN"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "call",
    [
        pytest.param(lambda cid, user, db: conv_ep.reject_conversation(cid, user, db), id="reject"),
        pytest.param(lambda cid, user, db: conv_ep.accept_conversation(cid, user, db), id="accept"),
        pytest.param(
            lambda cid, user, db: conv_ep.add_group_members(cid, AddMembersBody(user_ids=[uuid.uuid4()]), user, db),
            id="add-members",
        ),
        pytest.param(
            lambda cid, user, db: conv_ep.update_group_metadata(cid, UpdateGroupMetadataBody(title="Walkers"), user, db),
            id="patch-conversation",
        ),
        pytest.param(lambda cid, user, db: conv_ep.leave_group(cid, user, db), id="leave"),
        pytest.param(
            lambda cid, user, db: conv_ep.remove_group_member(cid, uuid.uuid4(), user, db),
            id="remove-member",
        ),
        pytest.param(
            lambda cid, user, db: conv_ep.update_conversation_settings(
                cid, ConversationSettingsBody(is_muted=True), user, db
            ),
            id="settings",
        ),
    ],
)
async def test_conversation_routes_return_403_for_non_members(call):
    db = _non_member_db()

    with pytest.raises(HTTPException) as exc_info:
        await call(uuid.uuid4(), _user(), db)

    _assert_forbidden(exc_info.value)
    db.commit.assert_not_awaited()


@pytest.mark.asyncio
async def test_leaving_a_group_twice_is_forbidden_not_bad_request(monkeypatch):
    conversation_id = uuid.uuid4()
    user = _user()
    member = SimpleNamespace(role="member")
    group = SimpleNamespace(type=ConversationTypeEnum.GROUP)
    ws = MagicMock()
    ws.send_to_user = AsyncMock()
    monkeypatch.setattr(conv_ep, "ws_manager", ws)
    monkeypatch.setattr(conv_ep, "_notify_conversation", AsyncMock())
    monkeypatch.setattr(conv_ep, "_notify_conversation_members", AsyncMock())

    first_db = _non_member_db()
    first_db.execute = AsyncMock(side_effect=[_Result(member), _Result(group)])
    first_db.delete = AsyncMock()
    await conv_ep.leave_group(conversation_id, user, first_db)
    first_db.delete.assert_awaited_once_with(member)

    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.leave_group(conversation_id, user, _non_member_db())
    _assert_forbidden(exc_info.value)


@pytest.mark.asyncio
async def test_non_membership_validation_errors_stay_400():
    member = SimpleNamespace(role="owner")
    direct = SimpleNamespace(type=ConversationTypeEnum.DIRECT)
    db = _non_member_db()
    db.execute = AsyncMock(side_effect=[_Result(member), _Result(direct)])

    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.update_group_metadata(uuid.uuid4(), UpdateGroupMetadataBody(title="Walkers"), _user(), db)

    assert exc_info.value.status_code == 400
    assert exc_info.value.detail["code"] == "CHAT_ERROR"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "call",
    [
        pytest.param(lambda cid, user, db: chat_rest.reject_conversation(cid, user, db), id="reject"),
        pytest.param(lambda cid, user, db: chat_rest.accept_conversation(cid, user, db), id="accept"),
        pytest.param(
            lambda cid, user, db: chat_rest.update_conversation_settings(
                cid, ConversationSettingsBody(is_muted=True), user, db
            ),
            id="settings",
        ),
    ],
)
async def test_chat_rest_routes_return_403_for_non_members(call):
    db = _non_member_db()

    with pytest.raises(HTTPException) as exc_info:
        await call(uuid.uuid4(), _user(), db)

    _assert_forbidden(exc_info.value)


@pytest.mark.asyncio
async def test_removing_another_member_still_returns_the_conversation(monkeypatch):
    conversation_id = uuid.uuid4()
    now = datetime.datetime.now(datetime.timezone.utc)
    dto = ConversationDTO(
        id=conversation_id,
        type="group",
        title="Walkers",
        participants=[],
        created_at=now,
        updated_at=now,
    )
    monkeypatch.setattr(conv_ep.chat_svc, "remove_group_member", AsyncMock(return_value=dto))
    ws = MagicMock()
    ws.send_to_user = AsyncMock()
    monkeypatch.setattr(conv_ep, "ws_manager", ws)
    db = MagicMock()
    db.commit = AsyncMock()

    response = await conv_ep.remove_group_member(conversation_id, uuid.uuid4(), _user(), db)

    assert response.data.id == conversation_id


def test_not_member_error_is_still_a_value_error():
    """Existing `except ValueError` handlers (WS, message routes) keep catching it."""
    assert issubclass(chat_svc.ChatNotMemberError, ValueError)
