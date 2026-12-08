---
title: "Phase 7: Safety Net"
status: done-with-concerns
priority: P1
effort: 5d
dependencies: [1, 2]
---

# Phase 7: Safety Net (Dev B)

## Goal

Detect a fall (or a manual SOS), give the user 30 s to cancel, then automatically send an SMS from the phone and an email through the backend to every emergency contact with time, GPS link and the public emergency card; the emergency card QR is reachable from the lock screen.

## Backend contracts

Existing (verified): `GET/PATCH /v1/users/me/emergency-profile`, `POST/GET /v1/users/me/emergency-profile/tokens`, `DELETE .../tokens/{id}`, public page `<frontend>/e/{token}` (URL built in `emergency_profile.py`), SMTP helper `app/adapters/email_client.send_email`.

**New (HealthOS repo, branch `feature/emergency/sos-email`):** `POST /v1/emergency/sos`
- Body: `{ trigger: "fall" | "manual", lat?, lng?, accuracy_m?, occurred_at, client_event_id }`.
- Reads the caller's `emergency_contacts`, sends one email per contact that has an email (subject "[SOS] <name> cần hỗ trợ", body: time, Google Maps link, public card URL from an active share token), as a background task.
- Idempotent on `client_event_id`; rate limit 3 per 10 min per user; writes a security/audit event; returns `{ emailed: n, skipped_no_email: m }`.
- Tests: `server/backend/tests/api/v1/test_emergency_sos_endpoint.py` (happy path with SMTP mocked at the adapter, no contacts, idempotency, rate limit, auth required).

## Files to create (Android)

- `feature/safety/{SafetyGraph.kt, SafetyScreen.kt (status, contacts, test mode), FallDetector.kt (pure state machine), FallDetectionService.kt (foreground, type health), SosCountdownActivity.kt (full-screen, showWhenLocked), SosDispatcher.kt, SmsSender.kt, LocationProvider.kt, SosApi.kt, SosOutboxHandler.kt}`
- `feature/safety/card/{EmergencyCardActivity.kt (showWhenLocked, QR via ZXing), EmergencyCardTileService.kt (Quick Settings tile), EmergencyCardWidget.kt (Glance)}`

## Tasks

1. `FallDetector` (no Android deps, unit-testable): accelerometer magnitude at ~50 Hz; free-fall |a| < 0.5 g for ≥ 80 ms → impact |a| > 2.5 g within 1 s → near-stillness for 2 s → `FallSuspected`. Thresholds in one config object; "test mode" with lower thresholds for the demo (drop the phone onto a cushion).
2. `FallDetectionService` runs the detector, toggled from the Safety screen; permissions: `ACTIVITY_RECOGNITION`, `FOREGROUND_SERVICE_HEALTH`, `HIGH_SAMPLING_RATE_SENSORS`.
3. `SosCountdownActivity`: full-screen intent notification (guide the user to grant "full-screen notifications" on Android 14+), 30 s countdown with vibration + alarm sound, big "Tôi ổn — Hủy" button; manual SOS button on the Safety screen and in the chat emergency banner (Phase 5) opens the same flow with a 5 s countdown.
4. `SosDispatcher` on timeout: get location (`getCurrentLocation` high accuracy, 10 s timeout, fall back to last location), then in parallel:
   - `SmsSender`: `SmsManager.sendMultipartTextMessage` to every contact phone (Vietnamese text uses UCS-2, so split with `divideMessage`); track sent/delivered `PendingIntent`s; permission `SEND_SMS`.
   - Email: `POST /v1/emergency/sos`; if offline, queue in the outbox (it sends when the network returns).
   - Result screen lists each contact with SMS/email status.
5. Emergency card: ensure an active share token exists (create once), render QR of the public URL; reachable from the Quick Settings tile (works on the lock screen) and a Glance home widget with an SOS button.

## Verification

- Unit tests: `FallDetector` on recorded/synthetic traces (real fall, sitting down hard, walking, phone dropped on table) → only the fall triggers; SMS splitting for long Vietnamese text.
- Backend: `pytest server/backend/tests/api/v1/test_emergency_sos_endpoint.py` passes.
- On device: test-mode drop → countdown on lock screen → cancel works; let it expire → a second phone receives the SMS with a working Maps link, the contact inbox receives the email; airplane mode with SIM signal → SMS still sent, email sent after reconnect.

## Risks

- Real SMS costs and spam: in the demo use only team members' numbers; test mode is clearly labelled.
- The Pixel 8 must have a SIM with SMS; email needs SMTP credentials in the laptop's backend env (never committed).
- False positives → 30 s cancel window and thresholds tuned on recorded traces.

## Implementation notes (2026-11-23)

Verified against `siinn1706/NT208_HealthOS` (`backend/app/api/v1/endpoints/emergency.py`, `backend/app/schemas/emergency.py`):

- **Existing emergency profile & tokens (verified)**: Wired `GET/PATCH /v1/users/me/emergency-profile`, `POST /v1/users/me/emergency-profile/tokens` (`EmergencyShareTokenCreateBody { label, acknowledge_low_completeness }`), and cached `share_url` + card summary in DataStore (`SafetyPreferences`) so `EmergencyCardActivity` renders offline on the lock screen with a ZXing QR code.
- **Fall detector tuning**: Added a brief post-impact bounce-settle allowance (`postImpactSettleMs + 600 ms`) in `FallDetector` so residual cushion/floor bounce does not prematurely reset stillness detection while picking up the phone within 2 s still cleanly cancels detection.
- **Quick Settings & Glance**: Used `TileServiceCompat.startActivityAndCollapse` in `EmergencyCardTileService` for Android 14+ compatibility and built `EmergencyCardWidget` with `androidx.glance` offering one-tap Emergency Card and 5 s manual SOS buttons.
- **Dependencies & manifest**: Added `zxing-core`, `androidx-glance-appwidget`, and `androidx-glance-material3` from the version catalog to `app/build.gradle.kts`, and registered `ACCESS_FINE_LOCATION`, `SEND_SMS`, `USE_FULL_SCREEN_INTENT`, `VIBRATE`, `HIGH_SAMPLING_RATE_SENSORS`, `FallDetectionService`, `SosCountdownActivity`, `EmergencyCardActivity`, `EmergencyCardTileService`, and `EmergencyCardWidgetReceiver` in `AndroidManifest.xml`.

Verified: `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passed (55 tests, including `FallDetectorTest` and `SosSmsFormatterTest`).

Added 2026-12-07:

- Backend endpoint `POST /v1/emergency/sos` now lives in this repo (`server/backend/app/api/v1/endpoints/emergency_sos.py`, tests in `server/backend/tests/api/v1/test_emergency_sos_endpoint.py`, migration `051_emergency_sos_audit_event`). The app also sends its cached card share URL as `card_url`; the server quotes it only when it is an active token of the caller, because tokens are stored hashed.

Added 2026-12-08, SMS splitting: on the Pixel 8 with its current SIM, `SmsManager.divideMessage` throws `SecurityException` for a long Vietnamese SOS, because it reads the SIM group id and the app does not hold `READ_PHONE_STATE`. `SmsSender` caught that as "no permission", so a real SOS would have sent no SMS even with `SEND_SMS` granted. `SmsSender.divideForSending` now falls back to `SosSmsFormatter.splitUcs2`, which cuts 67-character UCS-2 parts and never splits a surrogate pair. `SosSmsFormatterTest` covers the splitter on the JVM, and the instrumented `SosSmsSplitTest` passed 2 of 2 on the Pixel 8 through the same path the SOS uses. Whether `sendMultipartTextMessage` itself accepts the parts without `READ_PHONE_STATE` is only shown by the live send below.

Added 2026-12-08, backend: `pytest tests/api/v1/test_emergency_sos_endpoint.py`, run inside the `docker-core-be-1` container on the current `server/backend` code, passed 17 of 17 (13 test functions, some parametrised).

Checked on Pixel 8 on 2026-12-08: the Home confirm platter, the 5-second countdown with alarm, and cancelling from the countdown or its notification all work; a cancelled SOS sends nothing to the backend.

Added 2026-12-08, owner decisions: the emergency card is no longer shown over the lock screen by default. The Safety screen has a "Hiện thẻ trên màn hình khoá" switch (default off); while it is off, opening the card from the tile or widget on a locked phone asks for device unlock first (`EmergencyCardActivity`, `EmergencyCardLockPolicy`). Minting the QR for an incomplete emergency profile now first shows the missing fields with "Bổ sung hồ sơ" and "Vẫn tạo mã", and only the second choice sends `acknowledge_low_completeness=true` ([plan](../261208-1516-review-findings-and-remaining-work/phase-07-safety-opt-ins.md)).

Still open:
- One live SOS in a quiet place: SMS delivery to a second phone with a working Maps link, and the email from `POST /v1/emergency/sos` in the contact's inbox. `SMTP_USER` and `SMTP_PASSWORD` are still empty in the backend env, so the email cannot be sent yet.
- Cushion-drop test mode on the device: countdown on the lock screen, then cancel. Fall detection is so far covered only by `FallDetectorTest`.
- The Quick Settings emergency card tile on the lock screen (with the lock-screen switch on, and the unlock prompt with it off) and the Glance widget with its SOS button, checked on the device.
- Airplane mode with SIM signal: the SMS still goes out and the email is sent from the outbox after reconnecting. The outbox path is covered by `SosOutboxHandlerTest` only; the 2026-12-08 offline pass covered water, doses and meals, not SOS.