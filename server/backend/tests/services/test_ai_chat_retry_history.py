"""History sent to the model when the user retries a message whose reply failed."""
from __future__ import annotations

import datetime
import uuid

import pytest
import pytest_asyncio
from sqlalchemy import delete

from app.adapters.database import AsyncSessionLocal, engine
from app.models import health_goal  # noqa: F401  (force mapper configuration)
from app.models.core import (
    Conversation,
    ConversationTypeEnum,
    Message,
    MessageContentTypeEnum,
    MessageStatusEnum,
    User,
)
from app.services import ai_chat_orchestrator

pytestmark = pytest.mark.asyncio

_START = datetime.datetime(2026, 12, 25, 8, 0, tzinfo=datetime.timezone.utc)


@pytest_asyncio.fixture
async def chat():
    """An AI conversation as (conversation id, user id, bot id)."""
    ids = []
    async with AsyncSessionLocal() as db:
        for name in ("retry", "bot"):
            uid = uuid.uuid4()
            ids.append(uid)
            db.add(
                User(
                    id=uid,
                    email=f"{name}-{uid.hex[:8]}@example.com",
                    username=f"{name}_{uid.hex[:8]}",
                    display_name=name,
                    hashed_password="x",
                )
            )
        await db.flush()
        conv = Conversation(type=ConversationTypeEnum.AI, created_by=ids[0])
        db.add(conv)
        await db.commit()
        conv_id = conv.id
    try:
        yield conv_id, ids[0], ids[1]
    finally:
        async with AsyncSessionLocal() as db:
            await db.execute(delete(Conversation).where(Conversation.id == conv_id))
            await db.execute(delete(User).where(User.id.in_(ids)))
            await db.commit()
        await engine.dispose()


async def _add(conv_id, sender_id, minute, content, status=MessageStatusEnum.COMPLETED) -> uuid.UUID:
    async with AsyncSessionLocal() as db:
        msg = Message(
            conversation_id=conv_id,
            sender_id=sender_id,
            content=content,
            content_type=MessageContentTypeEnum.TEXT,
            status=status.value,
            created_at=_START + datetime.timedelta(minutes=minute),
        )
        db.add(msg)
        await db.commit()
        return msg.id


async def _history(chat, **kwargs):
    async with AsyncSessionLocal() as db:
        return await ai_chat_orchestrator._load_recent_history(db, *chat, **kwargs)


@pytest.mark.parametrize(
    "status",
    [MessageStatusEnum.FAILED, MessageStatusEnum.STOPPED, MessageStatusEnum.COMPLETED],
)
async def test_retry_history_ends_with_the_message_being_answered(chat, status):
    conv_id, user_id, bot_id = chat
    await _add(conv_id, user_id, 0, "Chào bạn")
    await _add(conv_id, bot_id, 1, "Chào bạn, tôi giúp gì được?")
    asked = await _add(conv_id, user_id, 2, "Gợi ý bài tập nhẹ")
    await _add(conv_id, bot_id, 3, "Trợ lý AI tạm thời không phản hồi.", status)

    history = await _history(chat, limit=20, up_to_message_id=asked)

    assert [(t["role"], t["content"]) for t in history] == [
        ("user", "Chào bạn"),
        ("assistant", "Chào bạn, tôi giúp gì được?"),
        ("user", "Gợi ý bài tập nhẹ"),
    ]


async def test_retry_history_keeps_the_question_after_many_failed_attempts(chat):
    conv_id, user_id, bot_id = chat
    asked = await _add(conv_id, user_id, 0, "Gợi ý bài tập nhẹ")
    for minute in range(1, 6):
        await _add(conv_id, bot_id, minute, "lỗi", MessageStatusEnum.FAILED)

    history = await _history(chat, limit=3, up_to_message_id=asked)

    assert history == [{"role": "user", "content": "Gợi ý bài tập nhẹ"}]


async def test_history_without_a_target_message_is_unchanged(chat):
    conv_id, user_id, bot_id = chat
    await _add(conv_id, user_id, 0, "Chào bạn")
    await _add(conv_id, bot_id, 1, "Chào bạn, tôi giúp gì được?")

    history = await _history(chat, limit=20)

    assert [t["role"] for t in history] == ["user", "assistant"]
