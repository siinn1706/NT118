---
phase: 8
title: "Missing unit tests from the audit"
status: completed
priority: P2
effort: "2h"
dependencies: []
---

# Phase 8: Missing unit tests from the audit

> Status note: landed upstream by a teammate in `0abffe0` (UCS-2 SMS split fallback with `SosSmsSplitTest` and `SosSmsFormatterTest`) and `db91bdf` (`DoseAlarmSchedulerTest` after moving the trigger rules into pure functions, and `ChatStreamInterruptionTest`), both already on this branch.

## Goal
Add the three tests the phase files promised but the repo does not have.

## Files to Create
- `app/src/test/java/vn/uit/healthos/feature/meds/DoseAlarmSchedulerTest.kt`
- A ChatViewModel stream test (new file or `ChatViewModelCacheTest.kt` neighbour)
- `app/src/test/java/vn/uit/healthos/feature/safety/SosSmsSplitTest.kt`

## Tasks & Steps
1. `DoseAlarmSchedulerTest`: next trigger time for a dose later today, a dose that already passed (rolls to tomorrow), a schedule crossing midnight, all in `Asia/Ho_Chi_Minh` with a fixed `Clock`. If the time math is buried in the Android call, extract a pure `nextTriggerAt(...)` function first (own `refactor` commit).
2. Chat stream closes without `done`: feed the ViewModel a stream that ends early and assert the message is marked failed and `retryAvailable == true`.
3. Long Vietnamese SMS: test the formatter output against UCS-2 limits (70 chars single, 67 per part) with a pure length helper; `SmsManager.divideMessage` itself stays untested on the JVM.

## Commits
One per test (3), plus the extract commit if needed.

## Verification
- `./gradlew testDebugUnitTest --tests '*DoseAlarmSchedulerTest*' --tests '*ChatViewModel*' --tests '*SosSms*'`
