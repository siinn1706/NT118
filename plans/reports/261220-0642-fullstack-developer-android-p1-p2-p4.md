# Android remediation report: phase 1 (PDF), phase 2 (NFC URL policy), phase 4 (safety net)

Date: 2026-12-20. Outcome: all three Android scopes are implemented. `assembleDebug testDebugUnitTest lintDebug` passes. The full unit suite (833 tests) passes on rerun. One test, `TokenAuthenticatorTest`, failed once under load; it is a pre-existing timing flake and is described below. Nothing was committed. Pending icon, theme and notification small-icon diffs were left as they were, and the `ic_stat_healthos` line in the manifest is still there.

## A. Clinical PDF parity (phase 1, Android part)

- `app/src/main/java/vn/uit/healthos/feature/profile/report/HealthReportPdfExporter.kt`: the online export now sends `includeSensitive = true`.
- `app/src/test/java/vn/uit/healthos/feature/profile/report/LocalClinicalPdfModelTest.kt`: the DTO default test (line ~288) still asserts `false` for the conservative default, and now also checks that `true` serializes. The online export test captures each request body and asserts `includeSensitive == true` and that `"medication"` is in `sections` for both 7d and 30d.

## B. `NfcPayloadPolicy` hardening (phase 2, Android part)

- `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt`: `validateShareUrl` and `canEnableWriteButton` take `requirePublicHttps: Boolean = !BuildConfig.DEBUG`.
  - **Rejected in every build:**
    - user-info in the URL;
    - `localhost` and `*.localhost`;
    - `127/8`, `0/8` and `10.0.2.2`;
    - `::1` and `::`;
    - IPv4-mapped loopback;
    - non-canonical IPv4 literals (`127.1`, `0x7f…`, leading zeros);
    - paths that are not `/e/{token}`.
  - **Also rejected in release:**
    - HTTP;
    - single-label hosts such as `minio`;
    - RFC 1918, CGNAT `100.64/10`, `169.254/16` and multicast addresses;
    - `fe80::/10`, `fc00::/7` and `ff00::/8`.
  - IPv6 literals are parsed with `InetAddress` only after a hex/colon character check, so no DNS lookup can happen.
- `app/src/test/java/vn/uit/healthos/feature/safety/card/NfcPayloadPolicyTest.kt`: 4 new tests cover the always-rejected cases, release versus debug behaviour, and the classification of format failures.

## C. Phase 4: safety net

**Dual-SIM SOS SMS**
- `SmsSender.kt`:
  - **Active SIM lookup without READ_PHONE_STATE:** reads the subscription in each SIM slot. The slot count comes from `activeModemCount` on API 30+ and defaults to 2 slots on API 29. The per-slot lookup uses `SubscriptionManager.getSubscriptionId(slot)` on API 34+, and `getSubscriptionIds(slot)` wrapped in `runCatching` on API 29–33.
  - **Candidate order (`candidateSmsSubscriptionIds`):** default SMS SIM, then default voice SIM, then active SIMs that are not the data SIM, then the generic default, then the data SIM. Duplicates are removed and the list is capped at 2. `resolveSmsSubscriptionId` returns the first candidate.
  - **Immediate failover:** if handing the message to the radio throws a `RuntimeException`, the next SIM is tried.
  - **Report order:** `onParts` still runs before `sendMultipartTextMessage`.
- **Later failover (`SosEventReceiver.kt`, `SosEvent.kt`, `SosController.kt`, `SosDispatcher.kt`):** after a send has been queued, the radio can report failure later.
  - Each report intent now carries the attempt number and the SIM (subscription id). The attempt number is also part of the intent's data URI.
  - When a sent report says `RESULT_ERROR_NO_SERVICE`, `RADIO_OFF` or `GENERIC_FAILURE`, the controller resends that contact's message exactly once on the other SIM. `SosEvents.beginSmsFailover` makes sure only one retry starts per contact.
  - Reports from the abandoned first attempt are ignored, using the new `SmsRecord.attempt`.
  - The resent text is the same message, rebuilt by `SosDispatcher.smsTextFor(event)`.
  - If the retry happens after the dispatch has already finished, the result notification is refreshed.

**SOS screen and banners**
- **Leaving the SOS screen while it is sending (`SosCountdownActivity.kt`):**
  - Back now depends on the phase (`sosBackAction`). During the countdown it cancels the SOS; while sending it minimizes; on the result screen it closes.
  - While sending there is a "Thu nhỏ về ứng dụng" button. It opens `MainActivity` with `NEW_TASK | SINGLE_TOP` and then calls `finish()`; the SOS service keeps running.
- **Banners (`MainActivity.kt`, `sosBannerMode`):**
  - When the app is unlocked, the interactive banner stays inside the `Column`.
  - When the app lock is showing, a read-only `LockedSosDispatchBanner` is drawn above `AppLockOverlay`. It shows only a status line: no contacts, no location and no action.

**Separate tasks for the emergency screens**
- `AndroidManifest.xml`: `taskAffinity=""` and `excludeFromRecents="true"` on both SOS activities. The existing diffs are kept.
- `EmergencyCardActivity.openIntent(context, showWhenLocked)` adds `FLAG_ACTIVITY_NEW_TASK`. All 4 callers now use it: `HomeScreen`, `SafetyScreen`, `EmergencyCardTileService` and `SosWidget`.

**NFC tag writing**
- `NfcTagWriter.kt`:
  - `formatBlankTag` rethrows `TagLostException` before catching `IOException`, so a lost tag is reported as `TagLost`. Any other `IOException` or `FormatException` maps to `UnsupportedTag`, and the tag's `techList` is logged.
  - `RuntimeException` is now caught and reported as `IoError`.
- `SafetyScreen.kt`:
  - The write guard (`writingGuard`) is released in `finally` only when the write did not succeed.
  - Back, scrim taps and Cancel are all blocked while the dialog is in the Writing state.
- `strings_safety.xml`: the unsupported-tag message is clearer, and the minimize and locked-banner strings were added. There is no other locale.

**Session end and boot receivers**
- `SosController.onSessionEnded()` stops fall detection unless `event.isActive`. `SafetyCleanupModule` now calls it.
- `BootReceiver.kt` and `SafetyBootReceiver.kt` catch errors inside `goAsync()`: `CancellationException` is rethrown and other exceptions are logged.

**Tests**
- `SosDispatchLifecycleTest` has 7 new tests covering:
  - the data-only eSIM ordering;
  - capping and de-duplication of candidates;
  - which failover result codes trigger a retry;
  - a single later retry, with stale reports ignored;
  - no retry when there is no other SIM or the error is not a network error;
  - the retry after the dispatch is done;
  - `onSessionEnded` with and without an active SOS.
- New `SosCountdownPolicyTest`.
- `LockGateTest` has 2 new tests for the banner mode.

## Skipped or already fixed

Nothing in scope was already fixed in the source. Two items differ from the plan wording:

- **Opportunistic-SIM filtering:** the plan's `activeSubscriptionInfoList` filter was not implemented. The app does not declare `READ_PHONE_STATE`, so the call would always throw and lint would flag `MissingPermission`. The per-slot lookup covers the same need.
- **Locked banner has no tap action:** this is stricter than "tap allowed when safe". The SOS details screen shows contact names, phone numbers and the location.

## Gradle results

- Narrow run: `:app:testDebugUnitTest` for `feature.safety.*`, `LockGateTest` and `LocalClinicalPdfModelTest` passed.
- First full `assembleDebug testDebugUnitTest lintDebug` run: 833 tests, 1 failure in `TokenAuthenticatorTest` ("new session signed in during refresh keeps its tokens", line 178).
  - That test depends on `Thread.sleep(50)` timing, and the backend agent's pytest was loading the machine at the time.
  - I did not touch it. It passes when run alone, and the full suite passed on `--rerun`.
- Rerunning the full command afterwards: BUILD SUCCESSFUL, including `lintDebug` with no errors. I could not open the lint HTML report because a local `.ckignore` blocks access to `build/`, so new lint warnings, if any, were not reviewed.

## Needs real-device verification (Pixel 8 or Dual-SIM phone)

- Dual-SIM with "Ask every time" plus a data-only eSIM: the SMS should go out on the voice SIM.
- Set the data-only eSIM as the SMS SIM: the later NO_SERVICE report should trigger one resend on the physical SIM. Check logcat for the `SosController` "retrying once" line.
- Back or "Thu nhỏ" while the SOS is sending should land on MainActivity with the banner, and the SMS and email should still complete.
- With App Lock on during dispatch, the read-only banner should appear above the lock overlay.
- Open the emergency card, then launch the app shortcut: the card should survive. Check with `adb shell dumpsys activity activities`.
- Tap a student or bank card on the NFC writer: expect the "không hỗ trợ NDEF" message and `techs=` in logcat.
- Pull an NTAG215 away mid-write: expect TagLost.
- Try to dismiss the dialog while it is writing: it should not close.

## Concerns

- With `excludeFromRecents`, an SOS screen that is left via Home cannot be reopened from Recents. It can still be reached through the SOS notification, through MainActivity's automatic relaunch during the countdown, and through the banner while sending.
- The later SIM retry runs synchronously inside `SosEventReceiver.onReceive`, on the main thread. It is one short call to the phone system service, chosen so that the process cannot die between the report and the resend.
- `TokenAuthenticatorTest` is timing-dependent and flaky under host load. This is not caused by these changes.
