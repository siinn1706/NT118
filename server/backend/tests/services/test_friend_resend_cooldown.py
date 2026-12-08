"""A declined sender waits before asking the same person again.

The person who declined is not held back, and an old decline no longer blocks.
"""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace

import pytest

from app.exceptions import ApiException
from app.services import friends as friends_svc

NOW = datetime.datetime(2026, 12, 8, 8, 0, tzinfo=datetime.timezone.utc)


class _FlushSession:
    async def flush(self) -> None:
        return None

    async def refresh(self, _obj) -> None:
        return None


def _declined(requester_id: uuid.UUID, addressee_id: uuid.UUID, responded_ago: datetime.timedelta | None):
    return SimpleNamespace(
        id=uuid.uuid4(),
        requester_id=requester_id,
        addressee_id=addressee_id,
        status=friends_svc.DECLINED,
        responded_at=None if responded_ago is None else NOW - responded_ago,
        created_at=NOW - datetime.timedelta(days=30),
    )


@pytest.fixture
def pair(monkeypatch):
    alice, bob = uuid.uuid4(), uuid.uuid4()
    state: dict = {}

    async def fake_resolve(_db, *, username=None, user_id=None):
        return SimpleNamespace(id=user_id)

    async def fake_pair(_db, _a, _b):
        return state["row"]

    monkeypatch.setattr(friends_svc, "_resolve_target", fake_resolve)
    monkeypatch.setattr(friends_svc, "_get_pair", fake_pair)
    monkeypatch.setattr(friends_svc, "_now", lambda: NOW)
    return alice, bob, state


@pytest.mark.asyncio
async def test_declined_sender_is_held_back_during_cooldown(pair):
    alice, bob, state = pair
    state["row"] = _declined(alice, bob, datetime.timedelta(days=1))

    with pytest.raises(ApiException) as exc:
        await friends_svc.send_request(_FlushSession(), alice, user_id=bob)

    assert exc.value.status_code == 429
    assert exc.value.detail["code"] == "FRIEND_REQUEST_COOLDOWN"
    assert state["row"].status == friends_svc.DECLINED


@pytest.mark.asyncio
async def test_declined_sender_may_ask_again_after_cooldown(pair):
    alice, bob, state = pair
    state["row"] = _declined(alice, bob, friends_svc.RESEND_COOLDOWN)

    friendship, auto = await friends_svc.send_request(_FlushSession(), alice, user_id=bob)

    assert auto is False
    assert friendship.status == friends_svc.PENDING
    assert friendship.responded_at is None


@pytest.mark.asyncio
async def test_person_who_declined_may_send_right_away(pair):
    alice, bob, state = pair
    state["row"] = _declined(alice, bob, datetime.timedelta(minutes=1))

    friendship, auto = await friends_svc.send_request(_FlushSession(), bob, user_id=alice)

    assert auto is False
    assert (friendship.requester_id, friendship.addressee_id) == (bob, alice)
    assert friendship.status == friends_svc.PENDING


@pytest.mark.asyncio
async def test_decline_without_timestamp_does_not_block(pair):
    alice, bob, state = pair
    state["row"] = _declined(alice, bob, None)

    friendship, _ = await friends_svc.send_request(_FlushSession(), alice, user_id=bob)

    assert friendship.status == friends_svc.PENDING
