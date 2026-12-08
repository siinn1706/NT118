---
title: "Phase 9: Integration & Demo"
status: done-with-concerns
priority: P1
effort: 6d
dependencies: [2, 3, 4, 5, 6, 7, 8]
---

# Phase 9: Integration & Demo (Dev A + Dev B)

## Goal

Freeze, harden and rehearse: one signed APK on the Pixel, the backend running through the tunnel, a scripted demo that shows every signature feature, and the report material.

## Tasks

### 12-10 — Freeze (both)
1. Schema freeze: stop destructive Room migration; export Room schema; bump `versionCode`.
2. Full regression on device through the tunnel: auth → onboarding → Home → steps → meals snap → chat (stream + voice) → meds alarm → SOS (test mode) → PPG.
3. Offline pass: airplane mode → Home cached, manual meal, dose taken, SOS SMS → reconnect → outbox drains (check backend data).
4. Accessibility sweep: TalkBack labels on icon buttons, touch targets ≥ 48 dp, font scale 1.3 without clipping, contrast in both themes.

### 12-11 — Polish (A: app, B: demo kit)
5. A: fix regressions, empty/error states, app icon + splash in Vital Bloom, signed release APK (`assembleRelease` with a local keystore kept out of git).
6. B: `docs/demo-script.md` (8–10 min, order: Vital Orb Home → meals snap → AI doctor voice + emergency banner → meds alarm on lock screen → fall SOS with a second phone receiving SMS/email → camera heart rate vs oximeter → offline sync), comparison table vs ZenBuddy, PPG validation results.
7. B: `docs/backend-tunnel.md` checklist: start Docker stack, warm the AI worker with one image, verify SMTP, start `cloudflared`, health-check both hostnames.

### 12-12 — Demo
8. Morning rehearsal on the venue network; fallback: phone hotspot for the laptop; pre-recorded video of each signature feature in case the network fails.

## Verification

- `./gradlew assembleDebug testDebugUnitTest lintDebug` green; backend SOS tests green.
- Every acceptance criterion in `plan.md` ticked with evidence (screenshot, backend record, or test output).

## Risks

- Venue Wi-Fi blocks the tunnel → hotspot + recorded video.
- Late features: cut order is voice/image in chat → Climate Coach → Glance widget → adherence chart.

## Implementation notes (2026-11-23)

Completed all code, freeze, polish, accessibility, and documentation deliverables in the Android repository:

- **Schema freeze**: Removed `fallbackToDestructiveMigration` from `core/data/DataModule.kt`; exported Room schema v4 at `app/schemas/vn.uit.healthos.core.data.db.AppDatabase/4.json`; bumped `versionCode = 2`, `versionName = "1.0.0"` in `app/build.gradle.kts`. The schema did not stay at v4: `AppDatabase` is now `version = 7`, upgraded through `AutoMigration` 4 to 5, 5 to 6 and 6 to 7, with schemas 5 to 7 exported next to 4. No destructive fallback applies from v4 on; `DataModule.kt` still drops only the development-only versions 1 to 3 through `fallbackToDestructiveMigrationFrom`.
- **Visual & accessibility polish**: Replaced default template launcher/splash vectors with Vital Bloom teal + heart/ECG adaptive icons (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`); audited touch targets (raised chat speaker & attachment dismiss `IconButton`s to 48 dp with Vietnamese `contentDescription`); verified zero remaining `FeaturePlaceholder` references across production navigation; added `ThemeContrastTest` proving WCAG AA ≥ 4.5:1 contrast ratios for light and dark theme token pairs.
- **Demo kit & checklists**: Authored `docs/demo-script.md` (8–10 min live walkthrough, ZenBuddy comparison table, venue fallback plan) and added the 15-minute pre-demo checklist to `docs/backend-tunnel.md`. No features were cut, but chat image attachment is hidden behind `IMAGE_ATTACH_ENABLED = false` in `ChatScreen.kt` (see the open decisions below).

Verified: `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passed with zero errors.

Verified on Pixel 8 (Android 17) on 2026-12-08, benchmark build against the backend running in Docker on the dev laptop:
- Offline pass: with airplane mode on and the backend unreachable, a cold start showed Home from cache ("Ngoại tuyến · Dữ liệu lúc 10:00"); 250 ml water, a dose marked taken and a manual meal were saved locally. After reconnecting, the outbox sent all of them (`POST /v1/reminders/{id}/done` 200, `POST /v1/meals` 201) and the meal moved from "Đang chờ đồng bộ" to today's meals.
- The first offline pass lost the manual meal: the app's Json leaves out properties equal to their Kotlin default, so `grams = 100.0` never reached the server, which rejected the meal with 400 and the outbox dropped it. An audit of every request body found four more fields lost the same way (`DeviceConnectBody.provider` and `scopes`, `HealthRecordIn.source_app`, `EmergencyShareTokenCreateBody.acknowledge_low_completeness`). All five now have no Kotlin default, and `RequiredRequestFieldsTest` checks the encoded JSON.
- The backend logged rejected request bodies, passwords included, at ERROR through `get_db`'s rollback handler. Client errors (4xx, validation) now log only the exception type (`server/backend/tests/adapters/test_database_rollback_logging.py`).
- SOS: the confirm platter, the 5-second countdown and cancelling from the countdown work; a cancelled SOS sends nothing to the backend.
- The first open of the Safety screen after a cold start was janky. A Perfetto trace showed the cost on the RenderThread: the shared-bounds crossfade resized its offscreen layers every frame. With the fade layers kept at a fixed size, janky frames on that first open dropped from about 14.5 % to 2.6–4 % on the Pixel 8 (commits `b638073` and `dd6b01e`; details in the liquid glass motion plan).

Release signing: `app/build.gradle.kts` now signs `assembleRelease` when the four `RELEASE_*` entries are set in `local.properties` or the environment (commit `1cca88a`, documented in `README.md`). `local.properties` has no `RELEASE_*` entries yet, so a release build is still unsigned until the team keystore is added.

Backend SOS tests: on 2026-12-08, `server/backend/tests/api/v1/test_emergency_sos_endpoint.py` passed 17 of 17 inside the backend container; see phase 7.

Still open:
- SOS dispatch end to end (SMS delivery to the contact and the email from the server), checked once in a quiet place; `SMTP_USER` and `SMTP_PASSWORD` are still empty on the dev backend. The SOS SMS part of the offline pass has not been run either.
- Camera heart rate (PPG) against the pulse oximeter; it needs a finger on the camera. `docs/ppg-validation.csv` holds only its header row, so the "PPG validation results" deliverable of task 6 does not exist yet; `docs/demo-script.md` now tells the presenter that these results are still pending.
- Signed release APK: the Gradle wiring is done, but the team keystore and its `RELEASE_*` entries are not set up.
- The named Cloudflare tunnel (`healthos-demo`) is not created and neither hostname has been health-checked; no box in the `docs/backend-tunnel.md` pre-demo checklist is ticked. The on-device notes above ran against Docker on the dev laptop, not through a tunnel.
- Full regression on the device through the tunnel: auth, onboarding, the step walk test, meals snap, chat stream and voice, the meds alarm on the lock screen, SOS test mode and PPG. Meals snap and the AI doctor also need `AI_PROXY_API_KEY`, which is still empty, and the AI worker has not been warmed with an image.
- TalkBack on the real device. The accessibility sweep so far is a code audit (48 dp targets, `contentDescription`) plus `ThemeContrastTest`; no TalkBack run is recorded.
- Venue rehearsal on the morning of 12-12, the phone hotspot fallback, and a pre-recorded video of each signature feature (meals snap, AI doctor, fall SOS, PPG); none of these videos exist yet.
- Ticking the acceptance criteria in `plan.md` with evidence; the on-device criterion and the `main` freeze criterion are still open.

Open decisions for the owner (neither done nor cut):
- Chat image attachment: the attach button is hidden by `IMAGE_ATTACH_ENABLED = false` because the backend chat stream sends text only to the model; an uploaded image is stored but not passed to the model. Either record it as cut (the cut order above allows it) or extend the backend to send images to a vision model and turn the flag on.
- Chat mic: it is a tap-to-toggle button, not the hold-to-talk mic the AI doctor phase describes. Either keep tap-to-toggle and update the plan, or switch to hold-to-talk.
- Liquid glass motion: the SDF neck joining a trigger to its platter or menu during the morph is not built, and the heart-rate card on Home has no shared bounds (only the steps card does). The liquid glass motion plan lists both as open decisions for the owner; each needs a build-or-drop decision.
