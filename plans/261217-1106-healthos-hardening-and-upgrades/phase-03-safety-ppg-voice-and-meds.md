---
phase: 3
title: "Safety Net, Camera PPG, AI Voice & Medication Alarms"
status: completed
priority: P1
effort: "2d"
dependencies: [2]
---

# Phase 3: Safety Net, Camera PPG, AI Voice & Medication Alarms

## Goal

Khóa toàn bộ lỗi vận hành phần cứng trên máy thật (Pixel 8, Android 14–16) cho 4 tính năng trọng điểm của buổi demo: Safety Net, Camera PPG, Bác sĩ AI giọng nói, và Báo thức thuốc.

## Thiết kế & Quyết định kỹ thuật

1. **Safety Net — An toàn Foreground Service, Khóa màn hình, BackHandler & Dual-SIM:**
   - `SosAlertService.kt:40-59,102-128` & `FallDetectionService.kt:65-80`: Đổi `startForegroundWithOptionalLocation` trả về `Boolean`, dùng `ServiceCompat.startForeground` 4 tham số trên API 29+ (để `withLocation = false` không kích hoạt loại `location` cả trên API 29–33), bắt cả `SecurityException` và `IllegalStateException` (`ForegroundServiceStartNotAllowedException`) ở nhánh fallback `baseType`; khi trả `false` gọi `stopSelf()` và trả `START_NOT_STICKY`.
   - `MainActivity.kt` & `SafetyBootReceiver.kt`:
     - Trong `MainActivity.onStart()` (khi đã đăng nhập và `fallDetectionEnabled == true`), gọi `FallDetectionService.start(this, withLocation = true)` để khôi phục quyền `location` sau mỗi lần khởi động lại máy hoặc khi OEM giết service.
     - Quan sát `sosController.event` ngay trong `MainActivity`: khi trạng thái là `COUNTDOWN` thì tự bật ngay `SosCountdownActivity.openIntent(this)` toàn màn hình (để người dùng luôn kịp bấm Hủy trong 5 giây); khi trạng thái đã chuyển sang `DISPATCHING` thì hiển thị banner khẩn cấp cố định trên đầu `MainActivity` (bấm vào để mở lại `SosCountdownActivity` xem chi tiết mà không khóa cứng điều hướng). <!-- Updated: Validation Session 1 - auto-open SosCountdownActivity on COUNTDOWN, top persistent banner on DISPATCHING -->
     - Trong `FallDetectionService.onStartCommand` & `SafetyBootReceiver`, kiểm tra `areNotificationsEnabled()` / `canUseFullScreenIntent()`; nếu cả hai đều bị tắt thì dừng theo dõi an toàn thay vì chạy trigger không thể hủy. **Inject `TokenStore` vào `SafetyBootReceiver` và thoát sớm khi `tokenStore.tokens.first() == null`** để không đánh thức `FallDetectionService` khi phiên đã hết hạn/đăng xuất `[RT#11]`.
   - `SosCountdownActivity.kt:127-205`: Bổ sung `BackHandler` (đang `COUNTDOWN` thì hủy SOS; đang `DISPATCHING` thì chặn vuốt Back đóng nhầm), thêm `semantics { heading() }` và `LiveRegionMode.Assertive` cho đồng hồ đếm ngược, và hiển thị biểu tượng cảnh báo đỏ/vàng khi `phase == DONE` mà `smsSentCount == 0 && emailDelivery != QUEUED`.
   - `EmergencyCardActivity.kt:83-134,239-242` & `EmergencyCardTileService.kt:66-84`: Phản chiếu cờ `showCardOnLockScreen` vào `SharedPreferences` đọc đồng bộ (cộng extra từ Quick Settings Tile) để gọi `setShowWhenLocked` / `setTurnScreenOn` **đồng bộ ngay trong `onCreate()`** (tránh WindowManager chặn khi cold start trên màn hình khóa). Khi máy đang mở khóa mà `appLockEnabled == true && !showWhenLocked`, đặt `FLAG_SECURE` và yêu cầu `AppLockManager.authenticate` (đổi sang `FragmentActivity`). Trước khi gọi `Intent.ACTION_DIAL` lúc màn hình đang khóa, gọi `keyguardManager.requestDismissKeyguard(...)`.
   - `SafetyPreferences.kt:71-84`: Tự ẩn `shareUrl` (`null`) khi `KEY_QR_EXPIRES_AT <= System.currentTimeMillis()` ngay cả khi offline.
   - `FallDetector.kt:79-101`: Yêu cầu tối thiểu `3` mẫu liên tiếp `< freeFallThresholdG`, reset nếu khoảng cách mẫu `> 250 ms` hoặc tổng thời gian rơi tự do `> 1500 ms`.
   - `SmsSender.kt:127-132`, `SosController.kt:198-200`, `HomeScreen.kt:227`: Fallback SIM hoạt động khi Dual-SIM ở chế độ *"Hỏi mỗi lần"* (`INVALID_SUBSCRIPTION_ID`); cập nhật lại notification #7002 trong `recordSmsPart` nếu notification vẫn đang hiển thị; đi qua `sosPermissions()` trước khi kích hoạt SOS bằng long-press trên `HomeScreen`.
2. **Camera PPG — Chống tắt màn hình & Tái tạo kênh Đỏ `Y+U+V`:**
   - `PpgScreen.kt:100-106,170-238,348-415` & `PpgViewModel.kt:70-108`: Gắn `DisposableEffect(state.phase == PpgPhase.MEASURING)` bật `LocalView.current.keepScreenOn = true`; reset phiên đo gọn khi vòng đời vào `ON_STOP`; kiểm tra `bound.cameraInfo.hasFlashUnit()` và báo lỗi rõ ràng nếu thiết bị không có đèn flash; chọn dải FPS `(30, 30)` chỉ khi có trong `CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES`; dời `CONTROL_AWB_LOCK = true` xuống khóa đồng thời cùng `CONTROL_AE_LOCK` sau `AE_SETTLE_MS`.
   - `PpgAnalyzer.kt:18-58` & `PpgSignalProcessor.kt:40-74`: Đọc cả 3 mặt phẳng `Y` (`planes[0]`), `U` (`planes[1]`), `V` (`planes[2]`) trong ROI trung tâm 50%; xác nhận có ngón tay bằng tổ hợp độ sáng và sắc đỏ ($Y \in [45, 235]$, $V \ge 155$, $U < 120$, `spatialStdDev <= 32`) để mặt bàn/phòng sáng ấm không kích hoạt giả; tính tín hiệu kênh Đỏ thực $R = Y + 1.402(V - 128)$ (fallback sang kênh `-G` hoặc `Y` nếu $R > 248$ bị bão hòa) nhằm loại bỏ triệt tiêu pha giữa $\Delta R$ và $\Delta G$.
   - `PpgRepository.kt:20-36` & `PpgViewModel.kt:133` `[RT#10]`: Đổi chữ ký tường minh thành `suspend fun saveHeartRate(bpm: Int, measuredAtMs: Long)` (ghi nhận `measuredAtMs` tại thời điểm vào `PpgPhase.RESULT`). **Không ghi đè vào `DashboardCacheEntity` / `updatedAtMs`** (tránh làm hỏng bộ lọc ngày `DashboardKpis.forDay()` và `CacheFirstLoader`); thay vào đó lưu bản ghi PPG gần nhất `(bpm, measuredAtMs)` vào DataStore chuyên biệt (xóa trong `UserDataCleanup`), gộp vào `TodayMetrics.compute()` / `HomeViewModel` / `WidgetAppStateWatcher`, gọi `widgetUpdater.update(WidgetKind.DASHBOARD_DEPENDENT)`, và thử `outboxFlusher.flush(OUTBOX_TYPE_METRIC_INGEST)` có giới hạn thời gian khi có mạng.
3. **Bác sĩ AI Giọng nói & Báo thức Thuốc (giữ `USE_EXACT_ALARM` cho APK demo trực tiếp):**
   - `AndroidManifest.xml:34-36`: Bổ sung `<intent><action android:name="android.speech.RecognitionService" /></intent>` vào `<queries>` để `SpeechRecognizer.isRecognitionAvailable()` trả `true` trên Android 11–16 (Pixel 8). Giữ `USE_EXACT_ALARM` + `SCHEDULE_EXACT_ALARM maxSdkVersion="32"` theo quyết định APK demo trực tiếp.
   - `VoiceOutput.kt`, `ChatScreen.kt`, `ChatViewModel.kt`: Gắn `UtteranceProgressListener` để giải phóng `speakingMessageId` khi đọc xong/lỗi; `speak()` trả `Boolean`; chọn ngôn ngữ TTS khớp `ChatLocale`; kiểm tra `val engine = tts ?: return@TextToSpeech` trong `OnInitListener`; dừng cả `voiceOutput` lẫn `voiceInput` tại `ON_STOP`. Trong `QuickReminderDialog`/`saveQuickReminder`, kiểm tra regex `HH:mm`, hiển thị lỗi ngay trong dialog, gọi `medsRepository.refreshAndReschedule()` khi tạo nhắc `"medicine"`, và chuẩn hóa URL ảnh đính kèm qua `resolveApiImageUrl`.
   - `MedsRepository.kt`, `DoseActionReceiver.kt`, `DoseAlarmReceiver.kt`, `BootReceiver.kt`, `MedsViewModel.kt`, `MedDetailScreen.kt`, `SessionCleaner.kt`, `AppNavHost.kt` `[RT#11]`:
     - Đổi thứ tự `SessionCleaner.clearUserData()` chạy cleanup (hoặc `preClear` hook) **trước** `userDataDao.clearAll()` để đọc `dose_cache` và hủy toàn bộ `DoseAlarmScheduler.stop(id)` đang đặt, hủy `RescheduleWorker.UNIQUE_NAME`, và xóa mọi notification trên `DoseAlarmReceiver.CHANNEL_ID` trong cả `clear()` lẫn `onSessionEnded()`. Khi người dùng đăng nhập lại (`SessionBootstrapState.READY` ở `AppNavHost.kt`), lập lịch lại `RescheduleWorker` để không bao giờ bị im lặng báo thức sau phiên hết hạn.
     - Inject `TokenStore` vào `feature.meds.BootReceiver`, `DoseAlarmReceiver`, và `DoseActionReceiver`: thoát ngay khi `tokenStore.current() == null` (hoặc `tokens.first() == null`) để `BOOT_COMPLETED`/`TIME_SET`/`TIMEZONE_CHANGED` lúc đã đăng xuất không bao giờ đánh thức báo thức hay bung notification thuốc. Bỏ chèn `fallback` không xác thực chủ sở hữu trong `DoseActionReceiver` / `recordDoseActionLocked`.
     - Bổ sung `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED` vào `feature.meds.BootReceiver` trong `AndroidManifest.xml:250-255` và `BootReceiver.kt` (khi nhận `TIMEZONE_CHANGED`, enqueue `RescheduleWorker` làm mới lịch theo múi giờ mới).
     - Gỡ bỏ `DEFAULT_MED_TZID` / `MED_ZONE` / chuỗi cứng `"Asia/Ho_Chi_Minh"` trên **toàn bộ các consumer dùng chung** (`DoseAlarmScheduler.kt:14`, `MedsApi.kt:40,59,76,151,184`, `MedsRepository.kt:56`, `MedsViewModel.kt:274`, `HomeViewModel.kt:34,176`, `NextDoseWidget.kt:33,74`, `SmartCoachWidget.kt:137,325`, `CoachNotifier.kt:85`), luôn đọc động `val zone: ZoneId get() = ZoneId.systemDefault()` (không cache thành `val` tĩnh). Thêm `dedupeKey = "dose.action:${current.occurrenceId}"` khi enqueue outbox.
     - Trên `MedDetailScreen`/`MedsViewModel`: xóa hoặc nạp sẵn `selectedPlan` từ cache khi đổi plan, thêm trạng thái `detailLoadError` có nút Thử lại, hiện banner khi Pause/Refill/Delete lỗi, và bọc nút *"Xóa lịch thuốc"* bằng `GlassDialog` xác nhận.

## Files to Create / Modify

- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/java/vn/uit/healthos/MainActivity.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/safety/SosAlertService.kt`, `FallDetectionService.kt`, `SafetyBootReceiver.kt`, `SosCountdownActivity.kt`, `FallDetector.kt`, `SmsSender.kt`, `SosController.kt`, `SafetyPreferences.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/safety/card/EmergencyCardActivity.kt`, `EmergencyCardTileService.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/home/HomeScreen.kt`, `HomeViewModel.kt`, `VitalScore.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/ppg/PpgScreen.kt`, `PpgAnalyzer.kt`, `PpgSignalProcessor.kt`, `PpgViewModel.kt`, `PpgRepository.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/chat/VoiceOutput.kt`, `ChatScreen.kt`, `ChatViewModel.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/meds/MedsRepository.kt`, `MedsApi.kt`, `DoseAlarmScheduler.kt`, `DoseAlarmReceiver.kt`, `DoseActionReceiver.kt`, `BootReceiver.kt`, `MedsViewModel.kt`, `MedDetailScreen.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/widget/NextDoseWidget.kt`, `SmartCoachWidget.kt`, `WidgetUpdater.kt`, `feature/coach/CoachNotifier.kt`
- Modify: `app/src/main/java/vn/uit/healthos/core/data/session/SessionCleaner.kt`, `navigation/AppNavHost.kt`
- Create / Update tests: `FallDetectorTest`, `EmergencyCardLockPolicyTest`, `PpgSignalProcessorTest`, `DoseActionOutboxTest`, `SosDispatchLifecycleTest`

## Tasks & Steps

- [x] Sửa `startForegroundWithOptionalLocation`, tự nâng cấp `FallDetectionService` ở `MainActivity.onStart()`, tự mở `SosCountdownActivity` khi `COUNTDOWN` và hiện banner khẩn cấp cố định trên đầu `MainActivity` khi `DISPATCHING`, thêm `BackHandler` + a11y + cảnh báo gửi thất bại ở `SosCountdownActivity`. <!-- Updated: Validation Session 1 - split COUNTDOWN auto-open vs DISPATCHING top banner -->
- [x] Sửa `EmergencyCardActivity` đồng bộ `setShowWhenLocked` trong `onCreate()`, bảo vệ AppLock/`FLAG_SECURE` khi máy đã mở khóa, mở keyguard trước `ACTION_DIAL`, và lọc hết hạn QR offline ở `SafetyPreferences`.
- [x] Nâng cấp thuật toán chống báo giả `FallDetector`, fallback Dual-SIM ở `SmsSender`, cập nhật live notification #7002, và kiểm tra quyền SOS từ long-press trên `HomeScreen`.
- [x] Bật `keepScreenOn` + reset `ON_STOP` + kiểm tra `hasFlashUnit()` + dời `AWB_LOCK` trên `PpgScreen`; nâng cấp `PpgAnalyzer`/`PpgSignalProcessor` dùng `Y+U+V` tái tạo kênh Đỏ; đổi `PpgRepository.saveHeartRate(bpm, measuredAtMs)` lưu vào DataStore riêng và gộp vào `TodayMetrics`/`HomeViewModel`/`WidgetAppStateWatcher` (không sửa `DashboardCacheEntity.updatedAtMs`) `[RT#10]`.
- [x] Thêm `<queries>` cho `RecognitionService`, sửa `VoiceOutput` (`UtteranceProgressListener`, `ChatLocale`, `ON_STOP`), và sửa `QuickReminderDialog` gọi `medsRepository.refreshAndReschedule()`.
- [x] Đảo thứ tự hủy alarm + notification thuốc trước `userDataDao.clearAll()`, thêm kiểm tra `TokenStore` ở `meds.BootReceiver`, `DoseAlarmReceiver`, `DoseActionReceiver`, `SafetyBootReceiver`, kích hoạt `RescheduleWorker` khi `TIMEZONE_CHANGED` và khi `SessionBootstrapState.READY`, gỡ bỏ `"Asia/Ho_Chi_Minh"` trên cả 8 file dùng getter `ZoneId.systemDefault()`, thêm `dedupeKey` và xác nhận xóa trên `MedDetailScreen` `[RT#11]`.
- [x] Cập nhật & chạy toàn bộ unit test của `safety`, `ppg`, `chat`, `meds`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → 100% xanh.
- Kiểm tra trên Pixel 8: giữ mic AI Chat nhận giọng nói tiếng Việt ngay; đo PPG 20s màn hình không tắt và không nhận nhầm mặt bàn; vuốt Back lúc đếm ngược SOS hủy đúng đếm ngược; bật Quick Settings Tile thẻ khẩn cấp trên màn hình khóa hiển thị ngay cả khi cold start.
