---
phase: 1
title: "App SOS path"
status: in-progress
priority: P1
effort: "7h"
dependencies: []
---

# Phase 1: App SOS path

## Goal
A new SOS always alerts contacts, its email leaves as soon as the phone is online, and the location in its SMS is either fresh or labelled with its age.

Findings: #1, #3, #4, #13, #18, #21 (+ the #3/#1 test gap) from [the review report](../reports/261209-0830-code-review-codebase-ultra.md).

## File ownership
Only this phase edits these files. Paths are under `app/src/main/java/vn/uit/healthos/` and `app/src/test/java/vn/uit/healthos/`.
- Modify: `feature/safety/SosEvent.kt`, `feature/safety/SosEventStore.kt`, `feature/safety/SosController.kt`, `feature/safety/SosDispatcher.kt`, `feature/safety/LocationProvider.kt`, `feature/safety/SmsSender.kt`, `feature/safety/FallDetectionService.kt`, `core/data/outbox/OutboxDao.kt` and `core/data/outbox/OutboxRepository.kt` (one delete-by-event query only)
- Modify tests: `feature/safety/SosEventsTest.kt`, `feature/safety/SosSmsFormatterTest.kt`
- Create tests: `feature/safety/LocationFreshnessTest.kt` (pure function test)
- Read only: `core/data/outbox/OutboxFlusher.kt`, `core/data/session/SessionCleaner.kt`, `feature/safety/SafetyPreferences.kt`
- No longer touched: `feature/safety/SosApi.kt` (the `location_at` field was dropped in validation).

## Tasks & Steps

### 1. A stale in-flight SOS never swallows a new one (#1)
1. Add `SosEvents.dropStaleDispatch(current, nowMs)`: a DISPATCHING event whose `armedAtMs` is older than `STALE_DISPATCH_MS` (10 min, same as countdowns) moves to DONE with `finishedAtMs = nowMs`. It is closed, not resent (decision D1 in plan.md).
2. Use one `SosEvents.dropStale(current, nowMs)` that applies both the countdown and the dispatch rule, and call it from `SosController.arm()` and `SosController.restore()` instead of `dropStaleCountdown`.
3. `restore()` posts the final notification for an event closed this way, as it already does for a cancelled countdown.
4. <!-- Red Team: stale email row --> When `dropStale` closes a DISPATCHING event, delete that event's pending `sos.email` outbox row (by its `client_event_id`, which is the event id), so the next SOS's flush does not send the old incident's email first.
5. Update the `SosEventsTest.kt:117` assertion: a recent in-flight event still survives; an old one is closed. Add `arm()` tests: an old DISPATCHING event yields a new event id; a recent one is returned unchanged.

### 2. The SOS email is sent right away (#3)
1. <!-- Red Team: flush placement --> Inject `OutboxFlusher` into `SosDispatcher`. Call `outboxFlusher.flush(OUTBOX_TYPE_SOS_EMAIL)` after the contacts-refresh SMS block, so every SMS leaves first, inside `withTimeoutOrNull(10_000)`. Catch failures so the worker stays the fallback, but re-throw `CancellationException`. The server is idempotent on `client_event_id`, so a concurrent worker run cannot send twice.
2. Do not change `OutboxRepository.scheduleSync()`: the outbox row stays the fallback for offline sends.

### 3. Location freshness (#4, app only)
<!-- Validation: #4 is app-only; contract C5 dropped -->
1. Add `fixTimeMs: Long? = null` to `SosLocation` (defaulted, so persisted events still decode). Fill it from `Location.time` for both the fresh fix and `lastLocation`.
2. Reject a `lastLocation` older than `MAX_LAST_LOCATION_AGE_MS` (30 min, measured with `SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos`); return null so the SOS goes out without coordinates (decision D2).
3. A `lastLocation` younger than that is kept, and `SosSmsFormatter.formatMessage` writes "Vị trí (lúc HH:mm): <maps url>" when the fix is more than 2 min older than `occurredAt`.
4. No server or contract change: the SOS email request body is unchanged, and the email shows the location without its fix time.
5. Put the age decision in a pure function (`LocationFreshness.accept(fixAgeMs)`) and test it in `LocationFreshnessTest.kt`; extend `SosSmsFormatterTest.kt` for the "lúc HH:mm" line.

### 4. Sign-out does not drop a running SOS (#13)
<!-- Red Team: sign-out wipes contacts; in-memory flag; event owner -->
1. When an event enters DISPATCHING, snapshot into the persisted `SosEvent` what the dispatcher reads after the location wait: the cached contacts, user name, share URL and `ownerUserId` (the session user at arm time). The dispatcher reads these from the event, not from `SafetyPreferences`. New fields are defaulted so stored events still decode.
2. Add a persisted `clearAfterDispatch: Boolean = false` to `SosEvent`. `SosController.clearUserData()` cancels a countdown as today; when the stored event is DISPATCHING and fresh, it sets `clearAfterDispatch = true` and defers the whole cleanup (`store.clear()` and `safetyPreferences.clearUserData()`) to the dispatch `finally`. `restore()` of an event with the flag finishes the dispatch, then runs the cleanup.
3. When a different user signs in (`SessionCleaner.onSignedIn` calls `clearUserData()`), an event whose `ownerUserId` differs from the new user is always cleared, never resumed. The contacts-refresh step (`getProfile()`) runs only when the session user equals `ownerUserId`.
4. The SOS email row is already kept on sign-out by `OutboxRetention`, and `localDataOwner` keeps it from being sent under another account.
5. Tests with fakes: sign-out during the location wait still produces SMS rows from the snapshot; a different owner's kept event is cleared on sign-in.

### 5. Fall detector is not reset by unrelated writes (#18)
1. In `FallDetectionService`, collect `safetyPreferences.state.map { it.testModeEnabled }.distinctUntilChanged()` so `detector.updateConfig()` and the notification refresh run only when test mode changes.

### 6. Early SMS failure reports are kept (#21)
<!-- Red Team: recording QUEUED before the send could lose an SMS -->
1. `SmsSender.send(eventId, phone, text, onParts: (Int) -> Unit)` calls `onParts(parts.size)` just before `sendMultipartTextMessage`. In that callback `SosDispatcher` records only the part count (a new `SmsRecord` transition such as `withPartCount(n)`), leaving `launch` PENDING, so a process death before the radio call still resends the row on resume.
2. After `sendMultipartTextMessage` returns, record `QUEUED` as today; a throw records ERROR or NO_PERMISSION.
3. Test: a FAILED report delivered right after `withPartCount` is kept, and the row ends FAILED.

## Verification
- `.\gradlew :app:testDebugUnitTest --tests "vn.uit.healthos.feature.safety.*"` passes, including the new stale-dispatch, `arm()` and freshness tests.
- `.\gradlew :app:lintDebug` has no new warnings in `feature/safety`.
- On device (owner): with a fresh install, start a manual SOS, force-stop the app during the location wait, wait 11 min, press SOS again; a new event is created and SMS go out.

## Success criteria
- [x] An SOS pressed after a stale DISPATCHING event creates a new event and sends SMS and email.
- [x] A stale DISPATCHING event is closed, not resent, on `restore()`.
- [x] The SOS email request is attempted in the dispatcher, not only by the worker.
- [x] No location older than 30 min is sent; a 2-30 min old fix is labelled with its time in the SMS.
- [x] Signing out during the location wait still sends SMS (from the event snapshot) and queues the email; a different account signing in never resumes it.
- [x] Closing a stale event deletes its queued email.
- [x] Writing the profile cache does not reset the fall detector.
- [x] A send-failed report that arrives immediately marks the row FAILED.

## Risk assessment
- The 10 min bound could close a slow but real dispatch. Dispatch is bounded at about 13 s plus a 30 s profile call, so 10 min leaves a wide margin.
- The flush runs after every SMS, including the contacts-refresh batch, and is bounded at 10 s, so a slow backend delays only `complete()`. `OutboxFlusher` shares one mutex with leaderboard flushes; the timeout bounds that wait too.
- The event snapshot duplicates contact data for the life of one SOS and is cleared with the event.
