# Android Phase 5 and 6 Implementation Report (Camera PPG, Medication OCR)

Both phases are implemented in full. `ak host gate -- .\gradlew.bat assembleDebug testDebugUnitTest lintDebug` finished with BUILD SUCCESSFUL. Nothing was committed, and the existing uncommitted Android changes in the working tree are untouched.

## Changed files

Phase 5 (Camera PPG):
- `app/src/main/java/vn/uit/healthos/feature/ppg/PpgSignalProcessor.kt`
  - The finger gate now uses the reconstructed BT.601 red and green channels, with three branches:
    - normal light (1a): Y 45–235, V ≥ 155, U ≤ 122, R−G ≥ 50, spread ≤ 26;
    - dim edge-lit finger (1b): Y 18–45, R ≥ 55, R−G ≥ 45, V ≥ 156, U ≤ 118, spread ≤ 24;
    - saturated torch (2): Y 180–242, R ≥ 245, R−G ≥ 28, U ≤ 118, V ≥ 142, spread ≤ 26.
  - Dropout hysteresis applies only when `samples.isNotEmpty()`. It allows at most 9 frames and at most 350 ms, and returns `lastValidSnapshot` while a dropout is bridged.
  - `maxFrameGapMs` is now 750.
  - The unused fields `minFingerY`, `maxFingerY`, `minFingerV` and `maxFingerU` were removed from `PpgConfig`.
- `app/src/main/java/vn/uit/healthos/feature/ppg/PpgViewModel.kt`
  - The session timing now lives in a pure `PpgMeasurementSession` class so it can be unit-tested without the repository.
  - `guideIdleStartMs` times out after 45 s with no finger and reports a placement error.
  - `measurementStartMs` starts at the first frame with a finger, has a 35 s limit, and is cleared whenever the processor reports NO_FINGER again.
  - The whole session is capped at 60 s.
- `app/src/main/java/vn/uit/healthos/feature/ppg/PpgScreen.kt`
  - The app now picks the back camera that has a flash, matched by camera id, and sets zoom to 1.0.
  - A small preview (320x240, COMPATIBLE mode) is bound together with ImageAnalysis. If the device cannot bind both, analysis runs alone.
  - AE_LOCK, AWB_LOCK, AF_MODE_OFF, `LENS_FOCUS_DISTANCE=0f` and `EXTENDED_SCENE_MODE_DISABLED` go in one `Camera2CameraControl.setCaptureRequestOptions` call. Each option is set only when `CameraCharacteristics` shows the camera supports it, and the extended scene mode also requires API 30+.
  - A 60 dp round preview sits in a card with a border: green when a finger is detected, error-red when not. The Pixel guidance text is next to it.
- `app/src/main/res/values/strings_ppg.xml`: reworded `ppg_signal_timeout` and added `ppg_no_finger_timeout`, `ppg_preview_hint` and `ppg_preview_content_description`.
- `app/src/main/res/values/strings.xml`: changed only `ppg_guide_step_2`, `ppg_guide_step_3` and `ppg_status_no_finger` (main lens, Pixel camera bar, 35 s).
- `app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt`
  - Kept the warm tabletop case.
  - Changed the dark pocket fixture to (15,128,128) and the glare fixture to (248,128,128), and added a room scene and a bright warm surface.
  - Updated `liftingTheFinger...` so the first 9 frames are bridged.
  - Added tests for the Pixel visor (Y=28, U=105, V=168) at 72 BPM and for the saturated `-G` path (Y=225, U=108, V=149) at 75 BPM.
  - Added dropout tests: 3 frames at 30 fps, 5 frames at 15 fps, a dropout longer than 350 ms (at most 9 frames), and no hysteresis before a segment exists.
- `app/src/test/java/vn/uit/healthos/feature/ppg/PpgViewModelTest.kt` (new): 18 s with no finger followed by 20 s of signal completes at about 38 s. Also covers the 45 s idle timeout, the 35 s measurement timeout, the clock reset when the finger is lifted, and the 60 s cap.

Phase 6 (medication OCR):
- `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelParser.kt`
  - An "Xh" with no minutes is ignored when it directly follows a duration cue (trước/sau ăn, cách, mỗi, trong, kéo dài, tác dụng, every, after, before, for, or a "4h -" range) or is followed by "/lần".
  - Date-time stamps are removed before clock times are matched.
  - Added interval parsing: cách/mỗi Nh, giờ or tiếng, every N hours, qNh. 24h gives 1 dose a day, 12h gives 2, 8h gives 3 (08:00/13:00/20:00) and 6h gives 4. Ranges produce no schedule.
  - Lines with an as-needed condition (khi sốt, khi đau, as needed, PRN) produce no frequency or interval schedule.
  - Added `drops` and `other` form keywords; drops are checked first.
  - Added demographic and print-stamp phrases to the admin noise list, and a filter for "Label: digits" lines.
  - Added a `LEADING_FORM_PREFIX` strip that maps the folded match back onto the accented text. Noise is judged on the line after an Rx header.
  - A merged "name strength – dosing" row now counts as a name candidate.
  - Instruction spans separated only by whitespace are merged into one phrase.
- `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelScanSheet.kt`: `busy` and `latestBusy by rememberUpdatedState(busy)` are now declared before `rememberBottomSheetState(confirmValueChange = { !latestBusy || it != Hidden })`. Also added `sheetGesturesEnabled = !busy` and `ModalBottomSheetProperties(shouldDismissOnBackPress = !busy)`. I checked these against the material3 1.5.0 sources, which is the version BOM 2026.11.01 resolves to.
- `app/src/main/java/vn/uit/healthos/feature/meds/MedPlanFormScreen.kt`: added a `"drops"` chip.
- `app/src/main/res/values/strings_meds.xml`: added `meds_form_drops` ("Thuốc nhỏ").
- `app/src/test/java/vn/uit/healthos/feature/meds/ocr/MedLabelParserTest.kt`: all existing cases are kept, plus 13 new regression tests covering every row of the phase test matrix and a few more patterns.

## Skipped items

No item was already fixed in the source, so nothing was skipped. I checked each finding against the current code first: the gate used raw Y/V thresholds, there was no hysteresis, `maxFrameGapMs` was 500, the session clock started on the first frame, there was no AF lock, the parser had no interval or drops support, and the sheet had no busy lock.

## Deviations, with reasons

- A bare "khoảng" is not treated as a duration cue; it counts only after another cue word, as in "kéo dài khoảng 12h". Reason: "uống khoảng 8h" means "at about 8 o'clock" and should stay a valid time.
- Intervals of 4 hours and ranges like "4–6h" produce no reminder times, because they cannot be mapped to the app's 1–4 daily slots without inventing a schedule. The instruction text is still kept.
- The view-model timing test drives `PpgMeasurementSession` directly, because `PpgRepository` is a concrete Hilt class and the project has no mocking library.

## Gradle results

- `testDebugUnitTest --tests "*Ppg*"` and `--tests "*MedLabel*"`: passed.
- `assembleDebug testDebugUnitTest lintDebug`: BUILD SUCCESSFUL. `TokenAuthenticatorTest` did not flake this time.
- I did not run `:app:assembleBenchmark` or `:app:assembleNonMinifiedRelease`; Phase 7 runs those.

## Needs real Pixel 8 verification

- Whether the round preview turns evenly red when only the main lens is covered and the torch lights the finger from its edge.
- Whether the 1b and 2 thresholds hold on real sensor statistics; the unit tests use synthetic values.
- Whether `CONTROL_AF_MODE_OFF` and `LENS_FOCUS_DISTANCE` actually stop lens hunting, and whether CameraX applies them on top of its own focus control.
- Whether the frame rate stays at about 30 fps with Preview and ImageAnalysis bound together.
- Whether OCR on real eye-drop boxes and printed prescriptions gives the parser the line structure the tests assume.

## Concerns

- Each finger-gate branch uses the analyzer's V standard deviation as its spatial spread, as the plan specified. The scalar fallback path still allows a spread of up to 32.
- Interval and as-needed detection only looks at individual lines, so a condition such as "khi sốt" on a different line from the interval does not cancel that interval's schedule.
