---
phase: 7
title: "Smart Coach, Home Sync, OS Polish & Cross-Platform Test Hygiene"
status: pending
priority: P2
effort: "1d"
dependencies: [1, 2, 3, 4, 5, 6]
---

# Phase 7: Smart Coach, Home Sync, OS Polish & Cross-Platform Test Hygiene

## Goal

Khắc phục các lỗi logic tinh tế ở Smart Coach và Home (`U15`, `U16`, `U23`, `U27`), hoàn thiện trải nghiệm tích hợp hệ điều hành Android (`U21`, `C1`, `C2`, `C3`), chuẩn hóa toàn bộ bộ test đa nền tảng Windows/offline cùng bài test hợp đồng Retrofit Kotlin (`U24`), và đồng bộ tài liệu bảo vệ (`C4`).

## Findings Addressed

- **`U15` (Medium)**: `app/src/main/java/vn/uit/healthos/feature/coach/SleepScheduleResolver.kt:66-85, 108, 173-176` — `nextAlarmTriggerMs()` đọc `alarmManager.nextAlarmClock` mà không lọc `creatorPackage == context.packageName`, khiến báo thức thuốc buổi sáng của chính HealthOS ghi đè `wakeTime` và chặn Smart Coach buổi sáng là `ASLEEP`.
- **`U16` (Medium)**: `app/src/main/java/vn/uit/healthos/feature/home/HomeRepository.kt:107-128` — `refresh()` đóng dấu `updatedAtMs = clock()` (hôm nay) lên `existing?.summaryJson` (hôm qua) khi `getSummary()` thất bại một phần.
- **`U21` (Medium)**: `app/src/main/java/vn/uit/healthos/core/ui/ShareTargetActivity.kt:21-68`, `IncomingSharedImage.kt:271-287`, `AndroidManifest.xml:81-96` — xóa `EXTRA_STREAM` trên `activity.intent` trước khi sao chép xong luồng ảnh và thiếu `configChanges`, làm rơi ảnh Google Photos khi xoay máy.
- **`U23` (Medium)**: `app/src/main/java/vn/uit/healthos/feature/coach/CoachTickReceiver.kt:28-33`, `NotificationLogStore.kt:33-42` — bỏ qua `ACTION_TIMEZONE_CHANGED` khi gọi `onClockChanged()` và giữ `sentMoments` khi lùi đồng hồ trong cùng ngày (`ALREADY_SENT`/`DAILY_LIMIT`).
- **`U24` (Medium)**: `CoachNudgeStateTest.kt:57-65`, `NotificationLogStoreTest.kt:37-44`, `server/backend/tests/ws/test_ws_single_accept.py:38-76`, `server/backend/app/main.py:356`, `tests/ws/test_authz_cross_user_ws.py:39-43`, `tests/contracts/test_mobile_route_mapping.py:23-53` — lỗi khóa file/rename `.tmp` DataStore trên Windows NTFS, WS test gọi Redis/DB thật khi offline, và bài test hợp đồng mobile rỗng (`0` route).
- **`U27` (Low)**: `app/src/main/java/vn/uit/healthos/core/data/session/AppPreferencesRepository.kt:177-206` — `resetForAccountSwitch()` bỏ sót `KEY_USE_PHONE_SLEEP`, `KEY_COACH_NOTIFICATIONS`, `KEY_CALENDAR_SIGNALS`.
- **`C1`–`C4` (Low, Controller Pixel 8 cross-check)**: `AppNavHost.kt:525-529, 576-584` (back stack App Shortcuts `PPG -> Safety` và khoảng cách trên ảnh xem trước Share Target), `ShareTargetActivity.kt:45-60` (`Log.w` chẩn đoán lỗi), `BreathingHaptics.kt:39-62` (không hủy nhầm rung SOS và dùng `VibrationAttributes` phi-chạm trên API 33+), và đồng bộ `docs/demo-script.md` + `docs/backend-tunnel.md`.

## Pre-Execution Scout Pass (--deep)

- [x] Chạy `git grep -n "resetForAccountSwitch\|resetFutureLastSent\|nextAlarmClock" app/src/` để xác nhận mọi caller và test liên quan.
- [x] Kiểm tra `server/backend/app/main.py:290-370` để xác định vị trí xử lý `client:hello`/`pong` trước khi mở `AsyncSessionLocal()`.
- [x] Kiểm tra danh sách toàn bộ file `*Api*.kt` dưới `app/src/main/java/vn/uit/healthos/` bằng `git grep -n "@GET\|@POST\|@PUT\|@PATCH\|@DELETE" app/src/main/java/` để cấu hình chính xác bộ trích xuất cho `test_mobile_route_mapping.py`.

## Thiết kế & Quyết định kỹ thuật

1. **Sửa Smart Coach & đồng bộ Home (`U15`, `U16`, `U23`, `U27`)**:
   - `SleepScheduleResolver.kt:173-176` (`U15`): kiểm tra `val info = alarmManager.nextAlarmClock ?: return null`; nếu `info.showIntent?.creatorPackage == context.packageName` thì trả `null` để không bao giờ nhận nhầm báo thức thuốc của chính HealthOS làm báo thức thức dậy. Tách hàm thuần `filterWakeAlarmTriggerMs(triggerTimeMs, creatorPackage, ownPackage)` để unit test trực tiếp trên JVM.
   - `HomeRepository.kt:107-128` (`U16`) `[RT#14]`: khi `summaryRes !is ApiResult.Success` và `existing?.updatedAtMs` thuộc ngày cũ (trước hôm nay theo `zone`), đặt **`summaryJson = null`** (tuyệt đối **không** gán `"{}"`, vì mọi trường của `DashboardSummaryDto` ở `DashboardApi.kt:44-50` đều có giá trị mặc định nên `"{}"` sẽ giải mã thành đối tượng rỗng non-null đè mất UI loading/empty `[RT#14]`), nhờ đó `updatedAtMs = clock()` vẫn phản ánh đúng thời điểm làm mới của `vitals`/`exercises` cho `HomeViewModel` và `VitalScore.kt:131` mà không làm hồi sinh `summaryJson` hôm qua.
   - `CoachTickReceiver.kt:29` (`U23`): gọi `coachRepository.onClockChanged()` cho cả `Intent.ACTION_TIME_CHANGED` và `Intent.ACTION_TIMEZONE_CHANGED`.
   - `NotificationLogStore.kt:33-42` (`U23`): trong `resetFutureLastSent`, khi `log.lastSentAtMs > nowMs`, đặt lại cả `lastSentAtMs = 0L` và `sentMoments = emptyList()` (vẫn giữ nguyên khi `lastSentAtMs <= nowMs`), giúp kịch bản chỉnh giờ demo `06:45 -> 14:00 -> 22:20` rồi chỉnh về giờ thực không bị kẹt `ALREADY_SENT`/`DAILY_LIMIT`.
   - `AppPreferencesRepository.kt:177-206` (`U27`): xóa thêm `KEY_USE_PHONE_SLEEP`, `KEY_COACH_NOTIFICATIONS`, và `KEY_CALENDAR_SIGNALS` trong `resetForAccountSwitch()`.
2. **Hoàn thiện tích hợp OS Android & Haptics (`U21`, `C1`, `C2`, `C3`)**:
   - `AndroidManifest.xml:81-96`, `ShareTargetActivity.kt:21-68`, `IncomingSharedImage.kt:271-287` (`U21`, `C2`) `[RT#14]`:
     - Thêm `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|density|keyboardHidden"` cho `ShareTargetActivity`.
     - Giữ nguyên hợp đồng bảo mật `stripShareExtras(intent)` **bên trong** `IncomingSharedImage.ingestFromIntent` (không để caller khác bị sót), nhưng chỉ gọi `stripShareExtras(intent)` **sau khi `ingestUri` hoàn tất bình thường** (không chạy trong nhánh `catch (e: CancellationException)` để nếu Activity bị hủy/khởi tạo lại giữa lúc tải ảnh Google Photos thì không xóa mất `EXTRA_STREAM` `[RT#14]`).
     - Ghi `Log.w("ShareTarget", "Rejected incoming share: ${result.reason}")` và log ngoại lệ `startActivity` (không ghi đường dẫn hay PII người dùng).
   - `AppNavHost.kt:525-529, 576-584` (`C1`, `C2`):
     - Trong `navigatePendingRoute`, nhánh `PendingNavKind.PUSHED_SCREEN` bổ sung `popUpTo(HomeRoute) { saveState = currentOnTab }` để mở App Shortcut *Đo nhịp tim* rồi *An toàn & SOS* luôn quay thẳng về `HomeRoute` khi bấm Back.
     - Trong `SharedImageDestinationDialog`, thêm khoảng đệm trên gọn (`Modifier.padding(top = 4.dp)`) và `ContentScale.Crop` căn giữa rõ ràng để ảnh chia sẻ từ Google Photos không bị sát/lẹm mép trên.
   - `BreathingHaptics.kt:39-62` (`C3`) `[RT#15]`:
     - Trên API 33+ (`Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU`), truyền `VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA)` (hoặc `USAGE_ACCESSIBILITY`, **không** dùng `USAGE_HARDWARE_FEEDBACK` vì AOSP vẫn gom nó chung với nút tắt `"Touch feedback"` `[RT#15]`) vào `v.vibrate(effect, attrs)`.
     - Theo dõi `activeUntilElapsedMs: Long` (cập nhật bằng `SystemClock.elapsedRealtime() + effectDurationMs` mỗi khi phát nhịp thở); trong `cancel()`, chỉ gọi `vibrator?.cancel()` khi `SystemClock.elapsedRealtime() < activeUntilElapsedMs`, không bao giờ ngắt nhầm rung cảnh báo SOS nếu trùng thời điểm.
3. **Chuẩn hóa Test đa nền tảng & Cổng hợp đồng Retrofit (`U24`)**:
   - **Android DataStore Windows (`CoachNudgeStateTest.kt`, `NotificationLogStoreTest.kt`)**:
     - Tạo helper test `InMemoryPreferencesDataStore` (`Mutex` + `MutableStateFlow<Preferences>` thực thi đúng interface `DataStore<Preferences>`) dùng cho các bài test logic/concurrency nhiều lượt `edit` liên tiếp — triệt tiêu 100% lỗi khóa rename `.tmp` do Windows Defender/NTFS.
     - Giữ 1 smoke test dùng `PreferenceDataStoreFactory` thật với tên file UUID riêng (`"coach-${UUID.randomUUID()}.preferences_pb"`) và `runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }` trong `@After`.
   - **Backend WS Tests Offline (`test_ws_single_accept.py`, `main.py:356`, `test_authz_cross_user_ws.py`)**:
     - Trong `server/backend/app/main.py:356`, xử lý các khung điều khiển không cần DB (`client:hello`, `pong`) trước khi gọi `async with AsyncSessionLocal() as db:`.
     - Trong `test_ws_single_accept.py:_mock_active_ws_user`, monkeypatch thêm `app.ws.auth_first_frame.get_redis` bằng fake async Redis trong bộ nhớ (để tương thích với WS fail-closed của `U17` và chạy dưới 1 giây khi Docker/Redis tắt).
     - Thêm `pytestmark = pytest.mark.skipif(not app_settings.database_url, reason="DATABASE_URL not set")` vào `test_authz_cross_user_ws.py` (khớp `test_presence_broadcast.py:30`).
   - **Nâng cấp `test_mobile_route_mapping.py` quét thật Kotlin Retrofit + OkHttp APIs (`[RT#14]`)**:
     - Lưu ý `_REPO_ROOT = Path(__file__).resolve().parents[3]` tại dòng 22 trỏ vào `server/`, nên cần tính **`_ANDROID_ROOT = Path(__file__).resolve().parents[4] / "app" / "src" / "main" / "java" / "vn" / "uit" / "healthos"`** (`parents[4]` là gốc monorepo, giữ `_CONTRACT_PATH` dưới `parents[3]` `[RT#14]`).
     - Quét regex Python bắt mọi annotation `@(GET|POST|PUT|PATCH|DELETE)\("([^"]+)"\)` (loại trừ `ClimateApi.kt` gọi Open-Meteo ngoài Core) **cộng thêm** các đường dẫn Core dùng OkHttp trực tiếp như SSE stream `v1/conversations/{id}/messages/stream` trong `ChatRepository.kt:75` `[RT#14]`, khẳng định `assert len(call_sites) > 0`, và đối chiếu 100% với `server/contracts/openapi/core-api.yaml`! <!-- Updated: Validation Session 1 - apply RT#14, RT#15 -->
4. **Đồng bộ tài liệu bảo vệ (`C4`)**:
   - Cập nhật `docs/demo-script.md` và `docs/backend-tunnel.md`: bổ sung ghi chú thẻ NFC cố ý giữ trạng thái ghi đè được (xoay QR cần chạm ghi đè lại sticker), cơ chế fail-closed cho `ws_ticket` khi Redis lỗi, quy tắc lọc riêng tư lịch `EventKind.OTHER` có chủ đích của Smart Coach (`CalendarSignalSource.kt:38-40`), checklist biến môi trường prod mới (`TRUST_PROXY=1`, `APP_URL`, `AI_PROXY_BASE_URL` với `host.docker.internal`), và bảng kiểm thử cuối trên Pixel 8 vật lý.

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `app/src/main/java/vn/uit/healthos/feature/coach/SleepScheduleResolver.kt` | Modify | ~20 LoC | Thêm unit test bỏ qua `creatorPackage == ownPackage` |
| `app/src/main/java/vn/uit/healthos/feature/home/HomeRepository.kt` | Modify | ~20 LoC | Thêm unit test partial refresh sang ngày mới không hồi sinh summary cũ |
| `app/src/main/java/vn/uit/healthos/feature/coach/CoachTickReceiver.kt` | Modify | ~5 LoC | Xử lý `ACTION_TIMEZONE_CHANGED` |
| `app/src/main/java/vn/uit/healthos/feature/coach/NotificationLogStore.kt` | Modify | ~10 LoC | Mở rộng `NotificationLogStoreTest` kiểm tra xóa `sentMoments` |
| `app/src/main/java/vn/uit/healthos/core/data/session/AppPreferencesRepository.kt` | Modify | ~6 LoC | Thêm test kiểm tra 3 khóa Coach bị xóa khi đổi tài khoản |
| `app/src/main/AndroidManifest.xml` | Modify | ~2 LoC | Thêm `configChanges` cho `ShareTargetActivity` |
| `app/src/main/java/vn/uit/healthos/core/ui/ShareTargetActivity.kt` | Modify | ~10 LoC | Thêm `Log.w` khi reject/fail (giữ hợp đồng gọi `IncomingSharedImage.ingestFromIntent`) `[RT#14]` |
| `app/src/main/java/vn/uit/healthos/core/ui/IncomingSharedImage.kt` | Modify | ~12 LoC | Chỉ gọi `stripShareExtras(intent)` sau khi `ingestUri` hoàn tất bình thường (không chạy trên `CancellationException`) `[RT#14]` |
| `app/src/main/java/vn/uit/healthos/navigation/AppNavHost.kt` | Modify | ~12 LoC | `popUpTo(HomeRoute)` cho `PUSHED_SCREEN` + padding preview dialog |
| `app/src/main/java/vn/uit/healthos/feature/coach/breathing/BreathingHaptics.kt` | Modify | ~35 LoC | API 33+ `VibrationAttributes.USAGE_MEDIA` + `cancel()` có điều kiện thời gian `[RT#15]` |
| `app/src/test/java/vn/uit/healthos/feature/coach/CoachNudgeStateTest.kt` | Modify | ~45 LoC | `InMemoryPreferencesDataStore` + 1 smoke test `cancelAndJoin()` |
| `app/src/test/java/vn/uit/healthos/feature/coach/NotificationLogStoreTest.kt` | Modify | ~45 LoC | `InMemoryPreferencesDataStore` + test xóa `sentMoments` |
| `server/backend/app/main.py` | Modify | ~15 LoC | Xử lý `client:hello`/`pong` trước khi mở `AsyncSessionLocal()` |
| `server/backend/tests/ws/test_ws_single_accept.py` | Modify | ~25 LoC | Mock `get_redis` chạy `< 1s` offline |
| `server/backend/tests/ws/test_authz_cross_user_ws.py` | Modify | ~5 LoC | Thêm `pytest.mark.skipif(not app_settings.database_url, ...)` |
| `server/backend/tests/contracts/test_mobile_route_mapping.py` | Modify | ~70 LoC | Quét thật Retrofit Kotlin trong `app/src/main/java` (`> 0` route) |
| `docs/demo-script.md` & `docs/backend-tunnel.md` | Modify | ~45 LoC | Đồng bộ ghi chú NFC, WS fail-closed, Calendar `OTHER`, Pixel 8 checklist |

## Tasks & Steps

- [x] Lọc bỏ `AlarmClockInfo` thuộc `context.packageName` trong `SleepScheduleResolver.kt` (`U15`).
- [x] Sửa `HomeRepository.refresh()` đặt `summaryJson = null` (không dùng `"{}"`) khi sang ngày mới mà `getSummary()` thất bại (`U16`, `[RT#14]`).
- [x] Gọi `onClockChanged()` cho cả `ACTION_TIMEZONE_CHANGED` (`CoachTickReceiver.kt`), xóa `sentMoments` trong `NotificationLogStore.resetFutureLastSent` (`U23`), và xóa 3 khóa Smart Coach trong `AppPreferencesRepository.resetForAccountSwitch()` (`U27`).
- [x] Thêm `configChanges` cho `ShareTargetActivity`, chỉ gọi `stripShareExtras` trong `IncomingSharedImage.ingestFromIntent` khi hoàn tất bình thường (không chạy trên `CancellationException`) + thêm `Log.w` chẩn đoán (`U21`, `C2`, `[RT#14]`), sửa back stack `PendingNavKind.PUSHED_SCREEN` & padding preview trong `AppNavHost.kt` (`C1`, `C2`), và nâng cấp `BreathingHaptics.kt` dùng `USAGE_MEDIA` + guard `cancel()` (`C3`, `[RT#15]`).
- [x] Khắc phục 3 test Windows DataStore trong `CoachNudgeStateTest.kt` & `NotificationLogStoreTest.kt`, sửa `main.py:356` + `test_ws_single_accept.py` + `test_authz_cross_user_ws.py` chạy sạch offline, và nâng cấp `test_mobile_route_mapping.py` dùng `parents[4]` quét toàn bộ Retrofit Kotlin + OkHttp SSE `ChatRepository.kt:75` (`U24`, `[RT#14]`).
- [x] Cập nhật `docs/demo-script.md` và `docs/backend-tunnel.md` (`C4`) rồi chạy nghiệm thu tổng thể toàn dự án.

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | 10 lượt chạy liên tiếp Coach DataStore test trên Windows | `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.coach.*" --rerun` | 100% xanh không lỗi `Unable to rename ...preferences_pb.tmp` | `CoachNudgeStateTest.kt`, `NotificationLogStoreTest.kt` |
| Critical | Quét hợp đồng Retrofit Kotlin + OkHttp SSE (`test_mobile_route_mapping.py`) `[RT#14]` | Chạy `pytest server/backend/tests/contracts/test_mobile_route_mapping.py` | Dùng `parents[4]` quét tất cả Retrofit API trong `app/` (trừ `ClimateApi.kt`) + OkHttp SSE `ChatRepository.kt:75`, `len(call_sites) > 0` và 100% khớp `core-api.yaml` | `server/backend/tests/contracts/test_mobile_route_mapping.py` |
| High | WS tests chạy offline (không Docker/Redis/Postgres) | `DATABASE_URL="" pytest server/backend/tests/ws/` | `test_ws_single_accept.py` xanh trong `< 2s`, `test_authz_cross_user_ws.py` skip sạch | `server/backend/tests/ws/` |
| High | Báo thức thuốc 08:30 không ghi đè giờ thức dậy 06:30 | `nextAlarmClock` có `creatorPackage == "vn.uit.healthos"` lúc `08:30` | `SleepScheduleResolver` bỏ qua, giữ nguyên `wakeTime = 06:30` | `app/src/test/.../SleepScheduleResolverTest.kt` |
| High | `HomeRepository.refresh()` qua ngày mới khi `getSummary()` 503 | `existing` lưu ngày hôm qua, `getSummary()` lỗi, `getVitalsExtended()` thành công | Không đánh dấu `summaryJson` hôm qua là hôm nay | `app/src/test/.../HomeRepositoryTest.kt` |
| Medium | Lùi đồng hồ trong cùng ngày & đổi tài khoản | `claim(14:30, MEAL_LUNCH)` → `resetFutureLastSent(09:00)` → `claim(09:10, MEAL_LUNCH)`; `resetForAccountSwitch()` | Gửi lại bình thường (không bị `ALREADY_SENT`); 3 khóa Coach trở về mặc định | `NotificationLogStoreTest.kt`, `AppPreferencesRepositoryTest.kt` |
| Medium | Xoay máy khi Share ảnh & App Shortcuts `PPG -> Safety` | Giữ nguyên extras tới khi copy xong; mở shortcut PPG rồi Safety rồi Back | Ảnh không bị rơi; Back từ Safety quay thẳng về `HomeRoute` | `IncomingSharedImageTest.kt`, `AppNavHostPendingRouteTest.kt` |

## Dependency Map (--deep)

- **Upstream**:
  - Phase 1 & Phase 2 (`core-api.yaml` cập nhật đủ endpoint trước khi chạy `test_mobile_route_mapping.py`).
  - Phase 3 (`U17` fail-closed trên `auth_first_frame.py` phối hợp với mock Redis ở `test_ws_single_accept.py`).
  - Phase 4–6 (tài liệu `docs/demo-script.md` ghi nhận đủ hành vi mới của SOS/NFC/PPG/OCR).
- **Downstream**: Phase nghiệm thu cuối cùng trước khi người dùng chạy `/ak-code-review --pending` và đẩy lên PR #7.

## Verification

- `.\gradlew.bat assembleDebug testDebugUnitTest lintDebug :app:assembleBenchmark :app:assembleNonMinifiedRelease` → 100% xanh, 0 lỗi.
- `pytest server/backend/tests/contracts/ server/backend/tests/ws/ server/backend/tests/startup/` → xanh/skip sạch khi offline, chạy `< 5s`.
- `pytest server/services/ai-worker/tests/ server/services/notification/tests/` → 100% xanh.
- `node --test server/infra/scripts/render-env.test.mjs server/infra/scripts/check-env-examples.test.mjs` → 100% xanh.

## Risk & Rollback

- **Rủi ro**: Quét Retrofit Kotlin trong `test_mobile_route_mapping.py` có thể phát hiện đường dẫn chứa tiền tố không có `/` đầu (ví dụ `"v1/meals"` vs `"/v1/meals"`) hoặc đường dẫn bên ngoài OpenAPI (như Open-Meteo).
- **Giảm thiểu**: Chỉ quét các interface Retrofit thuộc HealthOS Core API (loại trừ `ClimateApi` gọi `api.open-meteo.com`), chuẩn hóa tiền tố `/` nhất quán, và báo rõ danh sách route thực tế đã đối chiếu.
- **Rollback**: Mỗi mục trong Phase 7 độc lập theo tệp; có thể hoàn tác từng mục nếu cần mà không ảnh hưởng các phase trước.
