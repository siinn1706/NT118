---
phase: 6
title: "Tính năng 2: Đồng bộ Health Connect 2 chiều chọn lọc"
status: completed
priority: P2
effort: "1.5d"
dependencies: [2, 4]
---

# Phase 6: Tính năng 2 — Đồng bộ Health Connect 2 chiều chọn lọc

## Goal

Mở rộng tích hợp `androidx.health.connect:connect-client:1.1.0` sẵn có thành trung tâm đồng bộ 2 chiều chọn lọc (đọc Bước chân, Nhịp tim từ đồng hồ/ứng dụng khác + ghi Nhịp tim PPG và Nước uống ra Health Connect) mà không gây trùng lặp hay vọng lại dữ liệu (echo).

## Thiết kế & Quyết định kỹ thuật

1. **Quyền Health Connect & Giải trình minh bạch:**
   - `AndroidManifest.xml`: Bổ sung 4 quyền cạnh `android.permission.health.READ_SLEEP` hiện có:
     - `android.permission.health.READ_STEPS`
     - `android.permission.health.READ_HEART_RATE`
     - `android.permission.health.WRITE_HEART_RATE`
     - `android.permission.health.WRITE_HYDRATION`
   - Cập nhật nội dung `SleepPermissionRationaleActivity` (đã làm đẹp edge-to-edge ở Phase 4) để giải thích rõ cả 5 loại dữ liệu (giấc ngủ, bước chân, nhịp tim, nước uống) và chỉ đọc khi app ở foreground (không xin `READ_HEALTH_DATA_IN_BACKGROUND`).
2. **Quy tắc chống đếm đúp, chống vọng ngược, chống rò rỉ chéo tài khoản & chống tràn rate-limit `[RT#7]`:**
   - **Cách ly theo tài khoản (Per-Account Opt-In & `linkedAtMs`):** Vì quyền Health Connect gắn với APK trên toàn máy, lưu cờ `healthConnectLinkedUserId` + mốc thời gian `linkedAtMs` trong DataStore (xóa sạch trong `UserDataCleanup` khi đăng xuất/đổi tài khoản). **Không bao giờ tự đọc hay ghi Health Connect** cho đến khi tài khoản hiện tại chủ động bật liên kết trong `SettingsScreen`, và luôn kẹp cửa sổ đọc `start = maxOf(windowStart, linkedAtMs)` để Account B không bao giờ nuốt bước chân/nhịp tim của Account A.
   - **Đọc Bước chân (`StepsRecord`):** Gọi `client.aggregate(AggregateRequest(metrics = setOf(StepsRecord.COUNT_TOTAL), timeRangeFilter = TimeRangeFilter.between(maxOf(startOfToday, linkedAtMs), now)))` để tận dụng bộ gộp chống trùng nguồn mặc định của Health Connect. **Giữ `DailyStepEntity` thuần dữ liệu cảm biến điện thoại** (tuyệt đối không ghi đè bước HC vào `DailyStepEntity.steps` làm `StepDeltaCalculator` cộng dồn thêm!), lưu số bước HC hôm nay ở bộ nhớ/DataStore riêng của `HealthConnectHub` và gộp `maxOf(sensorSteps, hcAggregatedSteps)` ngay trong `StepCounterRepository.observeTodaySteps()`, `observeRecentDays()`, và `enqueueTodaySync()` (phủ cả `HomeViewModel.kt:221,334` lẫn Widgets!).
   - **Đọc Nhịp tim (`HeartRateRecord`) theo lô & ID băm gọn:** Đọc từ `maxOf(lastSyncedHrInstant, linkedAtMs, now - 24h)` (lưu `ChangesToken` / `lastSyncedHrInstant` để không gửi lại mẫu cũ mỗi 5 phút!), **lọc bỏ mọi bản ghi có `record.metadata.dataOrigin.packageName == context.packageName`**. Thay vì đẩy từng mẫu 1 request làm nổ rate-limit `6 req/min` (`devices.py:47-49`), đóng gói tối đa 500 mẫu vào **1 `HealthIngestBatch`** gọi trực tiếp `DevicesApi.ingest(...)` (hoặc 1 batch outbox type), và tạo `external_id` băm 16 ký tự hex `hc-hr-<sha16(record.metadata.id|sample.time)>` để không bao giờ va chạm giữa nhiều `samples` trong cùng 1 `HeartRateRecord` và luôn nhỏ hơn giới hạn `String(128)` (`models/core.py:586` kể cả sau khi server gắn tiền tố `hc:{device.id}:`).
   - **Đồng bộ `scopes` trên máy đã đăng ký & tuân thủ `_HC_RECORD_TYPES` (`schemas/devices.py:15-22`):** `_HC_RECORD_TYPES` chỉ chấp nhận `{"Steps", "HeartRate", "SleepSession", "Weight", "BloodPressure", "ExerciseSession"}`. Thêm `@PATCH("v1/devices/{deviceId}/permissions")` vào `DevicesApi` (`DeviceRegistration.kt:80-90`) để khi tập quyền granted thay đổi (kể cả trên máy đã có `KEY_DEVICE_ID`), cập nhật `scopes = ["Steps", "HeartRate", "SleepSession"]` lên backend; nước uống tiếp tục đồng bộ backend qua `MetricIngestPayload(metricType = "hydration_ml")` và không đưa `"Hydration"` vào `scopes`.
   - **Ghi ngược PPG & Nước uống (Best-Effort Non-Blocking):**
     - Sau khi `PpgRepository.saveHeartRate(bpm, measuredAtMs)` (đã thống nhất chữ ký 2 tham số ở Phase 3 `[RT#10]`) lưu xong, nếu tài khoản hiện tại đã bật Health Connect và có quyền `WRITE_HEART_RATE`, ghi `HeartRateRecord` (`clientRecordId = "ppg-$measuredAtMs"`, `samples = [Sample(time, bpm.toLong())]`) bọc trong `runCatching`.
     - Sau khi `HydrationRepository.addWater(amountMl)` ghi Room xong, nếu tài khoản hiện tại đã bật Health Connect và có quyền `WRITE_HYDRATION`, ghi `HydrationRecord` (`Volume.milliliters(amountMl.toDouble())`, `clientRecordId = "water-$now"`) bọc trong `runCatching`.
3. **Giao diện gọn trong `SettingsScreen.kt` (Zero Bloat):**
   - Không tạo tab hay màn hình thừa. Đặt 1 thẻ gọn `"Liên kết Health Connect"` trong `SettingsScreen.kt` (tự ẩn hoặc báo trạng thái nếu `getSdkStatus != SDK_AVAILABLE`) hiển thị: công tắc bật/tắt liên kết cho tài khoản hiện tại, số quyền đã cấp (`X/5 quyền`), thời điểm đồng bộ gần nhất, nút cấp/quản lý quyền (bọc `runCatching`), và nút `"Đồng bộ ngay"`.
   - Khi `MainActivity.onStart()` chạy (đã đăng nhập **và** `healthConnectLinkedUserId == currentUserId`), chạy đồng bộ foreground giới hạn tần suất (tối đa 1 lần / 5 phút) cùng lúc với `sleepScheduleResolver.refreshPhoneEstimate()`.
   - Đăng ký `UserDataCleanup` xóa sạch `healthConnectLinkedUserId`, `linkedAtMs`, `lastSyncedHrInstant`, và cache bước HC khi đăng xuất hoặc đổi tài khoản.

## Files to Create / Modify

- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/java/vn/uit/healthos/feature/healthconnect/HealthConnectHub.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/healthconnect/HealthConnectMerger.kt` (hàm thuần)
- Create: `app/src/main/java/vn/uit/healthos/feature/healthconnect/HealthConnectSettingsSection.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/steps/DeviceRegistration.kt`, `StepCounterRepository.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/ppg/PpgRepository.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/hydration/HydrationRepository.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/profile/SettingsScreen.kt`, `MainActivity.kt`
- Modify: `app/src/main/res/values/strings_coach.xml`, `strings_profile.xml`
- Create test: `app/src/test/java/vn/uit/healthos/feature/healthconnect/HealthConnectMergerTest.kt`

## Tasks & Steps

- [x] Khai báo thêm 4 quyền Health Connect trong `AndroidManifest.xml` và cập nhật chuỗi giải trình trong `SleepPermissionRationaleActivity`.
- [x] Viết `HealthConnectMerger` thuần Kotlin (gộp bước `maxOf`, lọc nguồn echo `dataOrigin != packageName`, băm `hc-hr-<sha16(recordId|sampleTimeMs)>` chống tràn 128 ký tự, kẹp `linkedAtMs`) + `HealthConnectMergerTest` `[RT#7]`.
- [x] Viết `HealthConnectHub` (opt-in theo `healthConnectLinkedUserId` + `linkedAtMs`, lưu `ChangesToken`/`lastSyncedHrInstant`, gửi batch `HealthIngestBatch` tối đa 500 mẫu tránh đụng trần 6 req/min, ghi best-effort PPG HR & Hydration, đăng ký `UserDataCleanup`) `[RT#7]`.
- [x] Thêm `@PATCH("v1/devices/{deviceId}/permissions")` vào `DevicesApi`, nối `HealthConnectHub` vào `DeviceRegistration`, `StepCounterRepository` (`observeTodaySteps`, `observeRecentDays`, `enqueueTodaySync` — giữ `DailyStepEntity` thuần cảm biến), `PpgRepository`, `HydrationRepository`, và `MainActivity.onStart()` `[RT#7]`.
- [x] Thêm `HealthConnectSettingsSection` gọn vào `SettingsScreen.kt`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → `HealthConnectMergerTest` và toàn bộ suite xanh.
- Thử trên Pixel 8 (Android 14+ có sẵn Health Connect): cấp quyền → đo PPG 1 lần + uống `+250 ml` → mở ứng dụng Health Connect hệ thống xác nhận thấy bản ghi Heart Rate và Hydration từ HealthOS; thêm bước chân giả lập bằng app Health Connect Toolbox → bấm `"Đồng bộ ngay"` thấy số bước trên Home tăng tương ứng mà không bị cộng gấp đôi.
