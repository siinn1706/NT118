"""Upload safety helpers shared by API endpoints."""
from __future__ import annotations

import re
from typing import Protocol


class AsyncUpload(Protocol):
    async def read(self, size: int = -1) -> bytes: ...


class UploadTooLargeError(ValueError):
    pass


async def read_upload_bounded(upload: AsyncUpload, max_bytes: int) -> bytes:
    """Read at most max_bytes + 1 so oversized files are rejected early."""
    payload = await upload.read(max_bytes + 1)
    if len(payload) > max_bytes:
        raise UploadTooLargeError(f"Maximum {max_bytes} bytes exceeded.")
    return payload


def normalize_content_type(value: str | None) -> str:
    return (value or "").split(";")[0].strip().lower()


def detect_image_mime(payload: bytes) -> str | None:
    if payload.startswith(b"\xff\xd8\xff"):
        return "image/jpeg"
    if payload.startswith(b"\x89PNG\r\n\x1a\n"):
        return "image/png"
    if payload.startswith((b"GIF87a", b"GIF89a")):
        return "image/gif"
    if len(payload) >= 12 and payload[:4] == b"RIFF" and payload[8:12] == b"WEBP":
        return "image/webp"
    return None


def detect_prescription_mime(payload: bytes, declared: str | None) -> str:
    if payload.startswith(b"%PDF-"):
        return "application/pdf"
    detected_image = detect_image_mime(payload)
    if detected_image:
        return detected_image
    _ = declared
    return "application/octet-stream"


def detect_document_mime(payload: bytes, declared: str | None) -> str:
    """Detect supported PHI document uploads without trusting client mime."""
    return detect_prescription_mime(payload, declared)


def extension_for_mime(mime_type: str, fallback: str = "bin") -> str:
    return {
        "application/pdf": "pdf",
        "image/gif": "gif",
        "image/jpeg": "jpg",
        "image/png": "png",
        "image/webp": "webp",
    }.get(mime_type, fallback)


def sanitize_response_filename(filename: str | None, fallback: str = "download") -> str:
    """Return a header-safe basename with CR/LF, quotes, and path parts removed."""
    raw = (filename or "").replace("\\", "/").split("/")[-1].strip()
    safe = re.sub(r"[\x00-\x1f\x7f\r\n\"]+", "_", raw)
    safe = re.sub(r"[^A-Za-z0-9._ -]+", "_", safe).strip(" ._-")
    if not safe:
        return fallback
    return safe[:128]


INLINE_SAFE_DOCUMENT_MIME_TYPES = frozenset(
    {"image/jpeg", "image/png", "image/webp", "application/pdf"}
)


def stored_file_response_headers(
    stored_mime: str | None,
    *,
    allowed_inline: frozenset[str],
    filename: str | None,
    fallback_filename: str,
    cache_control: str,
) -> tuple[str, dict[str, str]]:
    """Media type + headers for streaming a stored object back to its owner.

    Only MIME types in `allowed_inline` are served with their own type and an
    inline disposition; anything else (including `text/html` planted in the
    bucket) is downgraded to `application/octet-stream` + attachment so the
    browser never renders it. `nosniff` is always set.
    """
    mime = normalize_content_type(stored_mime)
    safe_name = sanitize_response_filename(filename, fallback=fallback_filename)
    headers = {
        "Cache-Control": cache_control,
        "X-Content-Type-Options": "nosniff",
    }
    if mime in allowed_inline:
        headers["Content-Disposition"] = f'inline; filename="{safe_name}"'
        return mime, headers
    headers["Content-Disposition"] = f'attachment; filename="{safe_name}"'
    return "application/octet-stream", headers
