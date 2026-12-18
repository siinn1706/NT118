"""Object Storage adapter — MinIO / AWS S3 via boto3.

B7 standardizes the signed URL surface area: short-lived GET / PUT helpers,
optional `Content-Disposition`/`Content-Type` overrides, and a SHA-256 utility
shared by the prescription, export, and PDF pipelines.
"""
from __future__ import annotations

import hashlib
import ipaddress
import logging
import re
import uuid
from typing import Optional
from urllib.parse import urlparse

import boto3
from botocore.client import Config
from botocore.exceptions import ClientError

from app.core.config import settings

logger = logging.getLogger(__name__)


# Default expiry windows (seconds). Short-lived URLs are the safer default for
# anything that touches PHI; long expiries should be opted in explicitly.
DEFAULT_GET_EXPIRY_S = 300       # 5 minutes — prescription assets, report PDFs.
DEFAULT_PUT_EXPIRY_S = 600       # 10 minutes — single-shot upload window.
DEFAULT_EXPORT_EXPIRY_S = 300    # 5 minutes — re-issued each click.
PROTECTED_BUCKET_AUTOCREATE_ENVS = {"production", "staging"}


def _client_error_code(exc: ClientError) -> str:
    return str(exc.response.get("Error", {}).get("Code", ""))


def _is_missing_bucket_error(exc: ClientError) -> bool:
    return _client_error_code(exc) in {"NoSuchBucket", "404", "NotFound"}


def _can_auto_create_bucket() -> bool:
    runtime_env = settings.resolved_runtime_env()
    return runtime_env not in PROTECTED_BUCKET_AUTOCREATE_ENVS


def _create_bucket_for_dev(client, bucket: str) -> None:
    """Create local/dev buckets on demand; production storage must be provisioned."""
    try:
        client.create_bucket(Bucket=bucket)
    except ClientError as exc:
        if _client_error_code(exc) in {"BucketAlreadyOwnedByYou", "BucketAlreadyExists"}:
            return
        raise


def get_storage_client():
    """Return a boto3 S3 client pointed at MinIO (local) or S3 (prod)."""
    return boto3.client(
        "s3",
        endpoint_url=settings.storage_endpoint or None,
        aws_access_key_id=settings.storage_access_key,
        aws_secret_access_key=settings.storage_secret_key,
        config=Config(signature_version="s3v4"),
        use_ssl=settings.storage_use_ssl,
    )


def upload_file(
    bucket: str,
    key: str,
    file_bytes: bytes,
    content_type: str = "image/jpeg",
) -> str:
    """Upload bytes to object storage. Returns public URL.

    Note: the returned URL is only a stable identifier; consumers requiring
    confidentiality should use `get_presigned_get_url()` instead.
    """
    client = get_storage_client()
    try:
        client.put_object(Bucket=bucket, Key=key, Body=file_bytes, ContentType=content_type)
    except ClientError as exc:
        if _is_missing_bucket_error(exc) and _can_auto_create_bucket():
            logger.warning("Storage bucket %s missing; creating for local/dev runtime", bucket)
            try:
                _create_bucket_for_dev(client, bucket)
                client.put_object(Bucket=bucket, Key=key, Body=file_bytes, ContentType=content_type)
            except Exception as retry_exc:
                logger.exception("Failed to upload file to %s/%s", bucket, key)
                raise RuntimeError(f"File upload failed: {retry_exc}") from retry_exc
        else:
            logger.exception("Failed to upload file to %s/%s", bucket, key)
            raise RuntimeError(f"File upload failed: {exc}") from exc
    except Exception as exc:
        logger.exception("Failed to upload file to %s/%s", bucket, key)
        raise RuntimeError(f"File upload failed: {exc}") from exc
    return f"{settings.storage_endpoint}/{bucket}/{key}"


def storage_url_to_bucket_key(url: str | None) -> tuple[str, str] | None:
    if not url:
        return None
    prefix = settings.storage_endpoint.rstrip("/") + "/"
    if not url.startswith(prefix):
        return None
    remainder = url[len(prefix):]
    bucket, sep, key = remainder.partition("/")
    if not sep or not bucket or not key:
        return None
    return bucket, key


def presign_storage_url(url: str | None, expires_s: int = DEFAULT_GET_EXPIRY_S) -> str | None:
    parsed = storage_url_to_bucket_key(url)
    if parsed is None:
        return url
    bucket, key = parsed
    return get_presigned_get_url(bucket=bucket, key=key, expires_s=expires_s)


def get_presigned_url(bucket: str, key: str, expires: int = 3600) -> str:
    """Backwards-compatible alias of `get_presigned_get_url`.

    Kept for older call sites; new code should use the explicit GET/PUT helpers.
    """
    return get_presigned_get_url(bucket, key, expires_s=expires)


def get_presigned_get_url(
    bucket: str,
    key: str,
    expires_s: int = DEFAULT_GET_EXPIRY_S,
    response_content_disposition: Optional[str] = None,
    response_content_type: Optional[str] = None,
) -> str:
    """Generate a short-lived presigned GET URL.

    `response_content_disposition` lets us force download semantics
    (e.g. ``attachment; filename="health-report.pdf"``) without changing the
    object's stored metadata.
    """
    client = get_storage_client()
    params: dict[str, str] = {"Bucket": bucket, "Key": key}
    if response_content_disposition:
        params["ResponseContentDisposition"] = response_content_disposition
    if response_content_type:
        params["ResponseContentType"] = response_content_type
    return client.generate_presigned_url(
        "get_object",
        Params=params,
        ExpiresIn=expires_s,
    )


def get_presigned_put_url(
    bucket: str,
    key: str,
    content_type: str,
    expires_s: int = DEFAULT_PUT_EXPIRY_S,
) -> str:
    """Generate a short-lived presigned PUT URL for a one-shot direct upload.

    The ``ContentType`` is bound into the signature so the client cannot upload
    a file with a different MIME — this protects the prescription / export
    pipelines from MIME spoofing on direct uploads.
    """
    client = get_storage_client()
    return client.generate_presigned_url(
        "put_object",
        Params={"Bucket": bucket, "Key": key, "ContentType": content_type},
        ExpiresIn=expires_s,
    )


def delete_object(bucket: str, key: str) -> None:
    """Hard-delete a single object. Used by the daily export-blob janitor."""
    client = get_storage_client()
    try:
        client.delete_object(Bucket=bucket, Key=key)
    except Exception:
        logger.exception("Failed to delete %s/%s", bucket, key)
        raise


def read_object_with_meta(bucket: str, key: str) -> tuple[bytes, str]:
    """Read an object's raw bytes and Content-Type from object storage.

    Raises FileNotFoundError when the object or bucket does not exist, and
    RuntimeError on other storage transport/backend failures.
    """
    client = get_storage_client()
    try:
        response = client.get_object(Bucket=bucket, Key=key)
        body = response["Body"]
        try:
            data = body.read()
        finally:
            close = getattr(body, "close", None)
            if callable(close):
                close()
        content_type = str(response.get("ContentType") or "application/octet-stream")
        return data, content_type
    except ClientError as exc:
        if _client_error_code(exc) in {"NoSuchKey", "NoSuchBucket", "404", "NotFound"}:
            raise FileNotFoundError(f"Object not found: {bucket}/{key}") from exc
        logger.exception("Failed to read %s/%s", bucket, key)
        raise RuntimeError(f"Storage read failed: {exc}") from exc
    except Exception as exc:
        logger.exception("Failed to read %s/%s", bucket, key)
        raise RuntimeError(f"Storage read failed: {exc}") from exc


_RELATIVE_AVATAR_PROXY_RE = re.compile(
    r"^/v1/users/([0-9a-fA-F-]{36})/avatar(?:\?v=[0-9a-fA-F]{1,64})?$"
)


def is_safe_storage_key(key: str | None) -> bool:
    """Reject traversal, NUL bytes, backslashes, or leading slashes in object keys."""
    if not key or key.startswith("/"):
        return False
    if ".." in key or "\\" in key or "\x00" in key:
        return False
    return True


def parse_relative_avatar_proxy_user_id(url: str | None) -> str | None:
    """Return the embedded user UUID string when *url* is a relative avatar proxy path."""
    if not url:
        return None
    match = _RELATIVE_AVATAR_PROXY_RE.fullmatch(url.strip())
    if not match:
        return None
    try:
        return str(uuid.UUID(match.group(1)))
    except ValueError:
        return None


def is_disallowed_avatar_host(url: str) -> bool:
    """Return True if *url* targets internal storage, loopback, or private hosts."""
    parsed = urlparse(url)
    host = (parsed.hostname or "").strip().lower().rstrip(".")
    if not host:
        return True

    storage_host = (urlparse(settings.storage_endpoint or "").hostname or "").strip().lower().rstrip(".")
    if storage_host and host == storage_host:
        return True

    if host in {"localhost", "localhost.localdomain"}:
        return True
    if host.endswith(".localhost") or host.endswith(".local") or host.endswith(".internal"):
        return True

    try:
        addr = ipaddress.ip_address(host)
    except ValueError:
        # Single-label hostnames (e.g. Docker service names: minio, core-be, redis)
        if "." not in host:
            return True
        return False

    return bool(
        addr.is_private
        or addr.is_loopback
        or addr.is_link_local
        or addr.is_reserved
        or addr.is_multicast
        or addr.is_unspecified
    )


def parse_owned_avatar_object(
    user_id: uuid.UUID | str,
    stored_url: str | None,
) -> tuple[str, str] | None:
    """Validate that *stored_url* points to *user_id*'s own avatar object in MinIO.

    Strictly locks reads to `bucket == settings.storage_bucket_meals` and key
    `^profile-avatars/{user_id}/[0-9a-fA-F-]+\\.(jpg|jpeg|png|webp)$`.
    """
    parsed = storage_url_to_bucket_key(stored_url)
    if parsed is None:
        return None
    bucket, key = parsed
    if bucket != settings.storage_bucket_meals:
        return None
    if not is_safe_storage_key(key):
        return None
    pattern = rf"^profile-avatars/{re.escape(str(user_id))}/[0-9a-fA-F-]+\.(jpg|jpeg|png|webp)$"
    if not re.fullmatch(pattern, key):
        return None
    return bucket, key


def parse_owned_meal_object(
    user_id: uuid.UUID | str,
    stored_url: str | None,
) -> tuple[str, str] | None:
    """Validate that *stored_url* points to *user_id*'s own meal image object in MinIO."""
    parsed = storage_url_to_bucket_key(stored_url)
    if parsed is None:
        return None
    bucket, key = parsed
    if bucket != settings.storage_bucket_meals:
        return None
    if not is_safe_storage_key(key):
        return None
    pattern = rf"^{re.escape(str(user_id))}/[0-9a-fA-F-]+\.(jpg|jpeg|png|webp|gif)$"
    if not re.fullmatch(pattern, key):
        return None
    return bucket, key


def serialize_avatar_url(
    user_id: uuid.UUID | str,
    stored_url: str | None,
) -> str | None:
    """Serialize a user's stored avatar URL for API responses.

    MinIO-backed avatars belonging to *user_id* become an authenticated relative
    proxy URL with a short key-derived version hash for cache busting:
    ``/v1/users/{user_id}/avatar?v=<hash>``.
    Any other internal storage URL is suppressed (returns ``None``).
    External OAuth ``https://`` URLs are returned unchanged.
    """
    if not stored_url:
        return None
    s = stored_url.strip()
    if not s:
        return None

    owned = parse_owned_avatar_object(user_id, s)
    if owned is not None:
        _, key = owned
        version = hashlib.sha256(key.encode("utf-8")).hexdigest()[:12]
        return f"/v1/users/{user_id}/avatar?v={version}"

    if storage_url_to_bucket_key(s) is not None:
        return None

    if s.startswith("/"):
        matched_uid = parse_relative_avatar_proxy_user_id(s)
        if matched_uid and matched_uid.lower() == str(user_id).lower():
            return s
        return None

    if is_disallowed_avatar_host(s):
        return None

    return s


def sha256_hex(file_bytes: bytes) -> str:
    """Return SHA-256 hex digest of a byte payload (asset dedupe + audit)."""
    return hashlib.sha256(file_bytes).hexdigest()
