"""POST /v1/auth/google against live Postgres, with Google's verification replaced."""
from __future__ import annotations

import asyncio
import datetime
import json
import uuid
from types import SimpleNamespace

import pytest
import pytest_asyncio
from sqlalchemy import delete, select

from app.adapters.database import AsyncSessionLocal, engine
from app.api.v1.endpoints import auth as auth_endpoints
from app.core.security import hash_password
from app.exceptions import ApiException
from app.models import health_goal  # noqa: F401
from app.models.core import OAuthAccount, User, UserProfile
from app.models.rbac import UserRole
from app.models.subscriptions import UserSubscription
from app.schemas.auth import GoogleSignInBody, LoginBody, MfaLoginRequired, OAuthProfile
from app.services import google_identity

BODY = GoogleSignInBody(id_token="token", nonce="n" * 43)


class _Redis:
    def __init__(self):
        self.values: dict[str, str] = {}

    async def setex(self, key, _ttl, value):
        self.values[key] = value

    async def get(self, key):
        return self.values.get(key)


def _request():
    return SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={"user-agent": "pytest"})


@pytest_asyncio.fixture
async def google(monkeypatch):
    """A Google identity with a mailbox of its own; its accounts are removed afterwards."""
    tag = uuid.uuid4().hex[:10]
    identity = SimpleNamespace(
        sub=f"sub-{tag}", email=f"google-{tag}@example.com", name="Đặng Thị Ánh", picture="https://img.example/a.jpg"
    )

    async def fake_verify(id_token, *, nonce, client_id):
        assert (id_token, nonce, client_id) == (BODY.id_token, BODY.nonce, "client-id")
        return OAuthProfile(
            provider="google",
            provider_account_id=identity.sub,
            email=identity.email,
            name=identity.name,
            avatar_url=identity.picture,
        )

    monkeypatch.setattr(auth_endpoints.settings, "google_client_id", "client-id", raising=False)
    monkeypatch.setattr(google_identity, "verify_google_id_token", fake_verify)
    yield identity
    async with AsyncSessionLocal() as db:
        ids = select(User.id).where(User.email == identity.email)
        await db.execute(delete(UserSubscription).where(UserSubscription.user_id.in_(ids)))
        await db.execute(delete(UserRole).where(UserRole.user_id.in_(ids)))
        await db.execute(delete(User).where(User.email == identity.email))
        await db.commit()
    await engine.dispose()


async def _sign_in(redis=None):
    async with AsyncSessionLocal() as db:
        response = await auth_endpoints.login_with_google(
            body=BODY, request=_request(), db=db, redis=redis or _Redis(), _rate=None
        )
        return response.data


async def _load(email: str) -> tuple[User, UserProfile, list[OAuthAccount]]:
    async with AsyncSessionLocal() as db:
        user = (await db.execute(select(User).where(User.email == email))).scalar_one()
        profile = (await db.execute(select(UserProfile).where(UserProfile.user_id == user.id))).scalar_one()
        links = (await db.execute(select(OAuthAccount).where(OAuthAccount.user_id == user.id))).scalars().all()
        return user, profile, list(links)


async def _add_user(email: str, **fields) -> uuid.UUID:
    uid = uuid.uuid4()
    async with AsyncSessionLocal() as db:
        db.add(
            User(
                id=uid,
                email=email,
                username=f"g_{uid.hex[:10]}",
                display_name="Tên tự đặt",
                hashed_password=hash_password("StrongPass!234"),
                **fields,
            )
        )
        await db.flush()
        db.add(UserProfile(user_id=uid, full_name="Tên tự đặt", avatar_url="https://img.example/mine.jpg"))
        await db.commit()
    return uid


@pytest.mark.asyncio
async def test_first_sign_in_creates_an_account_with_a_username(google):
    token = await _sign_in()
    user, profile, links = await _load(google.email)

    assert token.user_id == str(user.id)
    assert token.onboarding_status == "pending"
    assert user.username == token.username
    assert user.username.startswith("dangthianh")
    assert user.has_password is False
    assert user.email_verified_at is not None
    assert profile.full_name == "Đặng Thị Ánh"
    assert [(link.provider, link.provider_account_id) for link in links] == [("google", google.sub)]


@pytest.mark.asyncio
async def test_next_sign_in_keeps_what_the_user_changed(google):
    first = await _sign_in()
    async with AsyncSessionLocal() as db:
        profile = (
            await db.execute(select(UserProfile).where(UserProfile.user_id == uuid.UUID(first.user_id)))
        ).scalar_one()
        profile.full_name = "Ánh"
        profile.avatar_url = "https://img.example/new.jpg"
        (await db.get(User, profile.user_id)).display_name = "Ánh"
        await db.commit()

    second = await _sign_in()
    user, profile, links = await _load(google.email)

    assert second.user_id == first.user_id
    assert (user.display_name, profile.full_name, profile.avatar_url) == ("Ánh", "Ánh", "https://img.example/new.jpg")
    assert len(links) == 1


@pytest.mark.asyncio
async def test_password_account_with_the_same_email_is_linked(google):
    uid = await _add_user(google.email)

    token = await _sign_in()
    user, profile, links = await _load(google.email)

    assert token.user_id == str(uid)
    assert user.has_password is True
    assert profile.full_name == "Tên tự đặt"
    assert len(links) == 1


@pytest.mark.asyncio
async def test_mfa_account_still_has_to_enter_a_code(google):
    uid = await _add_user(google.email, mfa_enabled=True)
    redis = _Redis()

    challenge = await _sign_in(redis)

    assert isinstance(challenge, MfaLoginRequired)
    assert [json.loads(v)["user_id"] for v in redis.values.values()] == [str(uid)]


@pytest.mark.asyncio
async def test_account_pending_deletion_gets_a_restore_ticket(google):
    now = datetime.datetime.now(datetime.timezone.utc)
    await _add_user(google.email, deleted_at=now, purge_at=now + datetime.timedelta(days=30))

    with pytest.raises(ApiException) as exc:
        await _sign_in()

    assert exc.value.status_code == 403
    assert exc.value.detail["code"] == "ACCOUNT_PENDING_DELETION"
    assert exc.value.detail["details"]["restore_ticket"]


@pytest.mark.asyncio
async def test_account_pending_deletion_with_mfa_is_asked_for_a_code_first(google):
    now = datetime.datetime.now(datetime.timezone.utc)
    await _add_user(google.email, mfa_enabled=True, deleted_at=now, purge_at=now + datetime.timedelta(days=30))

    assert isinstance(await _sign_in(), MfaLoginRequired)


@pytest.mark.asyncio
async def test_wrong_passwords_of_others_do_not_block_an_mfa_account(google):
    now = datetime.datetime.now(datetime.timezone.utc)
    await _add_user(google.email, mfa_enabled=True, locked_until=now + datetime.timedelta(minutes=15))

    assert isinstance(await _sign_in(), MfaLoginRequired)


@pytest.mark.asyncio
async def test_mfa_account_with_too_many_wrong_codes_gets_no_new_challenge(google):
    uid = await _add_user(google.email, mfa_enabled=True)
    redis = _Redis()
    redis.values[auth_endpoints._mfa_login_failures_key(uid)] = "5"

    with pytest.raises(ApiException) as exc:
        await _sign_in(redis)

    assert exc.value.detail["code"] == "ACCOUNT_LOCKED"
    assert len(redis.values) == 1


@pytest.mark.asyncio
async def test_older_google_account_without_a_username_gets_one(google):
    first = await _sign_in()
    async with AsyncSessionLocal() as db:
        (await db.get(User, uuid.UUID(first.user_id))).username = None
        await db.commit()

    second = await _sign_in()

    assert second.user_id == first.user_id
    assert second.username.startswith("dangthianh")


@pytest.mark.asyncio
async def test_parallel_first_sign_ins_share_one_account(google):
    first, second = await asyncio.gather(_sign_in(), _sign_in())

    assert first.user_id == second.user_id


@pytest.mark.asyncio
async def test_google_account_cannot_sign_in_with_a_password(google):
    """The Google account id is visible to others, so it must never work as a password."""
    first = await _sign_in()
    async with AsyncSessionLocal() as db:
        # An account created before the placeholder became random.
        (await db.get(User, uuid.UUID(first.user_id))).hashed_password = hash_password(google.sub)
        await db.commit()

    async with AsyncSessionLocal() as db:
        with pytest.raises(ApiException) as exc:
            await auth_endpoints.login_with_password(
                body=LoginBody(identifier=google.email, password=google.sub),
                request=_request(),
                db=db,
                redis=_Redis(),
                _rate=None,
            )

    assert exc.value.detail["code"] == "INVALID_CREDENTIALS"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("error", "status", "code"),
    [
        (google_identity.InvalidGoogleIdToken("forged"), 401, "GOOGLE_TOKEN_INVALID"),
        (google_identity.GoogleKeysUnavailable(), 503, "GOOGLE_SIGN_IN_UNAVAILABLE"),
    ],
)
async def test_unverified_tokens_never_reach_the_accounts(google, monkeypatch, error, status, code):
    async def reject(*_args, **_kwargs):
        raise error

    monkeypatch.setattr(google_identity, "verify_google_id_token", reject)

    with pytest.raises(ApiException) as exc:
        await _sign_in()

    assert (exc.value.status_code, exc.value.detail["code"]) == (status, code)


@pytest.mark.asyncio
async def test_endpoint_is_off_without_a_client_id(google, monkeypatch):
    monkeypatch.setattr(auth_endpoints.settings, "google_client_id", " ", raising=False)

    with pytest.raises(ApiException) as exc:
        await _sign_in()

    assert exc.value.detail["code"] == "GOOGLE_SIGN_IN_UNAVAILABLE"
