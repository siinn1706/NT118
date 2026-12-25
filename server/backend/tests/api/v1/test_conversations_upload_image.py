"""Contract checks for chat image attachment upload, serving, and ownership."""
from __future__ import annotations

import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError
from sqlalchemy.dialects import postgresql

from app.adapters.database import get_db
from app.api.v1.endpoints import conversations as conv_ep
from app.core.security import get_current_user
from app.main import app
from app.models.core import ConversationTypeEnum
from app.schemas.chat import AttachmentDTO
from app.services import chat as chat_svc

PNG_BYTES = b"\x89PNG\r\n\x1a\n" + (b"\x00" * 32)


class _ScalarResult:
    def __init__(self, scalar=None, scalars_all=None):
        self._scalar = scalar
        self._scalars_all = scalars_all or []

    def scalar_one_or_none(self):
        return self._scalar

    def scalars(self):
        return SimpleNamespace(all=lambda: self._scalars_all)


class _FakeDb:
    def __init__(self, results=None):
        self._results = list(results or [])
        self.commits = 0
        self.statements = []

    async def execute(self, stmt):
        self.statements.append(stmt)
        if self._results:
            return self._results.pop(0)
        return _ScalarResult(None)

    async def commit(self):
        self.commits += 1

    async def flush(self):
        return None


@pytest_asyncio.fixture
async def authed_client(monkeypatch):
    fake_user = type(
        "User",
        (),
        {"id": uuid.uuid4(), "email": "chat-upload@local", "hashed_password": "x"},
    )()
    fake_db = _FakeDb()

    async def override_current_user():
        return fake_user

    async def override_db():
        yield fake_db

    async def fake_assert_member(_db, _conv_id, _user_id):
        return SimpleNamespace(user_id=fake_user.id)

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", fake_assert_member)
    app.dependency_overrides[get_current_user] = override_current_user
    app.dependency_overrides[get_db] = override_db
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        yield client, fake_user, fake_db
    app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_upload_chat_image_requires_conversation_id(authed_client):
    client, _fake_user, _db = authed_client
    res = await client.post(
        "/v1/conversations/uploads/image",
        files={"image": ("chat.png", PNG_BYTES, "image/png")},
    )
    assert res.status_code == 422


@pytest.mark.asyncio
async def test_upload_chat_image_scopes_key_and_returns_api_url(authed_client, monkeypatch):
    client, fake_user, _db = authed_client
    conv_id = uuid.uuid4()
    captured: dict[str, object] = {}

    def fake_upload_file(*, bucket: str, key: str, file_bytes: bytes, content_type: str):
        captured.update({
            "bucket": bucket,
            "key": key,
            "file_bytes": file_bytes,
            "content_type": content_type,
        })
        return f"http://minio:9000/{bucket}/{key}"

    monkeypatch.setattr(conv_ep, "upload_file", fake_upload_file)

    res = await client.post(
        f"/v1/conversations/uploads/image?conversation_id={conv_id}",
        files={"image": ("chat.png", PNG_BYTES, "image/png")},
    )

    assert res.status_code == 201
    payload = res.json()["data"]
    assert payload["id"].startswith(f"chat-images/{fake_user.id}/{conv_id}/")
    assert payload["id"] == str(captured["key"])
    assert payload["url"] == f"/v1/conversations/{conv_id}/attachments/{payload['id']}"
    assert payload["name"] == "chat.png"
    assert payload["size"] == len(PNG_BYTES)
    assert payload["mime_type"] == "image/png"


@pytest.mark.asyncio
async def test_upload_chat_image_rejects_unsupported_bytes(authed_client):
    client, _fake_user, _db = authed_client
    conv_id = uuid.uuid4()

    res = await client.post(
        f"/v1/conversations/uploads/image?conversation_id={conv_id}",
        files={"image": ("chat.txt", b"not an image", "text/plain")},
    )

    assert res.status_code == 415
    body = res.json()
    error_payload = body.get("detail", body)
    assert error_payload["error"]["code"] == "UNSUPPORTED_MEDIA_TYPE"


@pytest.mark.asyncio
async def test_upload_chat_image_rejects_empty_file(authed_client):
    client, _fake_user, _db = authed_client
    conv_id = uuid.uuid4()

    res = await client.post(
        f"/v1/conversations/uploads/image?conversation_id={conv_id}",
        files={"image": ("empty.png", b"", "image/png")},
    )

    assert res.status_code == 400
    body = res.json()
    error_payload = body.get("detail", body)
    assert error_payload["error"]["code"] == "EMPTY_FILE"


@pytest.mark.asyncio
async def test_get_chat_attachment_serves_member_and_blocks_wrong_conv_or_non_member(
    authed_client, monkeypatch
):
    client, fake_user, fake_db = authed_client
    conv_id = uuid.uuid4()
    other_conv_id = uuid.uuid4()
    file_id = uuid.uuid4()
    own_key = f"chat-images/{fake_user.id}/{conv_id}/{file_id}.png"

    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
    ]

    def fake_read(bucket, key):
        assert key == own_key
        return PNG_BYTES, "image/png"

    monkeypatch.setattr(conv_ep, "read_object_with_meta", fake_read)

    res = await client.get(f"/v1/conversations/{conv_id}/attachments/{own_key}")
    assert res.status_code == 200
    assert res.content == PNG_BYTES
    assert res.headers["content-type"] == "image/png"
    assert "private" in res.headers["cache-control"]
    assert res.headers["x-content-type-options"] == "nosniff"

    # Wrong conversation key returns 404.
    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=other_conv_id, type=ConversationTypeEnum.AI)),
    ]
    wrong_conv = await client.get(f"/v1/conversations/{other_conv_id}/attachments/{own_key}")
    assert wrong_conv.status_code == 404

    # Non-member returns 403.
    async def deny_member(_db, _cid, _uid):
        raise ValueError("not a member")

    monkeypatch.setattr(conv_ep.chat_svc, "assert_member", deny_member)
    forbidden = await client.get(f"/v1/conversations/{conv_id}/attachments/{own_key}")
    assert forbidden.status_code == 403


@pytest.mark.asyncio
async def test_get_legacy_chat_attachment_looks_up_only_the_referencing_message(
    authed_client, monkeypatch
):
    client, fake_user, fake_db = authed_client
    conv_id = uuid.uuid4()
    legacy_key = f"chat-images/{fake_user.id}/{uuid.uuid4()}.png"

    def fake_read(bucket, key):
        assert key == legacy_key
        return PNG_BYTES, "image/png"

    monkeypatch.setattr(conv_ep, "read_object_with_meta", fake_read)

    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
        _ScalarResult(fake_user.id),
        _ScalarResult(uuid.uuid4()),
    ]
    res = await client.get(f"/v1/conversations/{conv_id}/attachments/{legacy_key}")
    assert res.status_code == 200
    assert res.content == PNG_BYTES

    lookup_sql = str(fake_db.statements[-1].compile(dialect=postgresql.dialect()))
    assert "@>" in lookup_sql
    assert "LIMIT" in lookup_sql

    # No message in the conversation references the key.
    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
        _ScalarResult(fake_user.id),
        _ScalarResult(None),
    ]
    missing = await client.get(f"/v1/conversations/{conv_id}/attachments/{legacy_key}")
    assert missing.status_code == 404


@pytest.mark.asyncio
async def test_get_chat_attachment_returns_404_when_storage_missing(authed_client, monkeypatch):
    client, fake_user, fake_db = authed_client
    conv_id = uuid.uuid4()
    key = f"chat-images/{fake_user.id}/{conv_id}/{uuid.uuid4()}.png"
    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
    ]

    def missing_read(bucket, key):
        raise FileNotFoundError(key)

    monkeypatch.setattr(conv_ep, "read_object_with_meta", missing_read)
    res = await client.get(f"/v1/conversations/{conv_id}/attachments/{key}")
    assert res.status_code == 404


@pytest.mark.asyncio
async def test_get_chat_attachment_returns_503_when_storage_unavailable(authed_client, monkeypatch):
    client, fake_user, fake_db = authed_client
    conv_id = uuid.uuid4()
    key = f"chat-images/{fake_user.id}/{conv_id}/{uuid.uuid4()}.png"
    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
    ]

    def broken_read(bucket, key):
        raise RuntimeError("Storage read failed: connection refused")

    monkeypatch.setattr(conv_ep, "read_object_with_meta", broken_read)
    res = await client.get(f"/v1/conversations/{conv_id}/attachments/{key}")
    assert res.status_code == 503
    body = res.json()
    error_payload = body.get("detail", body)
    assert error_payload["error"]["code"] == "STORAGE_UNAVAILABLE"


@pytest.mark.asyncio
async def test_get_chat_attachment_downgrades_unexpected_content_type(authed_client, monkeypatch):
    client, fake_user, fake_db = authed_client
    conv_id = uuid.uuid4()
    key = f"chat-images/{fake_user.id}/{conv_id}/{uuid.uuid4()}.png"
    fake_db._results = [
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI)),
    ]
    monkeypatch.setattr(
        conv_ep, "read_object_with_meta", lambda bucket, key: (b"<script>alert(1)</script>", "text/html")
    )

    res = await client.get(f"/v1/conversations/{conv_id}/attachments/{key}")
    assert res.status_code == 200
    assert res.headers["content-type"] == "application/octet-stream"
    assert res.headers["content-disposition"].startswith("attachment;")
    assert res.headers["x-content-type-options"] == "nosniff"


def test_attachment_dto_rejects_javascript_and_arbitrary_relative_urls():
    with pytest.raises(ValidationError):
        AttachmentDTO(url="javascript:alert(1)", name="x.png", size=10, mime_type="image/png")
    with pytest.raises(ValidationError):
        AttachmentDTO(url="/etc/passwd", name="x.png", size=10, mime_type="image/png")


def test_build_message_dto_rewrites_chat_image_key_to_api_path():
    conv_id = uuid.uuid4()
    user_id = uuid.uuid4()
    key = f"chat-images/{user_id}/{conv_id}/{uuid.uuid4()}.png"
    msg = SimpleNamespace(
        id=uuid.uuid4(),
        conversation_id=conv_id,
        sender_id=user_id,
        sender=SimpleNamespace(display_name="Alice", profile=None, is_system=False),
        client_message_id=None,
        content="",
        content_type=SimpleNamespace(value="image"),
        attachments=[
            {
                "id": key,
                "url": f"http://minio:9000/medical-docs/{key}",
                "name": "photo.png",
                "size": 123,
                "mime_type": "image/png",
            }
        ],
        reply_to_id=None,
        reply_to=None,
        is_recalled=False,
        reactions=[],
        ai_metadata=None,
        status="completed",
        created_at=__import__("datetime").datetime.now(__import__("datetime").timezone.utc),
        edited_at=None,
    )
    dto = chat_svc._build_message_dto(msg)
    assert dto.attachments is not None
    assert dto.attachments[0].id == key
    assert dto.attachments[0].url == f"/v1/conversations/{conv_id}/attachments/{key}"


@pytest.mark.asyncio
async def test_send_message_rejects_planted_foreign_attachment_key(monkeypatch):
    conv_id = uuid.uuid4()
    alice_id = uuid.uuid4()
    bob_id = uuid.uuid4()
    foreign_key = f"chat-images/{bob_id}/{conv_id}/{uuid.uuid4()}.png"

    async def fake_assert_member(_db, _cid, _uid):
        return SimpleNamespace(user_id=alice_id)

    monkeypatch.setattr(chat_svc, "assert_member", fake_assert_member)
    fake_db = _FakeDb([
        _ScalarResult(SimpleNamespace(id=conv_id, type=ConversationTypeEnum.AI, members=[]))
    ])

    planted = AttachmentDTO(
        id=foreign_key,
        url=f"/v1/conversations/{conv_id}/attachments/{foreign_key}",
        name="stolen.png",
        size=100,
        mime_type="image/png",
    )

    with pytest.raises(PermissionError):
        await chat_svc.send_message(
            fake_db,
            conversation_id=conv_id,
            sender_id=alice_id,
            content="look",
            content_type="image",
            attachments=[planted],
        )
