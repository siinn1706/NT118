"""Contract checks for POST /v1/conversations/ai."""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from fastapi import HTTPException
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError

from app.adapters.database import get_db
from app.api.v1.endpoints import conversations as conv_ep
from app.core.config import settings
from app.core.security import get_current_user
from app.main import app
from app.models.core import ConversationTypeEnum


def _conversation_payload() -> dict:
    now = datetime.datetime.now(datetime.timezone.utc).isoformat()
    return {
        "id": str(uuid.uuid4()),
        "type": "ai",
        "title": "HealthOS AI Assistant",
        "avatar_url": None,
        "participants": [],
        "last_message": None,
        "unread_count": 0,
        "is_muted": False,
        "is_pinned": False,
        "theme_id": None,
        "created_at": now,
        "updated_at": now,
    }


class _ScalarResult:
    def __init__(self, value):
        self.value = value

    def scalar_one_or_none(self):
        return self.value


class _FakeDb:
    def __init__(self, *results):
        self.results = list(results)
        self.commit_calls = 0

    async def execute(self, *_args, **_kwargs):
        if not self.results:
            raise AssertionError("Unexpected execute call")
        return self.results.pop(0)

    async def commit(self):
        self.commit_calls += 1


@pytest_asyncio.fixture
async def authed_client():
    fake_user = type(
        "User",
        (),
        {"id": uuid.uuid4(), "email": "chat-ai@local", "hashed_password": "x"},
    )()

    async def override_current_user():
        return fake_user

    app.dependency_overrides[get_current_user] = override_current_user
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        yield client, fake_user
    app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_list_conversations_commits_auto_created_ai_conversation(monkeypatch):
    user = SimpleNamespace(id=uuid.uuid4())
    db = _FakeDb()
    called: dict[str, object] = {}

    async def fake_get_conversations(db, user_id, presence_map=None):
        called["db"] = db
        called["user_id"] = user_id
        called["presence_map"] = presence_map
        return []

    monkeypatch.setattr(conv_ep.chat_svc, "get_conversations", fake_get_conversations)

    response = await conv_ep.list_conversations(user, db)

    assert response.total == 0
    assert called["db"] is db
    assert called["user_id"] == user.id
    assert isinstance(called["presence_map"], dict)
    assert db.commit_calls == 1


@pytest.mark.asyncio
async def test_create_ai_conversation_allows_empty_body(authed_client, monkeypatch):
    client, fake_user = authed_client

    class _FakeDb:
        def __init__(self):
            self.commit_calls = 0

        async def commit(self):
            self.commit_calls += 1

    db = _FakeDb()

    async def override_db():
        yield db

    app.dependency_overrides[get_db] = override_db
    called: dict[str, object] = {}

    async def fake_get_or_create_ai_conversation(*, db, user_id, initial_message=None, presence_map=None):
        called["db"] = db
        called["user_id"] = user_id
        called["initial_message"] = initial_message
        called["presence_map"] = presence_map
        return _conversation_payload()

    monkeypatch.setattr(conv_ep.chat_svc, "get_or_create_ai_conversation", fake_get_or_create_ai_conversation)
    try:
        res = await client.post("/v1/conversations/ai")
        assert res.status_code == 201
        assert res.json()["data"]["type"] == "ai"
        assert called["db"] is db
        assert called["user_id"] == fake_user.id
        assert called["initial_message"] is None
        assert isinstance(called["presence_map"], dict)
        assert db.commit_calls == 1
    finally:
        app.dependency_overrides.pop(get_db, None)


@pytest.mark.asyncio
async def test_create_ai_conversation_accepts_initial_message(authed_client, monkeypatch):
    client, fake_user = authed_client

    class _FakeDb:
        def __init__(self):
            self.commit_calls = 0

        async def commit(self):
            self.commit_calls += 1

    db = _FakeDb()

    async def override_db():
        yield db

    app.dependency_overrides[get_db] = override_db
    called: dict[str, object] = {}

    async def fake_get_or_create_ai_conversation(*, db, user_id, initial_message=None, presence_map=None):
        called["db"] = db
        called["user_id"] = user_id
        called["initial_message"] = initial_message
        called["presence_map"] = presence_map
        return _conversation_payload()

    monkeypatch.setattr(conv_ep.chat_svc, "get_or_create_ai_conversation", fake_get_or_create_ai_conversation)
    try:
        res = await client.post(
            "/v1/conversations/ai",
            json={"initial_message": "Summarize my health this week"},
        )
        assert res.status_code == 201
        assert res.json()["data"]["type"] == "ai"
        assert called["db"] is db
        assert called["user_id"] == fake_user.id
        assert called["initial_message"] == "Summarize my health this week"
        assert isinstance(called["presence_map"], dict)
        assert db.commit_calls == 1
    finally:
        app.dependency_overrides.pop(get_db, None)


@pytest.mark.asyncio
async def test_stream_message_uses_preferences_locale_without_profile_preferred_language(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    bot_id = uuid.uuid4()
    user_message_id = uuid.uuid4()
    db = _FakeDb(
        _ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)),
        _ScalarResult("en"),
    )
    captured: dict[str, object] = {}

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=user_message_id)

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    def fake_stream_assistant_response(**kwargs):
        captured.update(kwargs)

        async def generator():
            yield "event: done\ndata: {}\n\n"

        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    response = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="hello"),
        SimpleNamespace(),
        SimpleNamespace(id=user_id, profile=SimpleNamespace()),
        db,
    )

    assert response.status_code == 200
    assert captured["locale"] == "en"
    assert captured["assistant_sender_id"] == bot_id
    assert db.commit_calls == 2


@pytest.mark.asyncio
async def test_stream_message_prefers_request_locale_over_saved_preferences(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    bot_id = uuid.uuid4()
    user_message_id = uuid.uuid4()
    db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    captured: dict[str, object] = {}

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=user_message_id)

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    def fake_stream_assistant_response(**kwargs):
        captured.update(kwargs)

        async def generator():
            yield "event: done\ndata: {}\n\n"

        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    response = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="Mẹo để nhớ uống thuốc đều đặn", locale="vi"),
        SimpleNamespace(),
        SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en")),
        db,
    )

    assert response.status_code == 200
    assert captured["locale"] == "vi"
    assert db.results == []
    assert db.commit_calls == 2


@pytest.mark.asyncio
async def test_stream_message_maps_non_member_to_forbidden(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))

    async def fake_assert_member(*_args, **_kwargs):
        raise ValueError("You are not a member of this conversation.")

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)

    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="hello"),
            SimpleNamespace(),
            SimpleNamespace(id=user_id, profile=None),
            db,
    )

    assert exc_info.value.status_code == 403
    assert exc_info.value.detail["code"] == "CHAT_FORBIDDEN"


@pytest.mark.asyncio
async def test_stream_message_rejects_foreign_attachment_with_403(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    other_user_id = uuid.uuid4()
    db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fail_send_message(*_args, **_kwargs):
        raise AssertionError("send_message must not be called for unauthorized attachment")

    def fail_stream(*_args, **_kwargs):
        raise AssertionError("stream_assistant_response must not be called for unauthorized attachment")

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fail_send_message)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fail_stream)

    foreign_id = f"chat-images/{other_user_id}/{conversation_id}/{uuid.uuid4()}.jpg"
    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="Check this", attachment_ids=[foreign_id]),
            SimpleNamespace(),
            SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en")),
            db,
        )

    assert exc_info.value.status_code == 403
    assert exc_info.value.detail["code"] == "CHAT_ATTACHMENT_FORBIDDEN"


@pytest.mark.asyncio
async def test_stream_message_forwards_owned_image_parts_to_stream(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    bot_id = uuid.uuid4()
    user_message_id = uuid.uuid4()
    own_id = f"chat-images/{user_id}/{conversation_id}/{uuid.uuid4()}.png"
    db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    captured: dict[str, object] = {}

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=user_message_id)

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    async def fake_load_vision_image_parts(authorized):
        captured["authorized"] = authorized
        return [{"type": "image_url", "image_url": {"url": "data:image/png;base64,AAAA"}}]

    def fake_stream_assistant_response(**kwargs):
        captured.update(kwargs)

        async def generator():
            yield "event: done\ndata: {}\n\n"

        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "load_vision_image_parts", fake_load_vision_image_parts)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    response = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="What is this?", attachment_ids=[own_id], locale="en"),
        SimpleNamespace(),
        SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en")),
        db,
    )

    assert response.status_code == 200
    assert captured["image_parts"] == [
        {"type": "image_url", "image_url": {"url": "data:image/png;base64,AAAA"}}
    ]
    assert captured["authorized"][0].key == own_id


@pytest.mark.asyncio
async def test_stream_message_skips_image_load_when_ai_vision_disabled_and_still_checks_403(
    monkeypatch,
):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    other_user_id = uuid.uuid4()
    bot_id = uuid.uuid4()
    user_message_id = uuid.uuid4()
    own_id = f"chat-images/{user_id}/{conversation_id}/{uuid.uuid4()}.png"
    foreign_id = f"chat-images/{other_user_id}/{conversation_id}/{uuid.uuid4()}.png"

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=user_message_id)

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    async def fail_load_vision_image_parts(*_args, **_kwargs):
        raise AssertionError("storage download must not run when vision is disabled")

    captured: dict[str, object] = {}

    def fake_stream_assistant_response(**kwargs):
        captured.update(kwargs)

        async def generator():
            yield "event: done\ndata: {}\n\n"

        return generator()

    monkeypatch.setattr(settings, "ai_vision_enabled", False)
    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "load_vision_image_parts", fail_load_vision_image_parts)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    # Foreign attachment still rejected with 403 even when vision is disabled.
    db_forbidden = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="What is this?", attachment_ids=[foreign_id], locale="en"),
            SimpleNamespace(),
            SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en")),
            db_forbidden,
        )
    assert exc_info.value.status_code == 403

    # Owned attachment skips storage download and passes vision_ignored_count=1.
    db_ok = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    response = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="What is this?", attachment_ids=[own_id], locale="en"),
        SimpleNamespace(),
        SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en")),
        db_ok,
    )
    assert response.status_code == 200
    assert "image_parts" not in captured
    assert captured["vision_ignored_count"] == 1


def test_send_message_body_caps_attachment_id_length():
    accepted = conv_ep.SendMessageBody(content="xem ảnh", attachment_ids=["a" * 255])
    assert accepted.attachment_ids == ["a" * 255]

    with pytest.raises(ValidationError):
        conv_ep.SendMessageBody(content="xem ảnh", attachment_ids=["a" * 256])


async def _drain_stream(response) -> None:
    async for _chunk in response.body_iterator:
        pass


@pytest.mark.asyncio
async def test_stream_message_rate_limits_non_emergency_and_exempts_emergency(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    bot_id = uuid.uuid4()

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=uuid.uuid4())

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    def fake_stream_assistant_response(**_kwargs):
        async def generator():
            yield "event: done\ndata: {}\n\n"
        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    user = SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en"))
    for _ in range(settings.ai_chat_user_rate_per_minute):
        db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
        resp = await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="Hello doctor", locale="en"),
            SimpleNamespace(),
            user,
            db,
        )
        await _drain_stream(resp)

    db_11 = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    with pytest.raises(HTTPException) as exc_info:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="11th message", locale="en"),
            SimpleNamespace(),
            user,
            db_11,
        )
    assert exc_info.value.status_code == 429
    assert exc_info.value.detail["code"] == "AI_RATE_LIMITED"

    # Emergency message bypasses the rate limit.
    db_emerg = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    emerg_resp = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="I have severe chest pain and cannot breathe", locale="en"),
        SimpleNamespace(),
        user,
        db_emerg,
    )
    assert emerg_resp.status_code == 200
    await _drain_stream(emerg_resp)


@pytest.mark.asyncio
async def test_stream_message_concurrency_guard_and_413_slot_release(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()
    bot_id = uuid.uuid4()
    own_id = f"chat-images/{user_id}/{conversation_id}/{uuid.uuid4()}.png"

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=uuid.uuid4())

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return bot_id

    def fake_stream_assistant_response(**_kwargs):
        async def generator():
            yield "event: delta\ndata: {}\n\n"
            yield "event: done\ndata: {}\n\n"
        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    user = SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en"))

    # Start first stream without draining it yet -> holds the concurrency slot.
    db1 = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    resp1 = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="First", locale="en"),
        SimpleNamespace(),
        user,
        db1,
    )

    # Second concurrent stream gets 429 AI_BUSY.
    db2 = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    with pytest.raises(HTTPException) as busy_exc:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="Second", locale="en"),
            SimpleNamespace(),
            user,
            db2,
        )
    assert busy_exc.value.status_code == 429
    assert busy_exc.value.detail["code"] == "AI_BUSY"

    await _drain_stream(resp1)

    # Rejected attachment (413) must not leak the concurrency slot.
    async def fail_413(*_args, **_kwargs):
        raise conv_ep.ChatAttachmentTooLargeError("too large")

    monkeypatch.setattr(conv_ep, "validate_and_resolve_attachments", fail_413)
    db3 = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    with pytest.raises(HTTPException) as exc_413:
        await conv_ep.stream_message(
            conversation_id,
            conv_ep.SendMessageBody(content="Check photo", attachment_ids=[own_id], locale="en"),
            SimpleNamespace(),
            user,
            db3,
        )
    assert exc_413.value.status_code == 413

    # Next normal message succeeds (slot was never leaked).
    db4 = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    resp4 = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="After 413", locale="en"),
        SimpleNamespace(),
        user,
        db4,
    )
    assert resp4.status_code == 200
    await _drain_stream(resp4)


@pytest.mark.asyncio
async def test_stream_message_releases_slot_when_client_leaves_before_first_chunk(monkeypatch):
    conversation_id = uuid.uuid4()
    user_id = uuid.uuid4()

    async def fake_assert_member(*_args, **_kwargs):
        return None

    async def fake_send_message(*_args, **_kwargs):
        return SimpleNamespace(id=uuid.uuid4())

    async def fake_ensure_ai_bot_member(*_args, **_kwargs):
        return uuid.uuid4()

    def fake_stream_assistant_response(**_kwargs):
        async def generator():
            yield "event: done\ndata: {}\n\n"
        return generator()

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    monkeypatch.setattr(conv_ep.chat_svc, "send_message", fake_send_message)
    monkeypatch.setattr(conv_ep.ai_bot, "ensure_ai_bot_member", fake_ensure_ai_bot_member)
    monkeypatch.setattr(conv_ep, "stream_assistant_response", fake_stream_assistant_response)

    user = SimpleNamespace(id=user_id, profile=SimpleNamespace(preferred_language="en"))
    db = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    resp = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="Hi", locale="en"),
        SimpleNamespace(),
        user,
        db,
    )

    async def receive():
        return {"type": "http.disconnect"}

    async def send(_message):
        raise OSError("client went away")

    scope = {"type": "http", "asgi": {"spec_version": "2.4"}}
    # Starlette turns the OSError from send() into ClientDisconnect.
    with pytest.raises(Exception):
        await resp(scope, receive, send)

    # The body generator never started, yet the slot must be free for the next message.
    db_next = _FakeDb(_ScalarResult(SimpleNamespace(id=conversation_id, type=ConversationTypeEnum.AI)))
    resp_next = await conv_ep.stream_message(
        conversation_id,
        conv_ep.SendMessageBody(content="Again", locale="en"),
        SimpleNamespace(),
        user,
        db_next,
    )
    assert resp_next.status_code == 200
    await _drain_stream(resp_next)
