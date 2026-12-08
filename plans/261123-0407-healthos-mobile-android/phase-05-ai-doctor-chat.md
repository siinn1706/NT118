---
title: "Phase 5: AI Doctor Chat"
status: done-with-concerns
priority: P1
effort: 4d
dependencies: [1, 2]
---

# Phase 5: AI Doctor Chat (Dev A)

## Goal

A chat with the HealthOS AI doctor that streams answers token by token, grounded in the user's own data and the RAG medical corpus, with Vietnamese voice input/output and safety handling.

## Backend contracts (verified)

- `POST /v1/conversations/ai` (get or create the AI conversation), `GET /v1/conversations/{id}/messages` (history), `POST /v1/conversations/{id}/messages/stream` → `text/event-stream` with events `delta {text, seq}`, `ping`, and a final event carrying AI metadata.
- `POST /v1/conversations/uploads/image` for attaching a photo.
- Emergency short-circuit exists server-side: when `medical_safety` detects an emergency, the stream emits a fixed emergency text first.

## Files to create

- `feature/chat/{ChatGraph.kt, ChatScreen.kt, MessageBubble.kt, ChatViewModel.kt, ChatRepository.kt, ChatApi.kt, VoiceInput.kt (SpeechRecognizer vi-VN), VoiceOutput.kt (TextToSpeech vi-VN), SuggestedPrompts.kt}`

## Tasks

1. Load history (paged), send via the SSE stream using `core/network/SseClient`; append deltas by `seq`, ignore `ping`, finalize on the final event; cancel on screen exit.
2. Markdown rendering for answers (bold, lists) and a visible "AI — không thay thế bác sĩ" disclaimer.
3. Context chips above the input: "Hôm nay tôi ăn gì?", "Nhịp tim của tôi", "Gợi ý bài tập" — prompts that make the backend pull the user's data (verify which context `ai_chat_context.py` injects).
4. Voice: hold-to-talk mic → `SpeechRecognizer` with `vi-VN` partial results into the input; speaker icon on each answer → TTS.
5. Safety: when the response contains the emergency marker or metadata flag, show a red banner with buttons "Gọi 115" (`ACTION_DIAL`) and "Mở SOS" (Phase 7 entry point).
6. Quick action on an answer: "Tạo nhắc nhở" → prefilled reminder sheet (`POST /v1/reminders`).
7. Image attach (photo of a rash, a label) via the upload endpoint.

## Verification

- Unit tests: SSE event parser and delta assembly (out-of-order `seq`, ping, abrupt close → error state with retry).
- On device: ask a question → first tokens < 3 s through the tunnel; voice question in Vietnamese is transcribed; emergency phrase ("đau ngực dữ dội, khó thở") shows the red banner.

## Risks

- Cloudflare tunnels can buffer SSE; if streaming arrives in one chunk, set `X-Accel-Buffering: no` / disable compression on that route, or fall back to WebSocket `/v1/chat/ws/{conversation_id}` with a WS ticket from `GET /v1/auth/ws-ticket`.
- [UNVERIFIED] the exact field that flags emergencies in the final event — read `ai_chat_stream.py` (`_ai_metadata_from_stream_final`).
- Voice (task 4) and image attach (task 7) are the first cuts if the phase overruns.

## Implementation notes (2026-11-23)

Verified against `siinn1706/NT208_HealthOS` (`backend/app/api/v1/endpoints/conversations.py`, `backend/app/services/ai_chat_stream.py`, `backend/app/services/medical_safety.py`, `backend/app/schemas/{chat,reminders}.py`):

- **SSE frame & emergency detection (verified)**:
  - `POST /v1/conversations/{id}/messages/stream` emits SSE events `start`, `delta { text, seq }`, `ping`, `done { message_id, status, final_length }`, `aborted`, and `error`.
  - `_ai_metadata_from_stream_final` records `safety_blocked` (and RAG/usage fields) on the DB row; when `medical_safety.classify_by_rules` short-circuits an emergency, the server persists the message with `content_type = "system"` and emits `build_emergency_reply(...)` without adding a separate `emergency` boolean to the `done` SSE event.
  - Implemented `EmergencyDetector` to flag emergencies from all three signals: `content_type == "system"`, `ai_metadata.safety_blocked` / `emergency`, and the backend's exact Vietnamese/English emergency reply phrases — so both live SSE streams and reloaded history reliably show the red "Gọi 115" / "Mở SOS" banner.
- **Voice & quick reminders**: Implemented Vietnamese `SpeechRecognizer` (`vi-VN`) + `TextToSpeech` and prefilled quick reminders (`POST /v1/reminders`). Added `RECORD_AUDIO` permission to `AndroidManifest.xml`.
- **Image attachment (enabled since 2026-12-08)**: The upload path to `POST /v1/conversations/uploads/image` with 1280 px downscaling was written first behind `IMAGE_ATTACH_ENABLED = false`, because the backend sent only the message text to the model. The flag is now `true`: a message carries up to three attachment ids, bubbles show thumbnails, and the backend forwards the conversation's own image attachments to the vision model. The backend setting `AI_VISION_ENABLED=false` keeps chat text-only and adds a short note to the reply context instead.
- **Mic interaction (hold-to-talk since 2026-12-08)**: The mic was first a tap-to-toggle button. It is now hold-to-talk as task 4 describes: hold to listen with live partial text, release to send, drag away to cancel and restore the draft. TalkBack users get a tap toggle instead. The state machine is `VoiceHoldState.kt`, covered by `VoiceHoldStateTest`.

Verified: `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passed (including `ChatStreamParserTest`). `ChatStreamParserTest` covers out-of-order `seq`, `ping`, emergency detection and error frames. The abrupt-close case is covered since 2026-12-08 by `ChatStreamInterruptionTest`: a mock server closes the stream after a partial delta, and the test checks that the reply bubble keeps the partial text, is marked as an error, and arms Retry, and that Retry replaces the failed bubble with the completed reply without duplicating the user message.

Owner decision (2026-12-08): build both the image attachment and the hold-to-talk mic; both are done in code and unit tests ([plan](../261208-1516-review-findings-and-remaining-work/phase-09-ai-doctor-voice-and-images.md)).

Still open:

- On the Pixel 8: streaming latency check through the Cloudflare tunnel (first tokens in under 3 s), live Vietnamese voice transcription, and the emergency phrase check ("đau ngực dữ dội, khó thở"). These need the tunnel, which is not set up yet, and the AI worker answering through its AI proxy; `AI_PROXY_API_KEY` is currently empty in `server/infra/env/.env.master` and `server/services/ai-worker/.env`, and no chat reply from the real model has been checked yet.
- On the Pixel 8: hold-to-talk on the real recognizer (quick tap, silence, drag-away cancel, TalkBack toggle), a photo answered by the vision model, and the text-only reply with `AI_VISION_ENABLED=false`.