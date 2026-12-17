# HealthOS Mobile — Live Demo Script (8–10 minutes)

Device: **Pixel 8** (with active SIM for SMS) connected to the laptop HealthOS backend over a named Cloudflare tunnel. Backup phone on stage to receive live SMS and email alerts.

Before rehearsal, note what is not ready yet: the named tunnel is not set up (see [backend-tunnel.md](./backend-tunnel.md)), SMTP credentials and the AI proxy key are still empty, so the SOS email and AI doctor replies cannot run for real yet. A meal photo snap through the AI worker has not been run on the Pixel 8, and no live SOS send, fall drop test or PPG oximeter session has been done on it either. The steps below describe the intended demo; confirm each one at the rehearsal.

## 1. Vital Orb Home, Live Steps & Climate Coach (~1.5 min)

1. Unlock app (show **Biometric App Lock** prompt when returning from background).
2. Point out the **Vital Orb** hero score and breathing animation, steps counter, calorie target (computed via Mifflin–St Jeor TDEE during onboarding), hydration quick-add (`+250 ml`), the **Smart Coach** card, top 3 exercise suggestions, and 7-day trend chart.
3. Show the **Climate Coach** card (Open-Meteo live temp/UV/US AQI) adjusting the hydration target when apparent temperature ≥ 32 °C or showing outdoor exercise warnings.

## 2. Meals Snap — Vietnamese Dish Recognition (~1.5 min)

1. Open **Bữa ăn → Chụp món ăn**, snap a real meal photo (or pick a prepared dish photo from gallery).
2. Show the blurred-photo progress overlay polling the HealthOS AI worker (`POST /v1/meals/analyze-photo` → backoff poll).
3. On the result screen, select a portion option, adjust or add an ingredient from the bilingual catalog, and save → calorie ring and today's list update immediately.

## 3. Context-Aware AI Doctor Chat (~1.5 min)

1. Open **Bác sĩ AI**. Tap a context chip (e.g., *"Hôm nay tôi ăn gì?"*) to show token-by-token SSE streaming grounded in the user's own HealthOS data.
2. Hold the microphone button and ask a follow-up question in Vietnamese (live partial transcription), then release to send it (drag away before releasing to cancel). Tap the speaker icon to hear Vietnamese TTS and *"Tạo nhắc nhở"* to create a prefilled reminder.
3. Tap the paperclip (**Đính kèm ảnh**), attach a prepared photo (e.g. a medicine label, up to 3 per message) and ask about it → a thumbnail appears above the input before sending, and the reply describes the photo. If the backend runs with `AI_VISION_ENABLED=false`, the image is not sent to the model, which is told to say it cannot view the photo and answer from the text.
4. Type an emergency phrase (*"đau ngực dữ dội, khó thở"*) → server short-circuits immediately and the red banner (**Gọi 115** + **Mở SOS**) appears.

## 4. Medications & Exact Lock-Screen Alarms (~1 min)

1. Open **Thuốc**, show today's dose timeline, adherence % per plan, and refill warnings.
2. Trigger a pre-scheduled dose alarm (scheduled 2 minutes ahead before going on stage) with the screen off → show the high-priority notification with **Đã uống / Bỏ qua / Hoãn 10 phút**.

## 5. Safety Net — Fall Detection, SOS & Emergency QR (~2 min)

1. Open **Tôi → An toàn**, enable **Chế độ thử nghiệm (demo)** and fall detection. (Shortcut from Home: long-press the red SOS pill to open the SOS confirm platter; a plain tap opens the An toàn screen.) Under **Thẻ y tế khẩn cấp**, tap **Tạo mã QR**: if the emergency profile is missing fields, a dialog lists them first, with **Bổ sung hồ sơ** and **Vẫn tạo mã**. Then turn on **Hiện thẻ trên màn hình khoá** (off by default) so step 4 works without unlocking.
2. Lock the screen and gently drop the Pixel onto a cushion → full-screen **30 s SOS countdown** wakes the screen with alarm + vibration. Demonstrate **"Tôi ổn — Hủy"** first.
3. Tap **Gửi SOS khẩn cấp** (5 s countdown) and let it expire → show the per-contact dispatch report and show the backup phone receiving the Vietnamese multipart SMS with the live Google Maps GPS link and public Emergency Card link (`<app>/e/{token}`), plus the SOS email in the inbox.
4. From the lock screen, pull down Quick Settings and tap the **Thẻ y tế khẩn** tile (with the lock-screen switch off, the phone asks to unlock first) → scan the ZXing QR code with the second phone to open the public Emergency Health Card.

## 6. Camera Heart Rate (PPG) (~1.5 min)

1. Open **Tôi → Đo nhịp tim** while wearing the reference fingertip pulse oximeter on the other hand.
2. Place fingertip gently over the rear main camera + flash → show the live PPG waveform on Canvas, signal quality indicator, and 20 s measurement completing within ±5 BPM of the pulse oximeter.
3. Tap **Lưu vào HealthOS** and explain the validation protocol (`docs/ppg-validation.md` + `tools/ppg_validation.py`). The 20-reading Bland–Altman results are still pending: they will be filled in after the oximeter session. Until then, do not present any MAE or Bland–Altman figure as available.

## 7. Offline Resilience (~1 min)

1. Turn on **Airplane Mode**.
2. Show **Tổng quan** still rendering from Room cache with the offline timestamp banner.
3. Log a manual meal (**Bữa ăn → Nhập thủ công**) → appears immediately under *Đang chờ đồng bộ*. Mark a medication dose **Đã uống** → updates immediately.
4. Disable Airplane Mode → `OutboxWorker` drains automatically and the backend records appear on refresh.

## 8. Smart Coach (~1.5 min)

Add the **Smart Coach** widget (4x2) to the home screen first. Allow calendar access in **Tôi → Cài đặt → Smart Coach**, and put a "Học Mạng máy tính" event at 07:30 in the calendar. Change the phone clock between steps; the widget and the Home card change moment within a second.

1. 06:45, no breakfast logged → *PRE_EVENT_FUEL* ("ăn nhẹ trước giờ học"). The backend log has the moment and numbers only, never the event title.
2. 14:00, last drink at 11:30 → *HYDRATION_GAP* with a **+250 ml** button and one notification. Tap the button on the widget: the water ring grows and the sentence changes within 2 seconds.
3. Airplane Mode on, tap **+250 ml** again → the sentence still changes (phone-written text); network back on → it upgrades to the model-written one within a minute.
4. 18:10 with no dinner logged → *MEAL_DINNER*; 22:20 (bedtime 23:00) → *BEDTIME_WINDDOWN*.
5. Turn on the app lock → the widget hides the numbers and the lock-screen notification is generic; unlock the app and the card shows everything.

---

## Feature Comparison vs ZenBuddy

| Capability | ZenBuddy (reference) | HealthOS Mobile (NT118) |
|---|---|---|
| Activity & Steps | Step counter | Live `TYPE_STEP_COUNTER` foreground service (reboot & midnight safe) + deduped backend ingest |
| Food Scan | Meal photo calorie estimate | CameraX snap + HealthOS AI worker + Vietnamese portion options + bilingual ingredient search + offline manual entry |
| AI Health Assistant | Generic chat | Context-aware SSE streaming AI Doctor grounded in user records & medical RAG + hold-to-talk Vietnamese voice I/O + photo questions + emergency short-circuit |
| Medication Reminders | Basic notifications | `AlarmManager.setAlarmClock` exact alarms surviving reboot + lock-screen Taken/Skip/Snooze 10m + offline sync + adherence breakdown |
| Exercise & Profile/TDEE | Static tips + BMI | Mifflin–St Jeor TDEE breakdown + backend exercise suggestions + weight goal sync |
| Weather | Basic weather display | Open-Meteo Climate Coach (heat +500 ml hydration adjustment, US AQI > 150 & UV ≥ 8 outdoor warnings) |
| **Signature: Safety Net** | — | 50 Hz accelerometer 3-stage fall detection, lock-screen SOS countdown, GPS + UCS-2 SMS + SOS email, opt-in lock-screen QR tile & Glance widget |
| **Signature: Camera Heart Rate** | — | Rear-camera PPG (Butterworth 0.7–3.5 Hz, SQI rejection, live waveform); validation against a pulse oximeter is pending |

## Venue Fallback Plan

1. If venue Wi-Fi blocks Cloudflare tunnel traffic: tether laptop to phone mobile hotspot.
2. If cellular/internet fails completely: play pre-recorded screen captures of each signature feature and run offline steps/PPG/fall-detection locally on the Pixel 8. These recordings do not exist yet and must be made before the demo.
