---
phase: 9
title: "AI doctor: hold-to-talk and image attachments"
status: completed
priority: P2
effort: "5h"
dependencies: []
---

# Phase 9: AI doctor: hold-to-talk and image attachments

## Goal
Build the two chat items the owner approved: a hold-to-talk mic, and images the user attaches reaching a vision model.

## Context
- `ChatScreen.kt:101` has `IMAGE_ATTACH_ENABLED = false` because `server/backend/app/services/ai_chat_stream.py` sends only text to the model. Images are already uploaded and stored via `conversations.py:66-90`.
- The mic is `GlassIconButton(onClick = onToggleVoice)`.

## Files to Create / Modify
- Backend: `server/backend/app/services/ai_chat_stream.py`, `ai_chat_orchestrator.py`, the chat stream request schema, and the AI worker proxy call if it shapes messages (`server/services/ai-worker/app/services/llm_proxy_service.py`). Do not touch `services/chat.py` (owned by phase 3).
- App: `feature/chat/ChatScreen.kt`, `ChatViewModel.kt`, the chat request body, and voice input code.
- Tests: backend stream tests; app `ChatRequestBodySerializationTest.kt` and a mic gesture/state test.

## Tasks & Steps
1. Backend: accept `attachment_ids` on the stream request; load only attachments owned by the caller and belonging to the conversation (reject others with 403); turn each image into an OpenAI-style `image_url` content part (data URL from object storage, max 3 images, max 5 MB each). Test ownership and message shape with a fake provider.
2. Backend: a setting `AI_VISION_ENABLED` (default true when the model supports vision); when off, the server ignores images and adds a short note to the reply context.
3. App: send attachment ids with the message; flip `IMAGE_ATTACH_ENABLED` to true; show the thumbnail in the user bubble. Test serialization.
4. App: hold-to-talk — `pointerInput { detectTapGestures(onPress = { start; tryAwaitRelease(); stop }) }`, haptic on start, release sends, drag-away cancels; keep an accessibility click action that toggles so TalkBack users are not locked out. Test the state reducer.

## Commits
One per step (4), plus OpenAPI update.

## Verification
- `pytest` for the stream tests; `./gradlew testDebugUnitTest --tests '*Chat*'`
- On device (owner): needs `AI_PROXY_API_KEY`.

## Status Note
- Status `completed` covers code and automated tests only: all four steps plus the OpenAPI update are on `work/app-b`, and review follow-ups are fixed (the mic no longer sticks after a quick tap or empty result, `AI_VISION_ENABLED` is a backend setting readable from `backend/.env`, message-URL attachments must live in the documents bucket, attachment ids are capped at 255 characters, the vision-off note no longer names the setting).
- On-device checks still remain for the owner: hold-to-talk on a real recognizer (quick tap, silence, drag-away cancel, TalkBack toggle), an attached photo answered by the vision model with `AI_PROXY_API_KEY` set, and the text-only reply with `AI_VISION_ENABLED=false`.
