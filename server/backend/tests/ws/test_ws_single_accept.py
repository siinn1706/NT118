"""Regression tests for the single-accept WS path and Origin validation.

Starlette's TestClient may not surface a RuntimeError from a second
``ws.accept()``, so the authoritative single-accept check stays the
ws-corebe-smoke auth-success probe against a real ASGI server.

These tests run offline: the ticket revocation store is the in-memory fake
from ``conftest.py`` and the user lookup is patched, so neither Redis nor
Postgres is contacted.

Origin validation semantics (CSWSH defense-in-depth):
  - Origin header present AND not in allowed_origins -> close 4403.
  - Origin header absent -> allowed (non-browser clients / test harnesses don't
    send Origin; browsers ALWAYS send it so CSWSH is still blocked for browsers).
"""
from __future__ import annotations

import datetime
import json
import uuid
from types import SimpleNamespace

import pytest
from starlette.testclient import TestClient

from app.core.config import settings
from app.core.security import create_ws_ticket
from app.main import app
from app.ws import auth_first_frame
from app.ws.handlers import manager


@pytest.fixture(autouse=True)
def _mock_active_ws_user(monkeypatch: pytest.MonkeyPatch, ws_revocation_store):
    """Active user, in-memory revocation store, and a clean connection manager."""
    async def _load_active(user_id: uuid.UUID):
        return SimpleNamespace(
            id=user_id,
            deleted_at=None,
            banned_at=None,
            banned_until=None,
            tokens_invalidated_at=None,
        )

    monkeypatch.setattr(auth_first_frame, "_load_user_for_ws_auth", _load_active)
    manager.user_connections.clear()
    manager.room_connections.clear()
    manager.ws_to_user.clear()
    manager.ws_to_rooms.clear()
    yield
    manager.user_connections.clear()
    manager.room_connections.clear()
    manager.ws_to_user.clear()
    manager.ws_to_rooms.clear()


def _valid_ticket() -> str:
    return create_ws_ticket(subject=str(uuid.uuid4()))


# ── Auth-success (single accept proves the message loop starts) ─────────────

def test_ws_auth_success_receives_server_hello():
    """Send valid ticket + client:hello, expect server:hello — proves connect() reached message loop."""
    ticket = _valid_ticket()
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        ws.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        resp = json.loads(ws.receive_text())
        event = resp.get("event", "")
        assert event in ("server:hello", "conv:joined"), (
            f"expected server:hello or conv:joined, got {event!r}"
        )


def test_ws_hello_and_pong_do_not_open_a_db_session(monkeypatch: pytest.MonkeyPatch):
    """Handshake and heartbeat frames are answered without a database session."""
    import app.adapters.database as database

    def _no_session(*_args, **_kwargs):
        raise AssertionError("client:hello/pong must not open a database session")

    monkeypatch.setattr(database, "AsyncSessionLocal", _no_session)
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": _valid_ticket()}))
        ws.send_text(json.dumps({"event": "pong", "payload": {}}))
        ws.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        hello = json.loads(ws.receive_text())
        assert hello["event"] == "server:hello"
        assert hello["payload"]["heartbeatIntervalMs"] == manager.HEARTBEAT_INTERVAL * 1000
        # The socket survives both frames: a second hello is still answered.
        ws.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        assert json.loads(ws.receive_text())["event"] == "server:hello"


# ── Test 2: Auth-reject (invalid frame) ──────────────────────────────────────

def test_ws_auth_reject_close_4401():
    """Send garbage frame, expect close code 4401 (auth rejected)."""
    from starlette.websockets import WebSocketDisconnect

    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text("{}")
        err = json.loads(ws.receive_text())
        assert err["event"] == "error"
        with pytest.raises(WebSocketDisconnect) as exc_info:
            ws.receive_text()
        assert exc_info.value.code == 4401


# ── Test 3: Per-user connection cap ──────────────────────────────────────────

def test_ws_per_user_cap():
    """Patch MAX_CONNECTIONS_PER_USER=1; 2nd socket → error frame + close 4008."""
    from starlette.websockets import WebSocketDisconnect

    original = manager.MAX_CONNECTIONS_PER_USER
    manager.MAX_CONNECTIONS_PER_USER = 1
    # Tickets are single-use, so the second socket needs its own ticket for the same user.
    user_id = str(uuid.uuid4())
    ticket_a = create_ws_ticket(subject=user_id)
    ticket_b = create_ws_ticket(subject=user_id)
    try:
        with TestClient(app).websocket_connect("/ws") as ws1:
            ws1.send_text(json.dumps({"type": "auth", "ticket": ticket_a}))
            ws1.send_text(json.dumps({"event": "client:hello", "payload": {}}))
            hello = json.loads(ws1.receive_text())
            assert hello.get("event") in ("server:hello", "conv:joined")

            with TestClient(app).websocket_connect("/ws") as ws2:
                ws2.send_text(json.dumps({"type": "auth", "ticket": ticket_b}))
                error = json.loads(ws2.receive_text())
                assert error.get("event") == "error"
                assert error.get("payload", {}).get("code") == "TOO_MANY_CONNECTIONS"
                with pytest.raises(WebSocketDisconnect) as exc_info:
                    ws2.receive_text()
                assert exc_info.value.code == 4008
    finally:
        manager.MAX_CONNECTIONS_PER_USER = original


# ── Test 4: Global cap ───────────────────────────────────────────────────────

def test_ws_global_cap():
    """Patch MAX_GLOBAL_CONNECTIONS=1; 2nd socket (different user) → close 1013."""
    from starlette.websockets import WebSocketDisconnect

    original = manager.MAX_GLOBAL_CONNECTIONS
    manager.MAX_GLOBAL_CONNECTIONS = 1
    ticket_a = create_ws_ticket(subject=str(uuid.uuid4()))
    ticket_b = create_ws_ticket(subject=str(uuid.uuid4()))
    try:
        with TestClient(app).websocket_connect("/ws") as ws1:
            ws1.send_text(json.dumps({"type": "auth", "ticket": ticket_a}))
            ws1.send_text(json.dumps({"event": "client:hello", "payload": {}}))
            hello = json.loads(ws1.receive_text())
            assert hello.get("event") in ("server:hello", "conv:joined")

            with TestClient(app).websocket_connect("/ws") as ws2:
                ws2.send_text(json.dumps({"type": "auth", "ticket": ticket_b}))
                with pytest.raises(WebSocketDisconnect) as exc_info:
                    ws2.receive_text()
                assert exc_info.value.code == 1013
    finally:
        manager.MAX_GLOBAL_CONNECTIONS = original


# ── Test 5: Origin validation (CSWSH defense-in-depth) ───────────────────────

def test_ws_origin_disallowed():
    """Disallowed Origin header → close 4403."""
    from starlette.websockets import WebSocketDisconnect

    with pytest.raises(WebSocketDisconnect) as exc_info:
        with TestClient(app).websocket_connect(
            "/ws",
            headers={"origin": "https://evil.example.com"},
        ) as ws:
            ws.receive_text()
    assert exc_info.value.code == 4403


def test_ws_origin_allowed_proceeds():
    """Allowed Origin → auth proceeds normally (no 4403)."""
    allowed = settings.allowed_origins[0]
    ticket = _valid_ticket()
    with TestClient(app).websocket_connect(
        "/ws",
        headers={"origin": allowed},
    ) as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        ws.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        resp = json.loads(ws.receive_text())
        event = resp.get("event", "")
        assert event in ("server:hello", "conv:joined"), (
            f"expected server:hello or conv:joined, got {event!r}"
        )


# ── Test 6: Account status & revocation checks on WS auth ────────────────────

def test_ws_auth_rejects_banned_user(monkeypatch: pytest.MonkeyPatch):
    from starlette.websockets import WebSocketDisconnect

    async def _load_banned(user_id: uuid.UUID):
        return SimpleNamespace(
            id=user_id,
            deleted_at=None,
            banned_at=datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=5),
            banned_until=None,
            tokens_invalidated_at=None,
        )

    monkeypatch.setattr(auth_first_frame, "_load_user_for_ws_auth", _load_banned)
    ticket = _valid_ticket()
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        err = json.loads(ws.receive_text())
        assert err["event"] == "error"
        assert err["payload"]["code"] == "AUTH_ACCOUNT_INACTIVE"
        with pytest.raises(WebSocketDisconnect) as exc_info:
            ws.receive_text()
        assert exc_info.value.code == 4401


def test_ws_auth_rejects_soft_deleted_user(monkeypatch: pytest.MonkeyPatch):
    from starlette.websockets import WebSocketDisconnect

    async def _load_deleted(user_id: uuid.UUID):
        return SimpleNamespace(
            id=user_id,
            deleted_at=datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=1),
            banned_at=None,
            banned_until=None,
            tokens_invalidated_at=None,
        )

    monkeypatch.setattr(auth_first_frame, "_load_user_for_ws_auth", _load_deleted)
    ticket = _valid_ticket()
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        err = json.loads(ws.receive_text())
        assert err["event"] == "error"
        assert err["payload"]["code"] == "AUTH_ACCOUNT_INACTIVE"
        with pytest.raises(WebSocketDisconnect) as exc_info:
            ws.receive_text()
        assert exc_info.value.code == 4401


def test_ws_auth_rejects_tokens_invalidated_user(monkeypatch: pytest.MonkeyPatch):
    from starlette.websockets import WebSocketDisconnect

    async def _load_invalidated(user_id: uuid.UUID):
        return SimpleNamespace(
            id=user_id,
            deleted_at=None,
            banned_at=None,
            banned_until=None,
            tokens_invalidated_at=datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(minutes=5),
        )

    monkeypatch.setattr(auth_first_frame, "_load_user_for_ws_auth", _load_invalidated)
    ticket = _valid_ticket()
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        err = json.loads(ws.receive_text())
        assert err["event"] == "error"
        assert err["payload"]["code"] == "AUTH_TOKEN_REVOKED"
        with pytest.raises(WebSocketDisconnect) as exc_info:
            ws.receive_text()
        assert exc_info.value.code == 4401



# ── Revocation store: fail closed and honour the blacklist ───────────────────

def _first_frame_rejection(ticket: str) -> tuple[dict, int]:
    from starlette.websockets import WebSocketDisconnect

    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        err = json.loads(ws.receive_text())
        with pytest.raises(WebSocketDisconnect) as exc_info:
            ws.receive_text()
    return err, exc_info.value.code


@pytest.mark.parametrize("failure", [ConnectionError("redis down"), TimeoutError("redis slow")])
def test_ws_auth_fails_closed_when_revocation_store_is_unavailable(ws_revocation_store, failure):
    ws_revocation_store.error = failure

    err, close_code = _first_frame_rejection(_valid_ticket())

    assert err["event"] == "error"
    assert err["payload"]["code"] == "AUTH_UNAVAILABLE"
    assert close_code == 1013


def test_ws_auth_rejects_revoked_ticket(ws_revocation_store):
    from app.core.security import JWT_BLACKLIST_PREFIX, decode_token_with_type

    ticket = _valid_ticket()
    jti = decode_token_with_type(ticket, expected_type="ws_ticket", allow_legacy_access=False)["jti"]
    ws_revocation_store.revoked.add(f"{JWT_BLACKLIST_PREFIX}{jti}")

    err, close_code = _first_frame_rejection(ticket)

    assert err["payload"]["code"] == "AUTH_INVALID_TOKEN"
    assert close_code == 4401


def test_ws_ticket_is_single_use(ws_revocation_store):
    """A ticket authenticates one socket; replaying it on a new socket is rejected."""
    from app.core.security import JWT_BLACKLIST_PREFIX, decode_token_with_type

    ticket = _valid_ticket()
    with TestClient(app).websocket_connect("/ws") as ws:
        ws.send_text(json.dumps({"type": "auth", "ticket": ticket}))
        ws.send_text(json.dumps({"event": "client:hello", "payload": {}}))
        assert json.loads(ws.receive_text()).get("event") in ("server:hello", "conv:joined")

    jti = decode_token_with_type(ticket, expected_type="ws_ticket", allow_legacy_access=False)["jti"]
    burned_key = f"{JWT_BLACKLIST_PREFIX}{jti}"
    assert burned_key in ws_revocation_store.revoked
    ttl = ws_revocation_store.ttls[burned_key]
    assert ttl is not None and 1 <= ttl <= 120

    for _ in range(2):
        err, close_code = _first_frame_rejection(ticket)
        assert err["payload"]["code"] == "AUTH_INVALID_TOKEN"
        assert close_code == 4401


def test_ws_auth_rejects_ticket_without_jti():
    from jose import jwt

    claims = {
        "sub": str(uuid.uuid4()),
        "typ": "ws_ticket",
        "iss": settings.auth_issuer,
        "aud": settings.auth_audience,
        "iat": datetime.datetime.now(datetime.timezone.utc),
        "exp": datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(minutes=1),
    }
    ticket = jwt.encode(claims, settings.secret_key, algorithm=settings.algorithm)

    err, close_code = _first_frame_rejection(ticket)

    assert err["payload"]["code"] == "AUTH_INVALID_TOKEN"
    assert close_code == 4401
