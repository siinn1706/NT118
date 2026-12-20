"""Notification Service — FastAPI application."""
import hmac
import os

from fastapi import Depends, FastAPI, Header, HTTPException, status

from app.notification_dispatch_core import EnvelopeValidationError, dispatch

app = FastAPI(title="HealthOS Notification Service", version="0.1.0")


def require_internal_token(
    x_internal_token: str | None = Header(default=None, alias="X-Internal-Token"),
) -> None:
    """Fail-closed shared-secret guard for internal notification dispatch."""
    expected = (os.environ.get("NOTIFICATION_INTERNAL_TOKEN") or "").strip()
    if not expected:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={
                "code": "INTERNAL_AUTH_NOT_CONFIGURED",
                "message": "Notification internal authentication is not configured.",
            },
        )
    if not x_internal_token or not hmac.compare_digest(x_internal_token, expected):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail={
                "code": "UNAUTHORIZED",
                "message": "Missing or invalid internal service token.",
            },
        )


@app.get("/health")
async def health() -> dict:
    return {"status": "ok", "service": "notification"}


@app.post("/dispatch", dependencies=[Depends(require_internal_token)])
async def dispatch_endpoint(event: dict) -> dict:
    """Dispatch a notification event.

    Accepts either the notification.requested envelope or the demo-friendly
    flat shape with event_id, recipient/user id, title/body/message, and
    channel(s). Idempotency is not guaranteed.
    """
    try:
        result = dispatch(event)
    except EnvelopeValidationError as exc:
        event_id = event.get("event_id") or (event.get("metadata") or {}).get("event_id")
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail={
                "code": "INVALID_ENVELOPE",
                "message": "Invalid notification payload.",
                "event_id": event_id,
                "reason": str(exc),
            },
        ) from None
    return result.to_dict()
