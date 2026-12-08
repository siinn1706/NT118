"""Request/response schemas for AI chat completion."""
from __future__ import annotations

import re
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator


ChatRole = Literal["user", "assistant", "system"]
_MAX_VISION_IMAGES = 3
_MAX_VISION_IMAGE_BYTES = 5 * 1024 * 1024
_MAX_DATA_URL_BASE64_CHARS = ((_MAX_VISION_IMAGE_BYTES + 2) // 3) * 4
_DATA_IMAGE_URL_RE = re.compile(
    r"^data:image/(jpeg|png|webp);base64,([A-Za-z0-9+/=]+)$"
)


class ChatTextContentPart(BaseModel):
    type: Literal["text"] = "text"
    text: str = Field(default="", max_length=8192)


class ChatImageUrl(BaseModel):
    url: str
    detail: Literal["auto", "low", "high"] | None = None

    @field_validator("url")
    @classmethod
    def validate_data_url(cls, value: str) -> str:
        match = _DATA_IMAGE_URL_RE.match(value)
        if not match:
            raise ValueError("image_url.url must be a base64 JPEG, PNG, or WEBP data URL.")
        if len(match.group(2)) > _MAX_DATA_URL_BASE64_CHARS:
            raise ValueError("image_url exceeds the 5 MB image limit.")
        return value


class ChatImageUrlContentPart(BaseModel):
    type: Literal["image_url"] = "image_url"
    image_url: ChatImageUrl


ChatContentPart = Annotated[
    ChatTextContentPart | ChatImageUrlContentPart,
    Field(discriminator="type"),
]


class ChatTurn(BaseModel):
    """A single turn in the conversation history sent to the LLM."""

    role: ChatRole
    content: str | list[ChatContentPart]

    @field_validator("content")
    @classmethod
    def validate_content(
        cls, value: str | list[ChatContentPart]
    ) -> str | list[ChatContentPart]:
        if isinstance(value, str):
            if not (1 <= len(value) <= 8192):
                raise ValueError("content length must be between 1 and 8192 characters.")
            return value
        if not value:
            raise ValueError("multimodal content must not be empty.")
        image_count = sum(1 for part in value if isinstance(part, ChatImageUrlContentPart))
        if image_count > _MAX_VISION_IMAGES:
            raise ValueError(f"at most {_MAX_VISION_IMAGES} images are allowed per message.")
        total_text_len = sum(
            len(part.text) for part in value if isinstance(part, ChatTextContentPart)
        )
        if total_text_len > 8192:
            raise ValueError("combined text parts must not exceed 8192 characters.")
        if total_text_len == 0 and image_count == 0:
            raise ValueError("multimodal content must contain text or images.")
        return value


class ChatRequest(BaseModel):
    """Input payload from Core BE to /api/ai/chat (and /api/ai/chat/stream)."""

    model_config = ConfigDict(extra="ignore")

    messages: list[ChatTurn] = Field(default_factory=list)
    system_prompt: str = Field(default="", max_length=8192)
    user_context: dict[str, Any] | None = None
    rag_context: dict[str, Any] | None = None
    safety_context: dict[str, Any] | None = None
    model: str | None = None
    temperature: float | None = Field(default=None, ge=0.0, le=2.0)
    max_tokens: int | None = Field(default=None, ge=16, le=8192)
    locale: str = Field(default="vi", max_length=8)


class ChatUsage(BaseModel):
    prompt_tokens: int = 0
    completion_tokens: int = 0
    total_tokens: int = 0


class ChatReply(BaseModel):
    """Non-streaming response payload returned to Core BE."""

    reply: str
    model: str
    usage: ChatUsage = Field(default_factory=ChatUsage)
    finish_reason: str = "stop"
    safety_blocked: bool = False
    latency_ms: int = 0
