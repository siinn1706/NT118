"""Regression tests for the single-accept WS fix (Phase 01) and Origin validation.

NOTE (Red Team F2): Starlette TestClient may NOT surface a RuntimeError from
the second ws.accept() — the WS transport layer handles accept differently in
the test harness.  If all tests here pass, the real regression gate is the
Phase 02 ws-corebe-smoke auth-success probe (real ASGI server).

Origin validation semantics (CSWSH defense-in-depth):
  - Origin header present AND not in allowed_origins → close 4403.
  - Origin header absent → allowed (non-browser clients / test harnesses don't
    send Origin; browsers ALWAYS send it so CSWSH is still blocked for browsers).

Tests:
  1. Auth-success path — valid ticket → server:hello or conv:joined event.
  2. Auth-reject path — garbage frame → close 4401.
  3. Per-user cap — 2nd socket same user → error frame + close 4008.
  4. Global cap — 2nd socket different user → close 1013.
  5. Origin validation — disallowed present → close 4403; allowed → proceeds.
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
def _mock_active_ws_user(monkeypatch: pytest.MonkeyPatch):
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


# ── Test 1: Auth-success (single-accept proves message loop starts) ──────────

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
    ticket_a = _valid_ticket()
    try:
        with TestClient(app).websocket_connect("/ws") as ws1:
            ws1.send_text(json.dumps({"type": "auth", "ticket": ticket_a}))
            ws1.send_text(json.dumps({"event": "client:hello", "payload": {}}))
            hello = json.loads(ws1.receive_text())
            assert hello.get("event") in ("server:hello", "conv:joined")

            with TestClient(app).websocket_connect("/ws") as ws2:
                ws2.send_text(json.dumps({"type": "auth", "ticket": ticket_a}))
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

