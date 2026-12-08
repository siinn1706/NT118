---
phase: 7
title: "Safety opt-ins"
status: completed
priority: P1
effort: "3h"
dependencies: [6]
---

# Phase 7: Safety opt-ins

## Goal
Apply the owner's 2026-12-08 decisions: the emergency card shows on the lock screen only when the user turns it on, the card is cached only once published, and minting a QR for an incomplete profile asks the user first.

## Files to Create / Modify
- `app/src/main/java/vn/uit/healthos/feature/safety/card/EmergencyCardActivity.kt`, `EmergencyCardTileService.kt`, widget card button
- `app/src/main/java/vn/uit/healthos/feature/safety/SafetyViewModel.kt`, the safety settings screen and its DataStore
- `app/src/main/java/vn/uit/healthos/feature/safety/SosApi.kt` (`acknowledge_low_completeness`)
- `app/src/main/res/values/strings*.xml`
- Tests under `app/src/test/java/vn/uit/healthos/feature/safety/`

## Tasks & Steps
1. Add a "Hiện thẻ trên màn hình khoá" switch (default off) stored in the safety DataStore.
2. `EmergencyCardActivity`: call `setShowWhenLocked(enabled)` at runtime instead of the manifest attribute; when off and the device is locked, request unlock (`KeyguardManager.requestDismissKeyguard`) before showing the card.
3. Cache the card in `SafetyViewModel` only when it is published; clear the cache on unpublish.
4. QR minting: first call with `acknowledge_low_completeness=false`; on 409 `INSUFFICIENT_PROFILE`, show a glass dialog listing the missing fields with "Bổ sung hồ sơ" and "Vẫn tạo mã"; only the second choice re-sends with `true`. Test the ViewModel state machine.

## Commits
One per step (4).

## Verification
- `./gradlew testDebugUnitTest --tests '*Safety*'`
