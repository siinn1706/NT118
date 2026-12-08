---
phase: 1
title: "PR #2 review fixes"
status: completed
priority: P1
effort: "3h"
dependencies: []
---

# Phase 1: PR #2 review fixes

## Goal
Fix the five findings from the review of the PR #2 diff before it merges.

## Files to Create / Modify
- Modify: `app/src/main/java/vn/uit/healthos/core/designsystem/component/GlassMorphPopover.kt`
- Modify: `app/src/main/java/vn/uit/healthos/core/designsystem/component/GlassDialog.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/home/HomeScreen.kt` (SOS `onConfirm` guard only)
- Modify: `app/src/main/java/vn/uit/healthos/feature/meals/MealsApi.kt`
- Modify: `app/src/main/java/vn/uit/healthos/core/designsystem/motion/AdaptiveGlassTone.kt`
- Modify: `app/build.gradle.kts` (signing key lookup)
- Modify: `server/backend/app/adapters/database.py`
- Tests: `app/src/test/.../feature/meals/MealOutboxHandlerTest.kt`, `app/src/test/.../core/designsystem/motion/AdaptiveGlassToneTest.kt`, `server/backend/tests/adapters/test_database_rollback_logging.py`

## Tasks & Steps
1. Closing popovers and dialogs: while `!active`, add `clearAndSetSemantics {}` and `focusProperties { canFocus = false }` to the panel so TalkBack and the keyboard cannot reach items during the exit animation. Same pattern in `GlassDialog`.
2. SOS confirm: in `HomeScreen`, `onConfirm` returns early unless `confirm.isOpen`, so a second activation cannot start `SosCountdownActivity` twice.
3. Meals outbox: `@EncodeDefault(EncodeDefault.Mode.ALWAYS) val grams: Double = 100.0`, so payloads queued by older builds (no `grams` key) decode again. Add a test that decodes a legacy payload without `grams`.
4. Tone throttle: set `lastSampleAt` before calling `sample()`; test that a failing sampler is retried at most at the throttle rate.
5. Release signing: treat a blank `local.properties` value as missing and fall back to the environment variable.
6. Backend rollback log: count only `RequestValidationError` and `HTTPException` with status < 500 as client errors; a bare `pydantic.ValidationError` from service code is a server error and keeps its traceback. Pass `hide_parameters=True` to both engines so 5xx logs carry no bound values.

## Commits
One commit per step (6), each with its test.

## Verification
- `./gradlew testDebugUnitTest --tests '*MealOutboxHandlerTest*' --tests '*AdaptiveGlassToneTest*'`
- `pytest tests/adapters/test_database_rollback_logging.py tests/adapters/test_database_pool_config.py`

## Status Note
- Steps 1–4 (closing popover/dialog TalkBack and keyboard guards, SOS confirm guard while closing, meals outbox `grams` `@EncodeDefault` + legacy payload test, and `AdaptiveGlassTone` throttle before `sample()`) are completed on `work/app-b`.
- Steps 5–6 (`app/build.gradle.kts` release signing fallback and `server/backend/app/adapters/database.py` rollback logging) landed from sibling worktrees in `9b2738f` and `dcb6ee8`.
