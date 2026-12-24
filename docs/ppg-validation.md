# Camera PPG Heart Rate Validation Protocol

## Objective

Verify the HealthOS Android rear-camera photoplethysmography (PPG) heart-rate pipeline after the Phase 3 `Y+U+V` Red-channel upgrade, and preserve a reproducible protocol for an optional future clinical comparison against a reference fingertip pulse oximeter (SpO2 clip).

- **Deterministic DSP verification (defense scope):** Unit-tested in [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt) (`Y+U+V` BT.601 Red-channel reconstruction, `-G`/`Y` saturation fallback, 0.7–3.5 Hz Butterworth bandpass, SQI/chroma finger gating, and segment continuity).
- **Optional future clinical benchmark target:** MAE ≤ 5.00 BPM at rest across 20 paired readings (descoped for the NT118 defense per the 2026-12-18 scope decision).
- **Clinical disclaimer:** This feature is for personal wellness tracking only and does not replace a certified medical device. HealthOS makes **no** clinical MAE/Bland–Altman, SpO2, or blood-pressure estimation claims from an RGB camera; any future fingertip pulse-oximeter benchmark is solely a reference heart-rate (PR / BPM) comparison.

## Phase 3 Signal-Processing Pipeline (What Is Verified)

The Phase 3 PPG upgrades (`PpgAnalyzer.kt`, `PpgSignalProcessor.kt`, `PpgScreen.kt`) implement:

1. **Camera Capture & Stability:** Rear main camera + LED torch (`hasFlashUnit()` checked), `keepScreenOn = true` throughout measurement (`ON_STOP` resets cleanly), target 30 FPS range `(30, 30)` when advertised by the camera device. Auto-exposure meters luminance and overexposes a pure red picture until red clips, so once the finger has covered the lens for 0.5 s `PpgExposureController` locks AE and AWB and steps exposure compensation until mean red is within `80–200`; if compensation runs out it switches to manual sensor exposure (when the camera supports it). Frames taken while exposure moves are excluded from the pulse window.
2. **`YUV_420_888` (`Y+U+V`) Red-Channel Reconstruction (`PpgChannels`):**
   - Reads all three planes (`Y`, `U`, `V`) in the center 50% ROI.
   - **Finger-presence gating:** requires simultaneous luminance, red-chroma, and spatial-uniformity checks (`meanY ∈ [45, 235]`, `meanV ≥ 155`, `meanU < 120`, `spatialStdDev(V) ≤ 32`) so warm tables or ambient light cannot trigger false readings.
   - **Channel extraction:** reconstructs true BT.601 Red $R = Y + 1.402\,(V - 128)$, eliminating phase cancellation between red and green hemoglobin absorption present in raw `V` (`Cr`). If any frame in the analysis window clips ($R > 248.0$), the entire window switches consistently to inverted Green $-G = -(Y - 0.344136\,(U - 128) - 0.714136\,(V - 128))$ (when $G \in [5, 248]$), or luminance $Y$ if green is clipped, preventing step discontinuities at the saturation threshold.
3. **DSP & SQI Gating (`PpgSignalProcessor`):** Contiguous finger-covered segment tracking (resets on lift or frame gap `> 750 ms`), 10 s sliding window (`minAnalysisSeconds = 6 s`), uniform resampling to `30 Hz`, 1 s moving-average detrending, 2nd-order Butterworth band-pass (`0.7–3.5 Hz`), 1.2 s transient trim, SQI rejection (`minSignalRms = 0.08`, `maxCrestFactor = 4.2`, autocorrelation `≥ 0.5` at the beat period, `IBI CV < 0.15`), and BPM (`40–200`) from the inter-beat intervals within 25% of the median. The peak refractory time is 60% of the autocorrelation period (at least `0.33 s`), so the dicrotic wave is not counted as a beat.
4. **Session (`PpgMeasurementSession`):** Good windows add up. The result is the median BPM after 20 s of good signal, or after at least 10 s when the 35 s measurement clock runs out, so a twitch costs only the seconds around it.

## Deterministic DSP Verification (`PpgSignalProcessorTest`)

Per the **2026-12-18 defense scope decision**, the manual 20-pair physical fingertip SpO2 pulse-oximeter session is descoped for the defense. Instead, the Phase 3 signal-processing pipeline is verified deterministically via the JUnit tests in [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt), [PpgViewModelTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgViewModelTest.kt) (session timing and twitches) and [PpgExposureControllerTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgExposureControllerTest.kt) (exposure control against a simulated camera). They do not replace a check on a real phone:

- **BT.601 `Y+U+V` Red-channel reconstruction:** `yuvReconstructedRedChannelExtractsAccurateBpm` verifies synthetic 75 BPM finger YUV frames (`R = Y + 1.402*(V - 128) <= 248`) yield `PpgQuality.GOOD` within `75 ± 2 BPM`.
- **`-G`/`Y` saturation fallback (`R > 248.0`):** `saturatedRedChannelFallsBackToGreenWithoutLosingPulse` verifies that clipped Red frames fall back consistently across the analysis window to inverted Green `-G` (or `Y` if Green clips) and recover `69 ± 2 BPM` with `PpgQuality.GOOD`.
- **Chroma & luminance finger gating:** `yuvFingerCheckRejectsWarmTabletopAndDarkLens` and `uncoveredLensReturnsNoFinger` verify warm tabletops, dark lenses (`meanY < 45`), overexposed bright light (`meanY > 235`), and high spatial variance return `PpgQuality.NO_FINGER`.
- **Butterworth 0.7–3.5 Hz bandpass, SQI rejection & segment continuity:** `synthetic72BpmSineWithNoiseAndDriftProducesAccurateBpm` (72 ± 2 BPM under baseline drift, jitter, and white noise), `flatSignalIsRejectedAsLowQuality`, `signalWithMotionSpikesIsRejected`, `liftingTheFingerDropsTheWindowAndRestartsTheSegment`, `frameGapRestartsTheSegment`, and `segmentLengthKeepsGrowingPastTheAnalysisWindow`.

## Optional Future Clinical Benchmark: 20-Pair SpO2 Clip Collection Procedure

> **Defense scope decision (2026-12-18):** The manual 20-pair physical fingertip SpO2 pulse-oximeter session is **descoped for the NT118 defense** and documented below strictly as an **optional future clinical benchmark**. [ppg-validation.csv](./ppg-validation.csv) is intentionally preserved header-only — never backfill or fabricate placeholder numbers.

If running the optional clinical benchmark in the future, collect all 20 pairs fresh on a physical device containing the Phase 3 `Y+U+V` upgrade:

1. **Participants & volume:** 2 subjects, 10 paired resting readings each (**20 total paired readings**).
2. **Rest baseline:** Each subject sits quietly at rest with forearms supported for at least 1 minute before trial 1, and avoids speaking or moving during capture.
3. **Simultaneous placement:**
   - Clip the reference **fingertip pulse oximeter (SpO2 clip)** onto the **left index finger** and wait until its pulse rate (`PR` in BPM) stabilizes.
   - Gently cover the **Pixel 8** rear main camera lens and LED flash with the **right index finger** — apply light, steady contact (pressing too hard blanches capillaries and degrades pulsatile SNR).
4. **Capture:** Run a full 20-second measurement in HealthOS (`Tôi → Đo nhịp tim`). Confirm the live waveform and signal quality indicator settle to `GOOD` (the screen stays awake automatically).
5. **Log exact readings:** Immediately append one row to [ppg-validation.csv](./ppg-validation.csv) matching the existing CSV header:

```csv
subject,trial,ppg_bpm,oximeter_bpm,notes
```

   Record the final HealthOS `ppg_bpm`, the concurrent stable `oximeter_bpm` shown on the SpO2 clip during the final 5 seconds of the trial, and any contact/lighting observations in `notes`.
6. **Cool-down interval:** Wait at least **30 seconds** between trials so the LED flash stays cool and finger temperature remains stable.

## Analysis & Plot Regeneration

After populating [ppg-validation.csv](./ppg-validation.csv) with the 20 real paired measurements, run the companion script from the repository root (`matplotlib` is required to write the PNG plot):

```bash
python tools/ppg_validation.py
```

[tools/ppg_validation.py](../tools/ppg_validation.py) reads `docs/ppg-validation.csv`, prints:

- Paired reading count (`n = 20`)
- **MAE** (BPM, target `≤ 5.00 BPM`)
- **RMSE** (BPM)
- **MAPE** (%)
- **Mean Bias** (`PPG - Oximeter`, BPM) and **SD**
- **95% Bland–Altman Limits of Agreement** (`Bias ± 1.96 × SD`, BPM)

and regenerates `docs/ppg-bland-altman.png` (150 DPI scatter of `(PPG - Oximeter)` vs `(PPG + Oximeter) / 2` with bias and `±1.96 SD` lines).

## Results

**Status (2026-12-18): DSP pipeline verified deterministically via `PpgSignalProcessorTest`; 20-pair physical SpO2 pulse-oximeter comparison descoped for defense (optional future clinical benchmark).**

- **Deterministic DSP unit verification:** Verified in [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt) (covering `Y+U+V` BT.601 Red-channel reconstruction, `-G`/`Y` saturation fallback, 0.7–3.5 Hz Butterworth bandpass, chroma/luminance finger gating, motion-spike/flat-signal SQI rejection, and segment resets).
- **Header-only CSV preserved:** [ppg-validation.csv](./ppg-validation.csv) intentionally remains header-only (`subject,trial,ppg_bpm,oximeter_bpm,notes`) with zero fabricated readings.
- **No Bland–Altman plot or clinical claims:** `docs/ppg-bland-altman.png` is intentionally not generated. Do **not** quote any clinical MAE, RMSE, MAPE, bias, or Bland–Altman figure in slides or on stage unless a real 20-pair physical pulse-oximeter session is collected and processed via `python tools/ppg_validation.py`.

| Metric | Optional Clinical Target | Defense Status (2026-12-18) |
|---|---|---|
| Deterministic DSP suite (`PpgSignalProcessorTest`) | All unit tests pass (`Y+U+V`, `-G`/`Y`, 0.7–3.5 Hz, SQI/chroma) | **Verified via unit tests** |
| Paired oximeter readings (`n`) | 20 (2 subjects × 10) | *Descoped for defense (optional future benchmark)* |
| MAE | ≤ 5.00 BPM | *Not claimed (header-only CSV)* |
| RMSE | — | *Not claimed* |
| MAPE | — | *Not claimed* |
| Mean Bias (`PPG − Oximeter`) ± SD | ≈ 0 BPM | *Not claimed* |
| 95% Bland–Altman LoA (`Bias ± 1.96 SD`) | — | *Not claimed* |
