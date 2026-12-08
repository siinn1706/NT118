---
title: "HealthOS Mobile — Android native app (NT118)"
description: "Build a new Kotlin + Jetpack Compose Android client on the HealthOS FastAPI backend, with Safety Net, camera heart rate and a context-aware AI doctor as signature features."
status: in-progress
priority: P1
effort: 40d
tags: [feature, mobile, android, frontend, backend]
blockedBy: []
blocks: []
created: 2026-11-23
---

# HealthOS Mobile — Android native app (NT118)

## Overview

Build a new Kotlin + Jetpack Compose Android client on the HealthOS FastAPI backend, with Safety Net, camera heart rate and a context-aware AI doctor as signature features. Demo on 2026-12-12 on a Pixel 8, with the backend on a laptop behind `cloudflared`. Scope and rationale: [brainstorm report](../reports/brainstorm-261123-1017-healthos-mobile-nt118.md), section 10.

Mode: **parallel**, two developers (Dev A: data/API-heavy features, Dev B: device/sensor-heavy features). Effort is in person-days: 40 planned against 40 available (2 people × 20 days, 11-23 → 12-12), so there is no buffer; the cut order in Phase 9 is the buffer.

## Phases

| # | Phase | Owner | Dates | Status |
|---|-------|-------|-------|--------|
| 1 | [Foundation](./phase-01-foundation.md) | A + B | 11-23 → 11-25 | In progress (code done; named tunnel, `/v1/health` ping from the Pixel 8 and gallery check on the Pixel 8 pending) |
| 2 | [Auth & Onboarding](./phase-02-auth-onboarding.md) | A | 11-26 → 11-28 | Done (on-device check of sign-up OTP, onboarding draft resume, biometric prompt and logout pending) |
| 3 | [Home, Steps & Climate Coach](./phase-03-home-steps-climate.md) | B | 11-26 → 11-30 | Done (on-device walk test pending; offline Home from cache checked on Pixel 8; Health Connect read optional and not built) |
| 4 | [Meals Snap](./phase-04-meals-snap.md) | A | 11-29 → 12-02 | Done (on-device photo snap test against the AI worker pending) |
| 5 | [AI Doctor Chat](./phase-05-ai-doctor-chat.md) | A | 12-03 → 12-06 | Done (tunnel streaming latency, live Vietnamese voice and emergency phrase on device, and a unit test for a stream that closes without `done`, pending; image attachment and hold-to-talk mic are open owner decisions) |
| 6 | [Medications & Alarms](./phase-06-medications-alarms.md) | A | 12-07 → 12-09 | Done (screen-off alarm, airplane-mode taken sync and post-reboot alarm on device pending; no `DoseAlarmScheduler` unit test yet) |
| 7 | [Safety Net](./phase-07-safety-net.md) | B | 12-01 → 12-05 | Done (UI and cancel checked on Pixel 8; live SMS/email send, airplane-mode SOS, cushion-drop test mode, lock-screen tile and widget, a unit test for splitting long Vietnamese SMS, and a recorded run of the backend SOS tests pending) |
| 8 | [Camera Heart Rate](./phase-08-camera-heart-rate.md) | B | 12-06 → 12-09 | Done (3-reading on-device check, 20 paired readings against a pulse oximeter and `tools/ppg_validation.py` pending) |
| 9 | [Integration & Demo](./phase-09-integration-demo.md) | A + B | 12-10 → 12-12 | Done (named tunnel, live SOS send, PPG validation, full on-device regression through the tunnel, TalkBack pass on device, signed release APK, recorded run of the backend SOS tests, and venue rehearsal with hotspot fallback and backup videos pending) |

Phase 1 blocks every other phase. Phases 2/4/5/6 (A) and 3/7/8 (B) run in parallel with disjoint file ownership. Phase 9 needs all of them.

## Shared-file rule

Each feature lives in its own package `feature/<name>/`. Only these files are shared, and each edit to them is a small additive change in its own commit: `AndroidManifest.xml`, `core/data/db/AppDatabase.kt` (entity list), `navigation/AppNavHost.kt` (one graph call per feature, stubbed in Phase 1), `gradle/libs.versions.toml`. Room used destructive migration until the schema freeze at v4 (Phase 9); `fallbackToDestructiveMigrationFrom` now covers only versions 1 to 3, and later changes ship as auto-migrations (the schema is at v7).

## Acceptance criteria (whole plan)

- [x] Each ZenBuddy capability has an equal or better counterpart (steps, food scan, AI chat, reminders, exercise suggestions, profile/TDEE, weather).
- [ ] Safety Net, camera heart rate and the AI doctor run on the real Pixel 8 against the tunnelled backend; no mock data.
- [x] Offline: with the network off, the user can open Home (cached), log a meal manually and mark a dose taken; both sync automatically when the network returns. (Verified on Pixel 8 on 2026-12-08, see phase 9.)
- [x] Light and dark themes meet WCAG AA contrast (token table in the brainstorm report, section 8).
- [ ] `./gradlew assembleDebug testDebugUnitTest lintDebug` passes on `main` at the 12-10 freeze. (The checks pass on `feat/liquid-glass-ui`, but that work is not on `main` yet: PR #2 is still open, and merging it is the owner's decision.)

## Non-goals

FCM push, appointments, visit-prep, PDF reports, achievements, Pill Scanner, AI Rep Coach, Wear OS, admin/subscription screens, full two-way offline sync, Play Store release.

## Validation Log

### Session 1 — 2026-11-23
- Apple Watch: cannot pair with Android; an iPhone Shortcuts bridge was offered and **declined**. Heart rate comes from camera PPG, steps from the Pixel sensor.
- Overrun cut order confirmed: chat voice/image → Climate Coach → Glance widget → adherence chart.
- Plan files stay in English.
- Open `[UNVERIFIED]` items to confirm at the start of their phase: OTP sign-up order and emergency-contacts write path (Phase 2), meal analysis response shape (Phase 4), emergency flag in the stream final event (Phase 5), reminder id in `/medications/today` (Phase 6).

## Open decisions for the owner

- Chat image attachment: the upload code exists but is hidden behind `IMAGE_ATTACH_ENABLED = false` in `ChatScreen.kt`, because the backend sends only text to the model. Either keep it hidden for the demo or make the backend pass images to a vision model and turn the flag on.
- Chat mic: it is tap-to-toggle, not the hold-to-talk mic described in Phase 5. Either keep tap-to-toggle and record that choice, or change it to hold-to-talk.
- Liquid glass motion: the SDF neck between a trigger and its platter or menu is not built, and the Home heart-rate card has no shared bounds (only the steps card does). Either build them or record them as dropped.

## Repositories

- One repo rooted at `D:/NT118/repo-nt118`: the Android Gradle project at the root, `plans/` and `docs/` alongside.
- The HealthOS backend lives in `server/` of this repo (imported from NT208_HealthOS); backend changes such as the SOS email endpoint (Phase 7) are made there, not in a separate HealthOS repo.
