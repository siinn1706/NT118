# HealthOS Mobile — Live Defense Demo Script (10–12 minutes)

**Stage hardware:** **Pixel 8** (active SIM for SMS, NFC enabled, signed release/benchmark APK pointing at the named Cloudflare tunnel) connected to the laptop running the HealthOS production Docker stack (`docker-compose.prod.yml`). **Backup phone** on stage to receive live SMS/email alerts and scan the Emergency QR / NFC tag. **Props:** writable NTAG215/216 NFC sticker, medicine box/blister pack (e.g., Paracetamol 500 mg), a soft cushion for the fall drop test, and an optional fingertip pulse oximeter.

> **Honest pre-rehearsal note:** Confirm the pre-defense checklist below before going on stage. Per the 2026-12-18 scope decision, the manual 20-pair physical fingertip SpO2 oximeter session is **descoped/optional** for defense — PPG DSP behavior is verified deterministically via [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt) ([ppg-validation.md](./ppg-validation.md)), so do **not** claim clinical oximeter MAE or Bland–Altman numbers on stage. `baseline-prof.txt` and `startup-prof.txt` are generated via `.\gradlew :app:generateBaselineProfile` on API 35 `Pixel_8`, and backup screen recordings should be ready on disk.

---

## Pre-Defense Checklist (15–30 minutes before going on stage)

### Production Backend & Named Tunnel (Validation Session 1 — strict `docker-compose.prod.yml`)

- [ ] **Render & validate `server/infra/env/.env.master` for production** (see [backend-tunnel.md](./backend-tunnel.md)):
  - `APP_ENV=production`, `NODE_ENV=production`, `NEXT_PUBLIC_APP_ENV=prod`, `DEBUG=false`, `DEV_BYPASS_ENABLED=false`, `LOG_FORMAT=json`.
  - Non-default MinIO credentials (`MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD`, `STORAGE_ACCESS_KEY` / `STORAGE_SECRET_KEY` — **never** `minioadmin`).
  - Strong non-default `POSTGRES_PASSWORD`, `REDIS_PASSWORD`, `SECRET_KEY` (≥ 32 chars), `BFF_SHARED_SECRET` (≥ 32 chars), valid 32-byte urlsafe base64 `FERNET_KEY`, `NEXTAUTH_SECRET`, `METRICS_TOKEN` (≥ 16 chars, `METRICS_ALLOW_LOCAL=false`), and `NOTIFICATION_INTERNAL_TOKEN` (≥ 16 chars).
  - Exact HTTPS origins (`APP_URL`, `NEXTAUTH_URL`, `NEXT_PUBLIC_APP_URL`, `ALLOWED_ORIGINS`, `BFF_TRUSTED_ORIGINS` — no `*` or `localhost`) and `NEXT_PUBLIC_WS_URL=wss://api.<your-domain>` (not deprecated `NEXT_PUBLIC_CORE_WS_URL`).
  - `APP_URL` is a public `https://` origin (Core refuses to start otherwise, because emergency QR/NFC links are built from it) and `TRUST_PROXY=1` for the frontend behind `cloudflared`.
  - Valid `SMTP_HOST` / `SMTP_USER` / `SMTP_PASSWORD` / `SMTP_FROM` and `AI_PROXY_API_KEY`, with `AI_PROXY_BASE_URL=http://host.docker.internal:20128/v1` when the LLM proxy runs on the laptop (never `localhost`, which is the `ai-worker` container itself).
  - Run from `server/`: `node infra/scripts/render-env.mjs --target prod` (automatically enforces production validation) and `node infra/scripts/render-env.mjs --target prod --check` (verifies generated files match `.env.master`) → both exit `0`.
- [ ] **Start production Compose stack** (never `docker-compose.dev.yml` over a public tunnel):
  - From `server/`: `docker compose --env-file infra/docker/.env.prod -f infra/docker/docker-compose.prod.yml up -d --build`
  - Confirm `postgres`, `redis`, `minio`, `core-be` (`127.0.0.1:8000`), `queue-worker`, `queue-beat`, `ai-worker`, `notification`, and `frontend` (`127.0.0.1:3000`) are healthy on `healthos_prod_net`.
- [ ] **Seeded production Postgres DB on `healthos_prod_net`:** confirm demo/admin account (`seed_admin.py`) and 30-day sample vitals/meals (optional `seed_health_data.py` on the demo laptop) are visible in the app.
- [ ] **Warm AI worker:** analyze one test meal photo through `POST /v1/meals/analyze-photo` so YOLO + CalorieCLIP models remain loaded in RAM (< 15 s response on stage).
- [ ] **Start named Cloudflare tunnel & verify security:**
  - `cloudflared tunnel run healthos-demo`
  - From the Pixel 8 browser: `https://api.<your-domain>/health` returns `{"status":"ok"}`, `https://app.<your-domain>/e/<active-token>` renders the Emergency Health Card, and `https://api.<your-domain>/metrics` returns `404` without `X-Metrics-Token`.
- [ ] **Realtime chat is live:** the WebSocket ticket check **fails closed** when Redis is unreachable (close `1013`, `AUTH_UNAVAILABLE`), so confirm `redis` is healthy and a chat message arrives live on the Pixel 8 before going on stage (details in [backend-tunnel.md](./backend-tunnel.md)).

### Pixel 8 Device Prep & Pre-Defense Artifacts

- [ ] **Verify Baseline & Startup Profiles (API 35 `Pixel_8`):** confirm `baseline-prof.txt` and `startup-prof.txt` are generated via `.\gradlew :app:generateBaselineProfile` on API 35 `Pixel_8` so `baseline-prof.txt` covers `feature/coach`, `feature/healthconnect`, and `feature/meds/ocr` with zero `feature/dev` rules before building the final defense APK.
- [ ] **Camera PPG verification (20-pair physical SpO2 clip session descoped/optional as of 2026-12-18):** Phase 3 `Y+U+V` BT.601 Red-channel reconstruction, `-G`/`Y` saturation fallback, Butterworth 0.7–3.5 Hz bandpass, and SQI/chroma finger gating are verified deterministically via [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt) (see [ppg-validation.md](./ppg-validation.md)). Rehearse the live camera PPG demo on the Pixel 8 without claiming clinical oximeter MAE/Bland–Altman numbers; [ppg-validation.csv](./ppg-validation.csv) remains intentionally header-only unless the optional future 20-pair benchmark is run later.
- [ ] **Stage setup on Pixel 8:** pin the **Smart Coach (4×2)** widget on Home, grant calendar access and add a `"Học Mạng máy tính"` event at `07:30` (the title must contain a class, exam, workout or meeting keyword such as *học*, *thi*, *gym*, *họp*: Smart Coach deliberately ignores events it classifies as `EventKind.OTHER`, so a generic title produces no *PRE_EVENT_FUEL* nudge), schedule one medication dose 3–4 minutes ahead, keep a dish photo in Google Photos, verify NFC is enabled, verify Health Connect permissions are ready, and turn on Biometric App Lock.
- [ ] **Backup video & network fallback:** record short screen captures of every signature flow on disk and test tethering the laptop to the phone's mobile hotspot.

### Final Real-Device Checks on the Pixel 8

Unit tests cover the logic below; these behaviours still need one pass on the physical phone before the defense.

- [ ] **Smart Coach clock & time zone:** run the demo clock script `06:45 → 14:00 → 22:20 → real time`; after rolling back on the same day the coach can send again (no `ALREADY_SENT` / `DAILY_LIMIT`). Changing the time zone in Settings behaves the same, so no app-data wipe is needed between rehearsals.
- [ ] **Wake alarm:** with a HealthOS dose at `08:30` and a Clock-app alarm at `06:30`, the morning nudge must not report `ASLEEP` until `08:30` — HealthOS never treats its own medication alarm as the wake-up alarm. Limitation: Android exposes only the single next alarm, so while the HealthOS alarm is next the coach falls back to the stored phone estimate or the account sleep schedule.
- [ ] **Share + rotation:** share from Google Photos and rotate the phone while the image is copying; it must still reach the destination dialog with a small top inset and a centred crop. A silently failed share shows `ShareTarget: Rejected incoming share: <REASON>` in Logcat.
- [ ] **App Shortcuts back stack:** *Đo nhịp tim*, then *An toàn & SOS*, then Back returns straight to Home.
- [ ] **Breathing haptics (Android 13+):** with *Touch feedback* off, breathing cues still vibrate and follow the *Media* vibration slider. Start a breathing session, trigger SOS, close the breathing sheet: the SOS vibration keeps going.
- [ ] **Account switch:** turn off the three Smart Coach switches (phone sleep, coach notifications, calendar signals) as user A; after signing in as user B all three are back on (default).
- [ ] **SOS dispatch:** on a dual-SIM phone with *Ask every time* plus a data-only eSIM, the SMS leaves on the voice SIM; with the data-only eSIM as SMS SIM, a `NO_SERVICE` report triggers one resend on the physical SIM (`SosController` "retrying once" in Logcat). Back or *Thu nhỏ* while sending lands on `MainActivity` with the banner and SMS + email still complete; with App Lock on, the read-only banner shows above the lock overlay.
- [ ] **Emergency card + shortcut:** open the emergency card, then launch an app shortcut — the card survives (`adb shell dumpsys activity activities`).
- [ ] **NFC writer:** a student or bank card shows *"không hỗ trợ NDEF"* (`techs=` in Logcat); pulling an NTAG215 away mid-write reports TagLost; the dialog cannot be dismissed while writing.
- [ ] **Camera PPG:** covering only the main lens turns the round preview evenly red with the torch lighting the finger from its edge; the finger-gate thresholds hold on real sensor data; the lens stops hunting (`CONTROL_AF_MODE_OFF` + `LENS_FOCUS_DISTANCE`); in a debug build `adb logcat -s PpgDiag:D` shows red settling at 80–200 with `redSaturated=false`, and the torch stays on if exposure turns `Manual`; the analyzer stays near 30 fps with Preview bound.
- [ ] **Pill OCR:** real eye-drop boxes and printed prescriptions give `MedLabelParser` usable line structure.

---

## Live Walkthrough (~11 minutes total)

### 1. App Shortcuts, Biometric Lock, Vital Orb Home & Climate Coach (~1.0 min)

1. From the Pixel 8 launcher, **long-press the HealthOS icon** to display the **3 static App Shortcuts**: *Chụp bữa ăn*, *Đo nhịp tim*, and *An toàn & SOS* (highlight that *An toàn & SOS* opens `SafetyScreen` safely — never auto-triggers a 5 s SOS countdown — and every shortcut respects **Biometric App Lock** on warm-start before navigating; Back from any shortcut screen returns straight to Home).
2. Tap **HealthOS** → unlock via **Biometric App Lock**.
3. Briefly tour **Tổng quan**: high-contrast **Vital Orb** score, live step counter, Mifflin–St Jeor TDEE calorie target, quick `+250 ml` hydration add (reconciled with backend daily totals), **Smart Coach** card, and **Climate Coach** card (Open-Meteo live temp/UV/US AQI with heat `+500 ml` hydration boost and outdoor warnings).

### 2. Confused-Deputy-Safe Share Target & Vietnamese Meals Snap (~1.5 min)

1. Open **Google Photos**, select a Vietnamese dish photo, and tap **Share → HealthOS** (`ShareTargetActivity` `noHistory="true"` → `MainActivity` `singleTask`). Explain briefly that `IncomingSharedImage` enforces `content://` only, rejects self-owned provider UIDs and `Os.fstat` UID matches (blocking Confused Deputy attacks while supporting Android 14–16 `pipe:`/`memfd:` streams), and validates magic bytes + 10 MiB limit. Rotating the phone mid-share is safe: the share extras are cleared only after the image copy finishes.
2. On the 3-way HealthOS Share Target dialog (*Phân tích dinh dưỡng bữa ăn* / *Quét nhãn thuốc tạo lịch uống* / *Đính kèm hỏi Bác sĩ AI*), pick **Phân tích dinh dưỡng bữa ăn**.
3. Show the blurred-photo progress overlay polling the warm AI worker (`POST /v1/meals/analyze-photo`), select a portion multiplier (macros and grams scale accurately), and save → today's calorie ring updates and the meal thumbnail streams through authenticated `/v1/meals/{id}/image` (no exposed `minio:9000` URLs).

### 3. Context-Aware AI Doctor Chat (~1.0 min)

1. Open **Bác sĩ AI** and tap a context chip (*"Hôm nay tôi ăn gì?"*) to show token-by-token SSE streaming grounded in the user's own HealthOS records.
2. **Hold the microphone** to ask a Vietnamese follow-up (`SpeechRecognizer` + `RecognitionService` query, live partial transcription), release to send, and tap the speaker icon for Vietnamese TTS (or *"Tạo nhắc nhở"* to prefill a reminder).
3. Send an emergency phrase (*"đau ngực dữ dội, khó thở"*) → server short-circuits immediately and displays the red **Gọi 115 + Mở SOS** banner.

### 4. Offline ML Kit Pill OCR & Exact Lock-Screen Medication Alarms (~1.25 min)

1. Open **Thuốc → Thêm mới** and tap **Quét vỏ thuốc / đơn thuốc**.
2. Point the CameraX viewfinder at a real medicine box/blister pack (or pick a prescription photo) → bundled **ML Kit Text Recognition** + pure-Kotlin `MedLabelParser` extracts drug name, strength, dosage form, dose times, and instructions **100% offline on-device in < 1 second**, deletes the temporary image immediately, and fills the form with the review banner (*"Đã điền từ nhãn thuốc — hãy kiểm tra lại trước khi lưu"*).
3. Save the plan; when the pre-scheduled dose alarm fires on the locked screen (`AlarmManager.setAlarmClock`, surviving reboot & timezone shifts), show the high-priority notification with **Đã uống / Bỏ qua / Hoãn 10 phút**.

### 5. Safety Net — Emergency NFC Card Writer, Lock-Screen QR, Fall SOS & Predictive Back (~2.0 min)

1. Open **Tôi → An toàn**, verify **Thẻ y tế khẩn cấp** QR is active, and turn on **Hiện thẻ trên màn hình khoá**.
2. Tap **Ghi vào thẻ NFC** and hold a writable NTAG215/216 sticker to the back of the Pixel 8 (`NfcAdapter.enableReaderMode` writes an NDEF URI record and leaves the tag writable for future QR rotation). Tap the **backup phone** to the sticker → it opens `https://app.<your-domain>/e/{token}` immediately. The writer intentionally never calls `makeReadOnly()`: after revoking the old QR token (web Emergency Card token manager) and minting a new card, tap **Ghi vào thẻ NFC** again to overwrite the same sticker, because a sticker still carrying a revoked token's link no longer opens the card.
3. Enable **Chế độ thử nghiệm (demo)** + fall detection, lock the screen, and gently drop the Pixel 8 onto the cushion → the **30 s full-screen SOS countdown** wakes the screen with alarm + vibration. Demonstrate **Predictive Back** (edge swipe) safely cancelling the countdown (no accidental background dispatch).
4. Tap **Gửi SOS khẩn cấp** (5 s countdown) and let it expire → show per-contact dispatch results, the persistent **Đang gửi cảnh báo SOS** banner if returning to `MainActivity`, and the **backup phone** receiving both the Vietnamese multipart SMS (with Google Maps GPS + Emergency Card link) and the SOS email.
5. Briefly pull down Quick Settings on the lock screen and tap **Thẻ y tế khẩn** to show the lock-screen ZXing QR card.

### 6. Camera Heart Rate (PPG) & VitalOrb Haptic Breathing (~1.5 min)

1. Open **Tôi → Đo nhịp tim** and place an index finger gently over the Pixel 8 rear main lens + LED flash (wearing a fingertip pulse oximeter on the opposite hand is optional — the 20-pair clinical oximeter comparison is descoped for defense).
2. Highlight the live Canvas waveform, **Phase 3 `Y+U+V` BT.601 Red-channel reconstruction** with `-G`/`Y` saturation fallback, Butterworth `0.7–3.5 Hz` bandpass, chroma/uniformity finger gating & SQI rejection (verified deterministically in [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt)), `keepScreenOn`, and 20 s measurement completing cleanly; tap **Lưu vào HealthOS** and state clearly that HealthOS makes **no clinical oximeter MAE/Bland–Altman or SpO2 claims** on stage (the optional future benchmark protocol is documented in [ppg-validation.md](./ppg-validation.md)).
3. Launch **VitalOrb Haptic Breathing** — either directly from the PPG result prompt when BPM ≥ 90 (*"Nhịp tim hơi nhanh — Thở chậm 1 phút rồi đo lại"*, **4-4-4-4** mode) or from the **Smart Coach** bedtime card (**4-7-8** mode). Demonstrate the synchronized `VitalOrb` expansion/contraction, API 31+ LRA haptic phase cues (`PRIMITIVE_SLOW_RISE` / `PRIMITIVE_LOW_TICK`), reduced-motion/mute toggle, and immediate haptic cancellation on close or screen lock. On Android 13+ the cues follow the *Media* vibration setting (not *Touch feedback*), and closing the sheet never cuts off an SOS vibration.

### 7. Selective 2-Way Health Connect Hub & One-Tap Clinical PDF Summary (~1.25 min)

1. Open **Tôi → Cài đặt → Liên kết Health Connect**: show per-account opt-in isolation (no cross-account leaks), 5 foreground permissions (`Sleep`, `Steps`, `Heart Rate` R/W, `Hydration` W), and tap **Đồng bộ ngay** → pulls external steps (`maxOf` with phone sensor, zero double-counting) and echo-filtered HR batches, while verifying the PPG HR and `+250 ml` hydration entries appear in the system Health Connect app.
2. Return to **Tôi → Xuất báo cáo sức khỏe (PDF)** → select **7 ngày** → **Xuất PDF**. Online Celery/WeasyPrint streams via `/v1/reports/export-pdf/{id}/file` within the **6-second** cap; open **Chia sẻ** (Android Sharesheet via UUID-scoped `FileProvider`) or **In / Lưu PDF** (`PrintManager`) to inspect the clean Vietnamese summary.

### 8. Smart Coach Widgets & Offline Resilience (~1.5 min)

1. Return to the launcher **Smart Coach (4×2)** widget and step the phone clock:
   - `06:45` (no breakfast) → *PRE_EVENT_FUEL* referencing the `07:30` class time (event title never leaves the phone).
   - `14:00` → *HYDRATION_GAP* with **+250 ml**: tap directly on the widget to watch the water total and nudge sentence update in `< 2 s` even from a cold process.
   - `22:20` (bedtime `23:00`) → *BEDTIME_WINDDOWN* with **Thở thư giãn 1 phút** launching `BreathingSheet` (and note App Lock redacts widget numbers and lock-screen notifications).
   - Then set the clock back to real time: a manual time or time-zone change clears send history that lies in the future, so the same nudges can fire again in the next rehearsal without clearing app data. Smart Coach privacy switches also reset to their defaults (all on) for a newly signed-in account.
2. Turn on **Airplane Mode** once to demonstrate true offline-first resilience:
   - **Tổng quan** renders from Room cache with offline banner; manual meal & dose logging save immediately under *Đang chờ đồng bộ*.
   - **Xuất báo cáo sức khỏe (PDF)** falls back in `< 0.5 s` to `LocalClinicalPdfRenderer` (on-device A4 PDF with Be Vietnam Pro font, no broken diacritics).
3. Disable **Airplane Mode** → `OutboxWorker` drains queued writes automatically and Smart Coach upgrades the local copy to model-written Vietnamese copy.

---

## Feature Comparison vs ZenBuddy

| Capability | ZenBuddy (reference) | HealthOS Mobile (NT118) |
|---|---|---|
| Activity & Steps | Step counter | Live `TYPE_STEP_COUNTER` foreground service (reboot, midnight & account-switch safe) + deduped backend ingest |
| Food Scan | Meal photo calorie estimate | CameraX snap + HealthOS AI worker + authenticated `/v1/meals/{id}/image` proxy + Vietnamese portion scaling + bilingual ingredient search + offline manual outbox |
| AI Health Assistant | Generic chat | Context-aware SSE streaming AI Doctor grounded in user records & medical RAG + hold-to-talk Vietnamese voice I/O (`RecognitionService`) + photo attachments + emergency short-circuit |
| Medication Reminders | Basic notifications | `AlarmManager.setAlarmClock` exact alarms surviving reboot/package-replace/timezone shifts + lock-screen Taken/Skip/Snooze 10 m + adherence breakdown + sign-out cleanup |
| **New: Offline Pill & Prescription OCR** | — | Bundled **ML Kit Text Recognition** (100% offline, `< 1 s`) + Vietnamese diacritic-folding `MedLabelParser` auto-filling `MedPlanFormScreen` with review banner & instant temp-file wipe |
| **New: 2-Way Health Connect Hub** | — | Foreground-only 5-permission hub with per-account opt-in, sensor-pure `maxOf` step merge, echo-filtered batched HR ingest (≤ 500/req), and PPG HR + hydration write-back |
| **New: Emergency NFC & Clinical PDF** | — | 1-tap NDEF URI writer for NTAG215/216 Emergency Cards (stays writable for QR rotation) + hybrid **6 s WeasyPrint / `< 0.5 s` offline A4 `PdfDocument`** with Share/Print & UUID PHI cleanup |
| **New: Smart Coach & VitalOrb Breathing** | — | Offline-first contextual nudge engine across Home, 4×2 Glance widgets & 4 notification channels (privacy-safe calendar) + 60 s **4-7-8 / 4-4-4-4** LRA haptic breathing on `VitalOrb` |
| **New: Android 15/16 OS Integration** | — | 3 App Shortcuts gated by Biometric App Lock, Confused-Deputy-safe `ShareTargetActivity` (`content://` + `Os.fstat` + magic-byte check) routing to Meals/OCR/AI Chat, and Predictive Back (`enableOnBackInvokedCallback`) |
| Exercise, TDEE & Weather | Static tips + basic weather | Mifflin–St Jeor TDEE breakdown + backend exercise suggestions + Open-Meteo Climate Coach (heat `+500 ml` hydration boost, US AQI > 150 & UV ≥ 8 warnings) |
| **Signature: Safety Net** | — | 50 Hz 3-stage fall detection, full-screen SOS countdown (`BackHandler`-safe) + persistent `DISPATCHING` banner, dual-SIM UCS-2 SMS + GPS + SOS email, opt-in lock-screen QR tile & Glance widget |
| **Signature: Camera Heart Rate (PPG)** | — | Rear-camera PPG (`Y+U+V` BT.601 Red-channel reconstruction with `-G`/`Y` saturation fallback, Butterworth 0.7–3.5 Hz, SQI/chroma gating, `keepScreenOn`); DSP verified via [PpgSignalProcessorTest.kt](../app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt), optional future 20-pair oximeter benchmark in [ppg-validation.md](./ppg-validation.md) |

## Venue Fallback Plan

1. **Venue Wi-Fi blocks Cloudflare Tunnel traffic:** tether the demo laptop to the phone's mobile hotspot (`core-be` and `frontend` intentionally bind `127.0.0.1` only so LAN spoofing is impossible; use `cloudflared` over hotspot or USB `adb reverse` on a debug build as last resort).
2. **Cellular/internet fails completely:** demonstrate all offline-native flows live on the Pixel 8 (Offline ML Kit Pill OCR, Camera PPG, VitalOrb Haptic Breathing, Fall Detection countdown, NFC tag write/read, LocalClinicalPdfRenderer `< 0.5 s` A4 PDF, Room cache & outbox), and play pre-recorded backup clips for the cloud-dependent AI Doctor / Meals Snap / SOS email steps.
