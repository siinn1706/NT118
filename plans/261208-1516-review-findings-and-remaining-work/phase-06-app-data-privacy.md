---
phase: 6
title: "App data at rest and lock-screen privacy"
status: completed
priority: P1
effort: "4h"
dependencies: []
---

# Phase 6: App data at rest and lock-screen privacy

## Goal
Keep health data, SOS payloads and the emergency card link off other devices, other accounts and the lock screen.

## Files to Create / Modify
- `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/res/xml/backup_rules.xml`
- `app/src/main/java/vn/uit/healthos/core/data/outbox/OutboxRepository.kt`, `OutboxProcessor.kt`, `OutboxRetention.kt`, `OutboxEntity.kt` (doc comment)
- `app/src/main/java/vn/uit/healthos/core/data/db/UserDataDao.kt`
- `app/src/main/java/vn/uit/healthos/feature/meds/DoseAlarmReceiver.kt`
- `app/src/main/java/vn/uit/healthos/feature/climate/ClimateRepository.kt`
- `app/src/main/java/vn/uit/healthos/feature/meals/SnapScreen.kt` and the sign-out cleanup (`UserDataCleanup` or equivalent)
- `app/build.gradle.kts` (release base URL check)
- Tests under `app/src/test/java/vn/uit/healthos/core/data/outbox/`, `feature/climate/`, `feature/meds/`

## Tasks & Steps
1. Backup rules: exclude `root` (database, sharedpref, file, datastore) in both `<cloud-backup>` and `<device-transfer>`; mirror in `backup_rules.xml` for API < 31.
2. SOS outbox owner: an item queued with no session takes `localDataOwner()` (the last signed-in account) as owner; on account change, delete SOS items whose owner is null or another account. Test both paths.
3. Outbox TTL: drop `sos.email` items older than 24 h by `createdAt` instead of sending a stale alert. Test.
4. Dose notifications: `VISIBILITY_PRIVATE` with a generic public version ("Đến giờ uống thuốc"); when app lock is on, use the generic text in the private version too and `setAuthenticationRequired(true)` on Taken/Skip/Snooze (API 31+). Reuse `WidgetPrivacy` logic.
5. Open-Meteo: round latitude/longitude to 2 decimals before the request. Test the rounding helper.
6. Meal photos: delete the `cacheDir/meal_*.jpg` file after downscale or discard; sign-out also clears these files and the Coil memory and disk caches.
7. Release build: fail `assembleRelease` when `HEALTHOS_BASE_URL` is missing or not `https://`.

## Commits
One per step (7).

## Verification
- `./gradlew testDebugUnitTest lintDebug`
- Manual (owner, device): device-transfer exclusion, lock-screen notification text.
