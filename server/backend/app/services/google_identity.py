"""Verifies the Google ID tokens the Android app gets from Sign in with Google.

The token is checked locally against Google's published signing keys: RS256
signature, audience (our web client id), issuer, expiry, a verified email and
the nonce. The app puts the SHA-256 of a random nonce into the Google request
and sends the nonce itself here, so a token leaked from anywhere else cannot
be used to sign in.
"""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import time
from typing import Any

import httpx
from jose import JWTError, jwt

from app.schemas.auth import OAuthProfile

GOOGLE_CERTS_URL = "https://www.googleapis.com/oauth2/v3/certs"
GOOGLE_ISSUERS = ("https://accounts.google.com", "accounts.google.com")

# Google rotates its keys every few days and serves the next one in advance.
_KEYS_TTL_SECONDS = 60 * 60
# A token naming an unknown key refreshes the keys early, but not more often than this.
_KEYS_MIN_REFRESH_SECONDS = 60
# After a failed download, requests use what is cached instead of each waiting for a timeout.
_KEYS_RETRY_SECONDS = 10
_CLOCK_SKEW_SECONDS = 60
# Google may leave the name out. The mailbox name is no substitute: other users see this one.
_DEFAULT_NAME = "Thành viên"

_keys: dict[str, dict[str, Any]] = {}
_keys_fetched_at: float | None = None
_keys_failed_at: float | None = None
_keys_lock = asyncio.Lock()


class InvalidGoogleIdToken(Exception):
    """The token is forged, expired, meant for another app or not bound to this request."""


class GoogleKeysUnavailable(Exception):
    """Google's signing keys could not be loaded, so no token can be verified."""


async def _fetch_keys() -> dict[str, dict[str, Any]]:
    async with httpx.AsyncClient(timeout=5.0) as client:
        response = await client.get(GOOGLE_CERTS_URL)
        response.raise_for_status()
        return {key["kid"]: key for key in response.json()["keys"]}


def _elapsed(since: float | None) -> float:
    return float("inf") if since is None else time.monotonic() - since


async def _signing_key(kid: str) -> dict[str, Any]:
    global _keys, _keys_fetched_at, _keys_failed_at
    async with _keys_lock:
        max_age = _KEYS_TTL_SECONDS if kid in _keys else _KEYS_MIN_REFRESH_SECONDS
        if _elapsed(_keys_fetched_at) > max_age and _elapsed(_keys_failed_at) > _KEYS_RETRY_SECONDS:
            try:
                _keys = await _fetch_keys()
                _keys_fetched_at = time.monotonic()
                _keys_failed_at = None
            except (httpx.HTTPError, KeyError, TypeError, ValueError):
                _keys_failed_at = time.monotonic()
        # A key that verified tokens before a failed refresh is still Google's key.
        key = _keys.get(kid)
        if key is None and _keys_failed_at is not None:
            raise GoogleKeysUnavailable
    if key is None:
        raise InvalidGoogleIdToken("unknown signing key")
    return key


def _is_storable_picture(picture: object) -> bool:
    return isinstance(picture, str) and picture.startswith("https://") and len(picture) <= 512


async def verify_google_id_token(id_token: str, *, nonce: str, client_id: str) -> OAuthProfile:
    """Return the Google profile behind ``id_token`` or raise ``InvalidGoogleIdToken``."""
    try:
        header = jwt.get_unverified_header(id_token)
    except JWTError as exc:
        raise InvalidGoogleIdToken("malformed token") from exc
    kid = header.get("kid")
    if not isinstance(kid, str) or header.get("alg") != "RS256":
        raise InvalidGoogleIdToken("unexpected token header")

    key = await _signing_key(kid)
    try:
        claims = jwt.decode(
            id_token,
            key,
            algorithms=["RS256"],
            audience=client_id,
            issuer=GOOGLE_ISSUERS,
            options={
                "require_aud": True,
                "require_iss": True,
                "require_exp": True,
                "require_iat": True,
                "require_sub": True,
                "verify_at_hash": False,
                "leeway": _CLOCK_SKEW_SECONDS,
            },
        )
    except JWTError as exc:
        raise InvalidGoogleIdToken("signature or claims rejected") from exc

    expected_nonce = hashlib.sha256(nonce.encode("utf-8")).hexdigest()
    if not hmac.compare_digest(str(claims.get("nonce") or "").encode("utf-8"), expected_nonce.encode("utf-8")):
        raise InvalidGoogleIdToken("nonce mismatch")
    email = claims.get("email")
    if not isinstance(email, str) or not email or claims.get("email_verified") is not True:
        raise InvalidGoogleIdToken("email missing or not verified")

    name = str(claims.get("name") or "").strip() or _DEFAULT_NAME
    picture = claims.get("picture")
    return OAuthProfile(
        provider="google",
        provider_account_id=claims["sub"],
        email=email.lower(),
        name=name[:255],
        avatar_url=picture if _is_storable_picture(picture) else None,
    )
