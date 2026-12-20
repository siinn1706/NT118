# Android implementation report: Smart Coach, Home, OS polish, and test hygiene

## Outcome

Every Android item in the coach/home/OS-polish/test-hygiene phase is implemented. The full plan gate passes, and the Coach DataStore suites passed 10 out of 10 runs in a row with `--rerun`. No item was already fixed in the current source, so none were skipped. Nothing outside `app/` was touched, and the earlier uncommitted Android edits are preserved, including the SOS and EmergencyCard `taskAffinity` entries in `AndroidManifest.xml`.

## Changed files (all under `app/src/`)

Main sources:
- `main/java/vn/uit/healthos/feature/coach/SleepScheduleResolver.kt`: adds the pure function `SleepScheduleMath.filterWakeAlarmTriggerMs(triggerTimeMs, creatorPackage, ownPackage)`. `nextAlarmTriggerMs()` now ignores an `AlarmClockInfo` whose `showIntent.creatorPackage` equals `context.packageName`.
- `main/java/vn/uit/healthos/feature/home/HomeRepository.kt`: when the summary call fails, the cached `summaryJson` is kept only if `existing.updatedAtMs` falls on today in `zone`. Otherwise it is set to `null`, never `"{}"`. `updatedAtMs = clock()` still reflects the vitals and exercises refresh.
- `main/java/vn/uit/healthos/feature/coach/CoachTickReceiver.kt`: `onClockChanged()` now runs for both `ACTION_TIME_CHANGED` and `ACTION_TIMEZONE_CHANGED`.
- `main/java/vn/uit/healthos/feature/coach/NotificationLogStore.kt`: when `lastSentAtMs > nowMs`, `resetFutureLastSent` now resets both `lastSentAtMs = 0L` and `sentMoments = emptyList()`. A log without a future send is left unchanged.
- `main/java/vn/uit/healthos/core/data/session/AppPreferencesRepository.kt`: `resetForAccountSwitch()` also removes `KEY_USE_PHONE_SLEEP`, `KEY_COACH_NOTIFICATIONS`, and `KEY_CALENDAR_SIGNALS`. To make this testable, the primary constructor is now `internal` and takes a `DataStore<Preferences>`. A public `@Inject constructor(@ApplicationContext Context)` keeps Hilt wiring unchanged, following the same pattern as `HomeRepository`.
- `main/AndroidManifest.xml`: `ShareTargetActivity` gets `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|density|keyboardHidden"`. This is the only change I made to this file.
- `main/java/vn/uit/healthos/core/ui/IncomingSharedImage.kt`: `ingestFromIntent` still owns stripping the share extras, but it now strips them only after `ingestUri` finishes, whether it returns a result or throws a non-cancellation exception. On `CancellationException` the extras stay. A missing URI still strips immediately. The ordering lives in a testable helper, `stripAfterIngest(strip, ingest)`.
- `main/java/vn/uit/healthos/core/ui/ShareTargetActivity.kt`: adds `Log.w("ShareTarget", "Rejected incoming share: ${reason}")` and a log line with only the exception class name when `startActivity` fails. Neither log records a URI, path, or other personal data.
- `main/java/vn/uit/healthos/navigation/AppNavHost.kt`: the `PUSHED_SCREEN` branch now does `popUpTo(HomeRoute) { saveState = currentOnTab }` together with `launchSingleTop`, and its KDoc is updated. In the share preview dialog, the image gets `padding(top = 4.dp)` and an explicit `alignment = Alignment.Center` with `ContentScale.Crop`.
- `main/java/vn/uit/healthos/feature/coach/breathing/BreathingHaptics.kt`: on API 33 and above, cues use `vibrate(effect, VibrationAttributes.createForUsage(USAGE_MEDIA))`. Each cue sets `activeUntilElapsedMs = elapsedRealtime() + effect duration + 100 ms` of start-latency slack. For compositions, the duration is the sum of the delays plus `getPrimitiveDurations`, with 600 ms assumed when the device does not report one. `cancel()` calls `vibrator.cancel()` only while `elapsedRealtime() < activeUntilElapsedMs`. The pure timing rules are in `BreathingHapticsTiming`.

Tests:
- New `test/java/vn/uit/healthos/testing/InMemoryPreferencesDataStore.kt`: a `Mutex` plus a `MutableStateFlow<Preferences>` implementing `DataStore<Preferences>`.
- `test/.../feature/coach/NotificationLogStoreTest.kt`: now uses the in-memory store. New tests cover a rollback that lets the same moment send again (`claim(14:30, MEAL_LUNCH)`, then reset at 09:00, then `claim(09:10, MEAL_LUNCH)` returns `SEND`), a rollback that lifts `DAILY_LIMIT`, and a reset that leaves a log without a future send untouched.
- `test/.../feature/coach/CoachNudgeStateTest.kt`: now uses the in-memory store. It keeps one file-backed smoke test (`PreferenceDataStoreFactory`, a `coach-<UUID>.preferences_pb` file, and `cancelAndJoin()` of the store scope in `@After`).
- `test/.../feature/coach/SleepScheduleResolverTest.kt`: two new tests. HealthOS's own 08:30 alarm is ignored, while an alarm from another app or with an unknown creator still counts.
- `test/.../feature/home/HomeRepositoryTest.kt`: two new tests. A partial refresh on a new day stores `summaryJson == null`. A partial refresh on the same day keeps the cached summary.
- New `test/.../core/data/session/AppPreferencesRepositoryTest.kt`: checks that the three Coach keys return to their defaults, that the existing resets still apply, and that the local data owner is kept.
- New `test/.../core/ui/IncomingSharedImageTest.kt`: checks that extras are stripped after success, stripped after failure, and not stripped on cancellation.
- New `test/.../feature/coach/breathing/BreathingHapticsTimingTest.kt`: covers the cancel window and the composition length.

## Skipped items

None. I checked every item against the current source before editing, and none had been fixed yet. `classifyPendingRoute` already had coverage in `WidgetIntentsTest`. The `popUpTo` behaviour itself needs a `NavController`, and the project has no Robolectric, so it is listed for device verification below.

## Gradle results

- Narrow run (`ak host gate -- .\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.coach.*" --tests ...HomeRepositoryTest ...AppPreferencesRepositoryTest ...IncomingSharedImageTest ...WidgetIntentsTest`): BUILD SUCCESSFUL.
- First full gate: `lintDebug` failed with 1 `WrongConstant` error in my `BreathingHaptics` code, because primitive IDs were passed to `getPrimitiveDurations` through an `IntArray`. I fixed it by querying the durations with literal `Composition` constants.
- Full gate (`ak host gate -- .\gradlew.bat assembleDebug testDebugUnitTest lintDebug :app:assembleBenchmark :app:assembleNonMinifiedRelease`): BUILD SUCCESSFUL. `TokenAuthenticatorTest` did not flake.
- Coach suites over 10 consecutive runs (`:app:testDebugUnitTest --tests "vn.uit.healthos.feature.coach.*" --rerun`): 10 of 10 passed.
- I could not open per-test XML counts under `app/build/`, because a local hook blocks reads of build directories. The pass status comes from Gradle's exit codes.

## Needs real-device verification (Pixel 8 Pro)

1. Sleep alarm: set a HealthOS medication dose for 08:30 so it is the next alarm clock, plus a Clock-app alarm at 06:30. The morning nudge must not report `ASLEEP` until 08:30. Limitation: `AlarmManager.nextAlarmClock` exposes only the single next alarm. When HealthOS's own alarm is next, the resolver falls back to the stored phone estimate or the account schedule instead of reading the user's later wake alarm.
2. Time zone: change the time zone in Settings and confirm that coach nudges fire again with no `ALREADY_SENT` or `DAILY_LIMIT` carried over from the future.
3. Demo clock script: 06:45, then 14:00, then 22:20, then back to real time. After the rollback, the coach must be able to send again on the same day.
4. Share from Google Photos and rotate the phone while the copy is running. The image must still arrive in the destination dialog, and the preview must show a small top inset with a centred crop.
5. App Shortcuts: open "Đo nhịp tim", then "An toàn & SOS", then press Back. It must return straight to Home, not to PPG.
6. Breathing haptics on Android 14 or later: turn off Settings > Sound & vibration > Vibration & haptics > Touch feedback. Breathing cues must still vibrate, because they use media usage, and the Media vibration slider should control them. Start a breathing session, trigger SOS (fall detection or countdown), then close the breathing sheet. The SOS vibration must keep going.
7. Account switch: as user A, turn off the three Smart Coach switches (phone sleep, coach notifications, calendar signals). After signing in as user B, all three must be back on, which is the default.

## Doc changes needed in `docs/demo-script.md` (for the docs owner)

- Smart Coach clock-change demo: both a manual time change and a time-zone change now reset coach send history that lies in the future. After rolling the clock back on the same day, nudges that were already sent can fire again, so you no longer need to clear app data between demo runs.
- Sleep window: HealthOS's own medication alarms are never treated as the wake-up alarm. Note the single-next-alarm limitation from item 1 above.
- Share to HealthOS: rotating during a share is safe. Rejected shares log `ShareTarget: Rejected incoming share: <REASON>` in Logcat, which is useful when a share silently fails during a demo.
- App Shortcuts: Back from a shortcut screen always returns to Home.
- Breathing exercise: haptics follow the Media vibration setting on Android 13 and later, not Touch feedback, and they never cut off an SOS vibration.
- Account switch: the Smart Coach privacy switches reset to their defaults (all on) for a newly signed-in account.
- Pixel 8 checklist: add items 1 to 7 above.

## Unresolved questions

- For the sleep alarm, the fallback is simply to ignore HealthOS's own alarm. Reading past it to the user's next real alarm is not possible through the public `AlarmManager` API. Is this limitation acceptable for the demo?
