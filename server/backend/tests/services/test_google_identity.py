"""Google ID token checks, with a local RSA key standing in for Google's."""
from __future__ import annotations

import hashlib
import time

import httpx
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from jose import jwk, jwt

from app.services import google_identity
from app.services.google_identity import (
    GoogleKeysUnavailable,
    InvalidGoogleIdToken,
    verify_google_id_token,
)

CLIENT_ID = "healthos-test.apps.googleusercontent.com"
NONCE = "n" * 43


def _key_pair(kid: str) -> tuple[str, dict]:
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = private.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    ).decode()
    public = private.public_key().public_bytes(
        serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo
    )
    return pem, {**jwk.construct(public, "RS256").to_dict(), "kid": kid}


PRIVATE_KEY, PUBLIC_JWK = _key_pair("google-1")
OTHER_PRIVATE_KEY, _ = _key_pair("google-1")


def _token(*, key: str = PRIVATE_KEY, kid: str = "google-1", **overrides) -> str:
    now = int(time.time())
    claims = {
        "iss": "https://accounts.google.com",
        "aud": CLIENT_ID,
        "azp": "android-client.apps.googleusercontent.com",
        "sub": "1234567890",
        "email": "Nam@Example.com",
        "email_verified": True,
        "name": "Nguyễn Văn Nam",
        "picture": "https://lh3.googleusercontent.com/a/photo",
        "nonce": hashlib.sha256(NONCE.encode()).hexdigest(),
        "iat": now,
        "exp": now + 3600,
        **overrides,
    }
    return jwt.encode(
        {k: v for k, v in claims.items() if v is not None}, key, algorithm="RS256", headers={"kid": kid}
    )


@pytest.fixture(autouse=True)
def google_keys(monkeypatch):
    fetches: list[int] = []

    async def fake_fetch():
        fetches.append(1)
        return {"google-1": PUBLIC_JWK}

    monkeypatch.setattr(google_identity, "_keys", {})
    monkeypatch.setattr(google_identity, "_keys_fetched_at", None)
    monkeypatch.setattr(google_identity, "_keys_failed_at", None)
    monkeypatch.setattr(google_identity, "_fetch_keys", fake_fetch)
    return fetches


async def _verify(token: str):
    return await verify_google_id_token(token, nonce=NONCE, client_id=CLIENT_ID)


async def test_valid_token_becomes_a_profile(google_keys):
    profile = await _verify(_token())

    assert profile.provider == "google"
    assert profile.provider_account_id == "1234567890"
    assert profile.email == "nam@example.com"
    assert profile.name == "Nguyễn Văn Nam"
    assert profile.avatar_url == "https://lh3.googleusercontent.com/a/photo"
    await _verify(_token())
    assert len(google_keys) == 1


async def test_missing_name_never_reveals_the_mailbox_and_bad_pictures_are_dropped():
    profile = await _verify(_token(name=None, picture="http://insecure.example/p.jpg"))

    assert profile.name == "Thành viên"
    assert profile.avatar_url is None
    assert (await _verify(_token(picture="https://x/" + "a" * 600))).avatar_url is None


@pytest.mark.parametrize(
    "claims",
    [
        {"aud": "another-app.apps.googleusercontent.com"},
        {"aud": None},
        {"iss": "https://evil.example"},
        {"iss": None},
        {"exp": int(time.time()) - 600},
        {"exp": None},
        {"sub": None},
        {"nonce": None},
        {"nonce": NONCE},
        {"nonce": hashlib.sha256(b"someone else").hexdigest()},
        {"email": None},
        {"email_verified": False},
        {"email_verified": None},
    ],
    ids=lambda claims: "-".join(f"{k}={str(v)[:12]}" for k, v in claims.items()),
)
async def test_wrong_claims_are_rejected(claims):
    with pytest.raises(InvalidGoogleIdToken):
        await _verify(_token(**claims))


async def test_forged_tokens_are_rejected():
    now = int(time.time())
    unsigned_claims = {"iss": "accounts.google.com", "aud": CLIENT_ID, "sub": "1", "iat": now, "exp": now + 60}
    symmetric = jwt.encode(unsigned_claims, "secret", algorithm="HS256", headers={"kid": "google-1"})

    for token in (_token(key=OTHER_PRIVATE_KEY), symmetric, "not-a-token", "a.b.c"):
        with pytest.raises(InvalidGoogleIdToken):
            await _verify(token)


async def test_unknown_key_refreshes_once_then_waits(google_keys):
    for _ in range(3):
        with pytest.raises(InvalidGoogleIdToken):
            await _verify(_token(kid="made-up"))

    assert len(google_keys) == 1


async def test_key_outage_only_matters_without_a_known_key(monkeypatch):
    attempts: list[int] = []

    async def down():
        attempts.append(1)
        raise httpx.ConnectError("offline")

    await _verify(_token())
    monkeypatch.setattr(google_identity, "_fetch_keys", down)
    monkeypatch.setattr(google_identity, "_keys_fetched_at", time.monotonic() - 2 * 60 * 60)
    for _ in range(3):
        assert (await _verify(_token())).email == "nam@example.com"

    monkeypatch.setattr(google_identity, "_keys", {})
    with pytest.raises(GoogleKeysUnavailable):
        await _verify(_token())
    assert len(attempts) == 1
