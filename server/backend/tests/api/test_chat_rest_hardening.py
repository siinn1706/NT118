"""/v1/chat REST: persistence of lazily-created rows, rate limits, error
mapping, and race-safe reaction/pin inserts."""
from __future__ import annotations

import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest
from fastapi import HTTPException
from sqlalchemy.exc import IntegrityError

from app.api.v1 import chat_rest
from app.core.rate_limit import rate_limit_conversation_create
from app.services import chat as chat_svc


def _user():
    return SimpleNamespace(id=uuid.uuid4())


@pytest.mark.asyncio
async def test_list_conversations_commits(monkeypatch):
    monkeypatch.setattr(chat_rest.chat_svc, "get_conversations", AsyncMock(return_value=[]))
    db = MagicMock()
    db.commit = AsyncMock()

    response = await chat_rest.list_conversations(_user(), db)

    assert response.total == 0
    db.commit.assert_awaited_once()


def test_create_conversation_is_rate_limited():
    route = next(
        r for r in chat_rest.router.routes
        if r.path == "/chat/conversations" and "POST" in r.methods
    )
    assert any(dep.dependency is rate_limit_conversation_create for dep in route.dependencies)


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("raised", "status", "code"),
    [
        (chat_svc.ChatMessageNotFound("gone"), 404, "CHAT_MESSAGE_NOT_FOUND"),
        (ValueError("not a member"), 403, "CHAT_FORBIDDEN"),
        (PermissionError("nope"), 403, "CHAT_FORBIDDEN"),
    ],
)
@pytest.mark.parametrize("action", ["pin_message", "unpin_message"])
async def test_pin_errors_map_to_403_or_404(monkeypatch, raised, status, code, action):
    monkeypatch.setattr(chat_rest.chat_svc, action, AsyncMock(side_effect=raised))
    db = MagicMock()
    db.commit = AsyncMock()

    with pytest.raises(HTTPException) as exc_info:
        await getattr(chat_rest, action)(uuid.uuid4(), uuid.uuid4(), _user(), db)

    assert exc_info.value.status_code == status
    assert exc_info.value.detail["code"] == code
    db.commit.assert_not_awaited()


@pytest.mark.asyncio
async def test_reaction_permission_error_is_403(monkeypatch):
    monkeypatch.setattr(
        chat_rest.chat_svc, "react_to_message", AsyncMock(side_effect=PermissionError("blocked"))
    )
    with pytest.raises(HTTPException) as exc_info:
        await chat_rest.react_to_message(
            uuid.uuid4(), uuid.uuid4(), SimpleNamespace(emoji="👍"), _user(), MagicMock()
        )
    assert exc_info.value.status_code == 403


class _Savepoint:
    def __init__(self, db):
        self.db = db

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, tb):
        if exc_type is not None:
            self.db.rolled_back += 1
        return False


class _RaceDb:
    """Message lookups succeed; the insert flush loses a uniqueness race."""

    def __init__(self, existing=None):
        self.rolled_back = 0
        self.existing = existing
        self.added = []

    def begin_nested(self):
        return _Savepoint(self)

    async def execute(self, _stmt):
        existing = self.existing

        class _Result:
            def scalar_one_or_none(self_inner):
                return existing

        self.existing = None  # first call is the message check
        return _Result()

    def add(self, row):
        self.added.append(row)

    async def flush(self):
        raise IntegrityError("INSERT", {}, Exception("duplicate key"))


@pytest.mark.asyncio
async def test_concurrent_duplicate_reaction_is_absorbed(monkeypatch):
    monkeypatch.setattr(chat_svc, "assert_member", AsyncMock())
    dto = object()
    load = AsyncMock(return_value=dto)
    monkeypatch.setattr(chat_svc, "_load_message_dto", load)
    db = _RaceDb(existing=SimpleNamespace(id=uuid.uuid4()))

    result = await chat_svc.react_to_message(db, uuid.uuid4(), uuid.uuid4(), uuid.uuid4(), "👍")

    assert result is dto
    assert db.rolled_back == 1
    load.assert_awaited_once()


@pytest.mark.asyncio
async def test_concurrent_duplicate_pin_is_absorbed(monkeypatch):
    monkeypatch.setattr(chat_svc, "assert_member", AsyncMock())
    db = _RaceDb(existing=SimpleNamespace(id=uuid.uuid4()))

    await chat_svc.pin_message(db, uuid.uuid4(), uuid.uuid4(), uuid.uuid4())

    assert db.rolled_back == 1
