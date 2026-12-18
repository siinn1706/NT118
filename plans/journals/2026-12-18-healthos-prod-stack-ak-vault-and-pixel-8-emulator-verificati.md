---
title: "HealthOS prod stack, ak-vault, and Pixel 8 emulator verification"
date: 2026-12-18
summary: "Verified live prod stack + Cloudflare tunnel, regenerated signed-in Baseline Profiles, fixed R8 ML Kit ComponentRegistrar keep rule, ran live Pixel 8 E2E smoke, and closed Phase 10 (10/10)."
---

# HealthOS prod stack, ak-vault, and Pixel 8 emulator verification

## What happened

Completed end-to-end production stack verification, secret onboarding, documentation cleanup, fresh signed-in Baseline Profile generation, and live R8 `app-benchmark.apk` smoke testing on the `Pixel_8` (Android 15 / API 35) emulator against the live named Cloudflare Tunnel (`https://api.healthos.io.vn` / `https://healthos.io.vn`), followed by clean teardown of all started daemons and containers.

### Key changes & fixes discovered during live verification
- **Secrets & Prod Stack (`server/`)**: Configured project secret store to `ak-vault` (`114` refs imported/stored, zero plaintext secrets printed or committed). Rendered `APP_ENV=production` env files via `node infra/scripts/render-env.mjs --target prod` (`--check` exit 0) with the real debug keystore SHA-256. Brought up all 9 services under `docker-compose.prod.yml` layered with `docker-compose.prod.no-ai.yml` (fallback required because `fetch-yolo.sh` hit an external Google Drive quota/HTML block). Fixed two prod WeasyPrint/Celery issues in `server/`: pinned `pydyf==0.11.0` in `server/backend/requirements.txt` (`pydyf>=0.12` breaks `weasyprint==62.3`) and switched `_build_snapshot_async` in `server/backend/app/tasks/report_pdf.py` to a per-call `NullPool` engine for prefork Celery `asyncio.run` safety. Seeded `demo@healthos.io.vn` with 30 days of health metrics and an active Emergency Card token, and verified HTTPS endpoints over Cloudflare Tunnel (`11bc8052-74ca-4172-b95c-f41924310166`).
- **Signed-in Baseline Profile (`baselineprofile/`, `app/src/main/generated/baselineProfiles/`)**: Fixed `StaleObjectException` in `baselineprofile/src/main/java/vn/uit/healthos/baselineprofile/HealthOsJourney.kt` (re-querying `mainScrollable()` and retrying stale UIAutomator nodes across Compose recompositions). Ran `.\gradlew :app:generateBaselineProfile -PHEALTHOS_BASE_URL=https://api.healthos.io.vn/` against a pre-authenticated `Pixel_8` API 35 session: regenerated `baseline-prof.txt` and `startup-prof.txt` (`27,045` rules, down from `37,064`; `0` `DesignGalleryScreen` rules removed; `210` `feature/coach`, `47` `feature/healthconnect`, `8` `feature/meds/ocr`, `142` `feature/meds`, `220` `feature/safety` rules added).
- **R8 Full-Mode ML Kit Bug Caught & Fixed (`app/proguard-rules.pro`)**: Live testing of R8 minified `app-benchmark.apk` caught `ComponentDiscovery` `NoSuchMethodException` on `CommonComponentRegistrar.<init>()`, `VisionCommonRegistrar.<init>()`, and `TextRegistrar.<init>()` under R8 full mode. Added `-keepclassmembers class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }` in `app/proguard-rules.pro` and rebuilt `:app:assembleBenchmark` (`0` `ComponentDiscovery` errors, `0` `vn.uit.healthos.feature.dev.*` symbols in `mapping.txt`, `HealthIngestResultDto` and `ParsedMedLabel` preserved, `assets/dexopt/baseline.prof` embedded).
- **Live R8 E2E Smoke (`Pixel_8` API 35 over `https://api.healthos.io.vn/`)**:
  - Sign-in as `demo@healthos.io.vn`, Home `VitalOrb` + 30-day seeded metrics + Smart Coach card + `+250 ml` hydration (`0 -> 250 / 2300 ml`, Coach live recompute).
  - Confused-Deputy guard (`file:///etc/hosts` rejected with `UNSUPPORTED_SCHEME`) + MediaStore `ACTION_SEND` into `ShareTargetActivity` 3-option `GlassDialog` -> offline bundled ML Kit Pill OCR auto-filled `PARACETAMOL`, `500mg`, `sau an`, and `08:00`/`20:00` in `MedPlanFormScreen`.
  - Static App Shortcuts (`shortcut_meal_snap`, `shortcut_ppg`, `shortcut_safety`) + `WidgetIntents` deep links (`PPG`, `SAFETY` without auto-starting 5s SOS countdown, `BREATHING` toggling `4–7–8` <-> `4–4–4–4`).
  - Clinical PDF export: online WeasyPrint server PDF (`20 KB`) and offline Airplane Mode `LocalClinicalPdfRenderer` fallback (`61 KB`), with `0` unhandled `FATAL EXCEPTION` in `vn.uit.healthos`.
- **Docs & Plan Closure**: Updated `docs/ppg-validation.md`, `docs/demo-script.md`, and `docs/backend-tunnel.md` (removed non-existent `--validate-prod`, kept `docs/ppg-validation.csv` untouched header-only). Reconciled `phase-10-verification-baseline-and-docs.md` and `plan.md` to `10/10` completed.

## Decision

- Per the user's 2026-12-18 scope decision, manual 20-pair fingertip SpO2 pulse-oximeter data collection is descoped for the defense; deterministic DSP verification remains anchored in `PpgSignalProcessorTest` (10 unit tests) and `docs/ppg-validation.csv` remains header-only with zero fabricated readings.
- Physical-hardware-only checks (RF NFC tag write, fingertip camera/flash PPG, carrier SIM SMS) are documented explicitly as physical-device caveats alongside the emulator-verified live flows.

## Teardown & Next steps

- Deleted temporary `demo_creds.json`, shut down `Pixel_8` emulator (`adb emu kill`), terminated `cloudflared` (PID `52400`), and stopped all production Compose containers cleanly while preserving Docker volumes/images for quick pre-defense startup.
- Review `git status` / `git diff` and commit when ready (no `git commit` or `git push` was run automatically).

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
