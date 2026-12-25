"""Event emitter service for publishing events with standardized envelope."""
from __future__ import annotations

from datetime import datetime
from typing import Any
from uuid import UUID, uuid4

from app.schemas.events import EventEnvelope, EventMetadata


class EventEmitter:
    """Service for emitting events with standardized envelope.

    Usage:
        emitter = EventEmitter()
        frame = emitter.emit_to_ws(
            event_type="chat.message.sent",
            payload={"message_id": "..."},
            user_id=user_id,
            correlation_id=correlation_id,
        )
    """

    def __init__(self) -> None:
        pass

    def create_envelope(
        self,
        event_type: str,
        payload: dict[str, Any],
        user_id: UUID | None = None,
        correlation_id: UUID | None = None,
    ) -> EventEnvelope:
        """Create an event envelope with standard format."""
        metadata = EventMetadata(
            event_id=uuid4(),
            timestamp=datetime.now(),
            user_id=user_id,
            correlation_id=correlation_id,
        )
        return EventEnvelope(
            event=event_type,
            version="1.0",
            payload=payload,
            metadata=metadata,
        )

    def emit_to_ws(
        self,
        event_type: str,
        payload: dict[str, Any],
        user_id: UUID | None = None,
        correlation_id: UUID | None = None,
    ) -> dict[str, Any]:
        """Emit an event formatted for WebSocket broadcast.

        Returns the raw dict (not EventEnvelope) for WS compatibility.
        """
        envelope = self.create_envelope(event_type, payload, user_id, correlation_id)
        return envelope.model_dump(mode="json")


# Global emitter instance
event_emitter = EventEmitter()
