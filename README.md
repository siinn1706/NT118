# HealthOS Mobile

Native Android client (Kotlin, Jetpack Compose, Material 3 — `minSdk 29`, `targetSdk 36`, `compileSdk 37`) for the HealthOS platform. NT118 course project.

## Highlights

### Core Health & Safety Workflows

- **Vital Orb Home, Live Steps & Climate Coach** — Mifflin–St Jeor TDEE onboarding, live `TYPE_STEP_COUNTER` foreground tracking (reboot, midnight, and account-switch safe) with deduplicated backend ingest, hydration quick-add (`+250 ml`) reconciled cleanly against server daily totals, Open-Meteo Climate Coach (heat hydration adjustments, UV & US AQI outdoor warnings), 7-day trend charts, and Glance home-screen widgets (Vital Score, Steps, Hydration, Calories, Next Dose, Ask AI, Emergency Card, Smart Coach).
- **Meals Snap & Offline Logging** — CameraX capture and gallery import backed by the HealthOS AI worker (`POST /v1/meals/analyze-photo`), Vietnamese portion scaling, bilingual ingredient search, authenticated meal photo streaming via `/v1/meals/{id}/image`, and offline manual logging through the Room outbox.
- **Context-Aware AI Doctor Chat** — Token-by-token SSE streaming grounded in user records, hold-to-talk Vietnamese speech input (`SpeechRecognizer` with `<queries>` for `RecognitionService`) and locale-matched TTS, up to 3 image attachments per message, quick reminder creation, and instant emergency red-flag short-circuiting.
- **Medications & Exact Alarms** — `AlarmManager.setAlarmClock` exact alarms (using `USE_EXACT_ALARM` for direct demo APK distribution alongside `SCHEDULE_EXACT_ALARM` on API ≤ 32) that survive reboot, package replacement, and time/timezone changes via `BootReceiver` and `RescheduleWorker`; lock-screen Taken / Skip / Snooze 10 m actions; adherence metrics; and full alarm/notification cancellation on sign-out or session expiry.
- **Safety Net** — 50 Hz accelerometer 3-stage fall detection, full-screen SOS countdown (`SosCountdownActivity` auto-opened on `COUNTDOWN` with Back-gesture cancellation; persistent top banner in `MainActivity` on `DISPATCHING`), dual-SIM-safe multipart Vietnamese SMS with GPS + Emergency Card link, SOS email dispatch, and opt-in lock-screen Emergency Health Card QR (`EmergencyCardActivity` + Quick Settings tile).
- **Camera Heart Rate (PPG)** — Rear-camera + torch photoplethysmography using `YUV_420_888` (`Y+U+V`) BT.601 Red-channel reconstruction (window-consistent saturation fallback to `-G` / `Y`), chroma and spatial-uniformity finger-presence gating, closed-loop exposure control that keeps red unclipped, 2nd-order Butterworth bandpass (`0.7–3.5 Hz`), SQI rejection, `keepScreenOn` during measurement, and isolated PPG DataStore persistence. See [docs/ppg-validation.md](docs/ppg-validation.md).

### Five Native Mobile Upgrades

1. **Offline Pill & Prescription OCR (ML Kit Bundled)** — Powered by bundled `com.google.mlkit:text-recognition:16.0.1` (`feature/meds/ocr`), accessible directly from `MedPlanFormScreen` via CameraX or gallery with EXIF-upright 1600 px decoding. Pure-Kotlin `MedLabelParser` folds Vietnamese diacritics to extract drug name, strength, dosage form, dose times, and instructions 100% offline, deletes temporary captures in `finally`, and always prompts user review before creating exact alarms.
2. **Selective 2-Way Health Connect Hub** — Foreground-only `androidx.health.connect` hub (`feature/healthconnect`) managed from a compact Settings card across 5 permissions (`READ_SLEEP`, `READ_STEPS`, `READ_HEART_RATE`, `WRITE_HEART_RATE`, `WRITE_HYDRATION`). Enforces per-account opt-in (`healthConnectLinkedUserId` + `linkedAtMs`), keeps `DailyStepEntity` pure sensor data merged via `maxOf(sensor, HC)` to prevent double-counting, filters echo records (`dataOrigin != packageName`), batches up to 500 HR samples with 16-hex SHA `external_id`s, and writes PPG heart rate and logged hydration back to Health Connect.
3. **Emergency NFC Card Writer & One-Tap Clinical Summary PDF** —
   - **NFC Card Writer** (`feature/safety/card/NfcTagWriter.kt`): Writes the active, unexpired Emergency Health Card URL as an NDEF URI record to `Ndef` or blank `NdefFormatable` tags (e.g., NTAG215/216) using lifecycle-safe `NfcAdapter.enableReaderMode` on `SafetyScreen`, keeping tags writable for future QR rotation.
   - **Hybrid Clinical Summary PDF** (`feature/profile/report`): One-tap 7-day or 30-day summary from `MeScreen` with Android Sharesheet (`FileProvider`) and system Print/Save (`PrintManager`). Prioritizes backend Celery/WeasyPrint export (`GET /v1/reports/export-pdf/{id}/file`) with a strict **6-second** poll cap before falling back in `< 0.5 s` to `LocalClinicalPdfRenderer` (on-device A4 `PdfDocument` rendered with embedded Be Vietnam Pro fonts). Files live in random UUID subdirectories `cacheDir/reports/<uuid>/` and are explicitly revoked (`revokeUriPermission`) and purged on sign-out, account switch, and session expiry.
4. **VitalOrb Haptic Breathing** — 60-second guided breathing modal (`feature/coach/breathing`) supporting **4-7-8** (sleep wind-down) and **4-4-4-4** (heart-rate balance) modes, synced to `VitalOrb` breathing scale (`LocalReducedMotion`-aware) and API 31+ linear-resonant tactile primitives (`PRIMITIVE_SLOW_RISE` / `PRIMITIVE_LOW_TICK`, fallback one-shot on API 29–30, cancelled on `ON_STOP`). Launched naturally from Smart Coach (`SLEEP_HYGIENE`), the Smart Coach widget, and elevated PPG results (`>= 90 BPM`) without adding tabs.
5. **Android 15/16 OS Integration — App Shortcuts, Safe Share Target & Predictive Back** —
   - **Launcher App Shortcuts** (`res/xml/shortcuts.xml`): Three static shortcuts (*Chụp bữa ăn*, *Đo nhịp tim*, *An toàn & SOS* — safely opening `SafetyScreen`, never triggering a countdown), gated behind `LockGate.Open` on warm-start.
   - **Confused-Deputy-Safe Share Target** (`ShareTargetActivity` `noHistory="true"` → `MainActivity` `singleTask` + `core/ui/IncomingSharedImage.kt`): Accepts `ACTION_SEND` `image/*` from Photos/Zalo, enforces `content://` scheme, rejects self-owned provider UIDs and `Os.fstat(fd).st_uid == Process.myUid()` (preserving Android 14–16 `pipe:`/`memfd:` streams), validates JPEG/PNG/WEBP magic bytes and a 10 MiB limit, stages into a cleaned UUID cache file, and prompts post-unlock to route to Meal Snap, Pill OCR, or AI Doctor chat.
   - **Predictive Back**: Enables `android:enableOnBackInvokedCallback="true"` with coordinated `BackHandler` behavior across `SosCountdownActivity`, `AppLockOverlay`, `BreathingSheet`, glass modals, and `AppNavHost`.

### Security & Hardening

- **Authenticated Media & PDF Proxies**: Meals (`/v1/meals/{id}/image`), avatars (`/v1/users/{id}/avatar` with locked bucket/prefix regex validation), and PDF reports (`/v1/reports/export-pdf/{id}/file`) stream through Core API rather than exposing internal `minio:9000` presigned URLs. Android keeps `isChatAttachmentUrl()` strictly isolated from `isTrustedApiImageUrl()`.
- **Cross-Account Isolation & Session Safety**: User-scoped Redis `Idempotency-Key`, user-bound `TokenAuthenticator` (`SessionUserTag`), Tink keyset self-recovery in `DataModule`, non-trapping biometric App Lock, and registered `UserDataCleanup` hooks covering sign-out, account switch, and session expiry.
- **Production Tunnel Stack**: Public Cloudflare tunnels run directly against `server/infra/docker/docker-compose.prod.yml` (`APP_ENV=production`, `DEBUG=false`, `LOG_FORMAT=json`, loopback-only host bindings, `NOTIFICATION_INTERNAL_TOKEN`, closed `/metrics`). See [docs/backend-tunnel.md](docs/backend-tunnel.md).
- **R8 Release Safety**: `@kotlinx.serialization.Serializable` models and their `Companion` field are kept by `app/proguard-rules.pro`, and the library's consumer rules keep `serializer(...)`; debug-only `feature/dev` (`DesignGalleryScreen`) is isolated under `app/src/debug/java` with `DevGraphStub` attached to every non-debug variant (`release`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease`).

## Requirements

- Android Studio with JDK 21 (the bundled JBR works) and Android SDK platform 37.
- A running HealthOS backend. Its source lives in [server/](server/) (Core API, AI/queue/notification workers, Next.js web app, API contracts, and Docker infra); see [server/README.md](server/README.md) to run locally and [docs/backend-tunnel.md](docs/backend-tunnel.md) to expose the production stack to a physical phone over a named Cloudflare tunnel.

## Run

1. Copy `local.properties.example` to `local.properties` and set `HEALTHOS_BASE_URL`.
2. Build and install:

```powershell
.\gradlew :app:installDebug
```

## Release & Benchmark Builds

Keep the team keystore outside git, fill the four `RELEASE_*` entries in `local.properties` (see `local.properties.example`), then run:

```powershell
.\gradlew :app:assembleRelease
```

The signed APK is written under `app/build/outputs/apk/release/`. Without those entries the release APK is unsigned.

A release build fails unless `HEALTHOS_BASE_URL` is a valid `https://` URL (`verifyReleaseBaseUrl` in `app/build.gradle.kts`). Gradle takes it from `-PHEALTHOS_BASE_URL=...` when provided, otherwise from `local.properties`, then from the `HEALTHOS_BASE_URL` environment variable:

```powershell
.\gradlew :app:assembleRelease "-PHEALTHOS_BASE_URL=https://api.<your-domain>/"
```

To verify R8 full-mode shrinking (including `@Serializable` DTOs, ML Kit, and complete stripping of `feature/dev`) and the Baseline Profile build variant without a release keystore:

```powershell
.\gradlew :app:assembleBenchmark :app:assembleNonMinifiedRelease
```

To regenerate `app/src/main/generated/baselineProfiles/baseline-prof.txt` and `startup-prof.txt` on a connected physical device (e.g., Pixel 8):

```powershell
.\gradlew :app:generateBaselineProfile
```

## Checks & Tests

Android debug build, JVM unit tests, and Android Lint:

```powershell
.\gradlew assembleDebug testDebugUnitTest lintDebug
```

Backend and worker test suites (from `server/` in their respective Python environments):

- `server/backend`: `pytest` (including OpenAPI contract drift, auth/idempotency, proxy security, and coach filter suites)
- `server/services/ai-worker`: `pytest`
- `server/services/notification`: `pytest`

## Project Layout

- `app/src/main/java/vn/uit/healthos/core/designsystem` — Vital Bloom theme (colours, Be Vietnam Pro type, shapes, motion) and shared components (`VitalOrb` with WCAG AA Light/Dark contrast, `BentoCard`, `MetricTile`, buttons, state views).
- `core/designsystem/glass` — Liquid Glass layer built on [Kyant backdrop](https://github.com/Kyant0/AndroidLiquidGlass): `GlassRoot` paints the ambient backdrop, `Modifier.liquidGlass` draws frosted, refracting surfaces (Chrome for navigation, Material for cards, Control for buttons). Blur requires Android 12+ and refraction Android 13+; older devices and Reduced Transparency use an opaque fallback. Tab screens pad scroll content with `LocalBottomChromeInset`.
- `core/network` — Retrofit/OkHttp setup, user-tagged bearer auth with single-flight token refresh, `ApiImageLoader` (separate chat-attachment vs trusted API media policies), `ApiResult` error mapping, SSE client.
- `core/data` — encrypted session store (DataStore + Tink with keyset self-recovery), Room database, `SessionCleaner` / `UserDataCleanup`, offline outbox (`OutboxRepository` + `OutboxWorker`).
- `core/ui` — shared UI helpers and Confused-Deputy-safe incoming image validation (`IncomingSharedImage.kt`, `ShareTargetActivity.kt`).
- `navigation` — routes, floating bottom bar, and `AppNavHost`; each feature adds one `xxxGraph()` call.
- `feature/<name>` — modular feature packages (`auth`, `chat`, `climate`, `coach` + `coach/breathing`, `friends`, `healthconnect`, `home`, `hydration`, `leaderboard`, `meals`, `meds` + `meds/ocr`, `onboarding`, `ppg`, `profile` + `profile/report`, `safety` + `safety/card`, `steps`, `widget`). Debug-only `feature/dev` lives under `app/src/debug/java/...` with `app/src/release/java/.../DevGraphStub.kt` for all non-debug variants.
- `baselineprofile/` — Macrobenchmark / Baseline Profile generator (`HealthOsJourney.kt`).
- `server/` — HealthOS backend: FastAPI Core API (`backend`), AI/queue/notification workers (`services`), Next.js web app serving `/e/{token}` and BFF media streams (`frontend`), OpenAPI contracts (`contracts`), and Docker infra (`infra`).
- `tools/ppg_validation.py` — Bland–Altman analysis and plot script for camera PPG validation.

## Documentation

- [docs/backend-tunnel.md](docs/backend-tunnel.md) — Production Docker Compose (`APP_ENV=production`) and named Cloudflare tunnel setup.
- [docs/demo-script.md](docs/demo-script.md) — 10–12 minute live defense script, ZenBuddy comparison, and pre-defense checklist.
- [docs/ppg-validation.md](docs/ppg-validation.md) — 20-pair fingertip pulse oximeter validation protocol and Bland–Altman script instructions.
- [server/README.md](server/README.md) — Backend stack overview and local setup.
- [plans/](plans/) — Implementation plans and phase records.

## Smart Coach

One short sentence, chosen on the phone from today's data and the clock (meal times, a water gap, heat, an upcoming class or exam, bedtime), shown in four places: the **Smart Coach** home-screen widget (2x2, 4x2, 4x3), a one-line hint in the Steps, Hydration and Vital Score widgets when they are tall, the **Smart Coach** card on Home, and push reminders. The phone picks the moment and writes a Vietnamese sentence at once, offline; the backend (`POST /v1/coach/nudge`) later replaces the wording with a model-written one using bucketed material-facts deduplication to respect rate limits.

- **Privacy.** Calendar event titles never leave the phone; only the event type (class, exam, workout, meeting) and its start time are read. Widgets and notifications follow the app-lock rules: with the app lock on they show nothing private, and a signed-out account gets nothing.
- **Calendar.** Optional. Settings → Smart Coach → *Dùng lịch để gợi ý* asks for the calendar permission when you turn it on; the Home card also offers it once.
- **Sleep schedule.** Bedtime and wake time come from the phone first (Health Connect sleep sessions of the last 14 days plus the next alarm clock), then the account (`sleep_schedule` in `/v1/preferences/me`), then 23:00 and 06:30. Settings shows which one is in use and lets you set the account times.
- **Reminders.** One master switch in Settings → Smart Coach. Four Android channels (water, meals, bedtime, before an event) can be switched off individually from *Tuỳ chỉnh từng loại*, which opens the system notification settings. At most 4 a day, 90 minutes apart, clock-rollback safe, none while you sleep, none while the app is open, and each moment once per day.

## Adding an Offline Write

1. Implement `OutboxHandler` for a new type string, e.g. `meal.create`.
2. Bind it in the feature's Hilt module with `@Binds @IntoMap @StringKey("meal.create")`.
3. Call `OutboxRepository.enqueue("meal.create", payload, Payload.serializer())`.

The worker sends items oldest first once the device is online, keeps retryable failures, and drops items the server rejects.
