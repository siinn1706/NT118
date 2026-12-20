---
phase: 4
title: "Android Safety Net: Dual-SIM SOS SMS, Active SOS UX & NFC Resilience"
status: pending
priority: P1
effort: "1d"
dependencies: [2]
---

# Phase 4: Android Safety Net: Dual-SIM SOS SMS, Active SOS UX & NFC Resilience

## Goal

Bảo đảm toàn bộ đường dẫn khẩn cấp hoạt động tin cậy trên máy thật: sửa gửi SOS SMS trên Dual-SIM / eSIM chỉ dữ liệu (`U2`), tháo gỡ bẫy khóa màn hình `DISPATCHING` & xung đột `singleTask` / `AppLockOverlay` (`U5`), vá vòng đời ghi thẻ NFC & chẩn đoán thẻ không hỗ trợ NDEF (`U22`), và đóng lỗ hổng vòng đời `FallDetectionService` / `BootReceiver` (`U26`).

## Findings Addressed

- **`U2` (Critical)**: `app/src/main/java/vn/uit/healthos/feature/safety/SmsSender.kt:126-170`, `SosDispatchLifecycleTest.kt:449-484` — `smsManager()` không truyền `activeSubIds` ở production và `resolveSmsSubscriptionId` ưu tiên `defaultDataSubId` trước SIM thoại/SMS, gây lỗi gửi SMS trên máy Dual-SIM / eSIM du lịch chỉ dữ liệu.
- **`U5` (High)**: `app/src/main/java/vn/uit/healthos/feature/safety/SosCountdownActivity.kt:142-202`, `MainActivity.kt:238-305, 555-648`, `app/src/main/AndroidManifest.xml:61-67, 141-151` — `SosCountdownActivity` chặn Back và thiếu nút thu nhỏ trong pha `DISPATCHING` (20–45s), `ActiveSosDispatchBanner` bị che/không compose dưới `AppLockOverlay` khi khóa sinh trắc học, và `MainActivity` `singleTask` phá hủy `SosCountdownActivity`/`EmergencyCardActivity` dùng chung `taskAffinity`.
- **`U22` (Medium)**: `app/src/main/java/vn/uit/healthos/feature/safety/SafetyScreen.kt:675-746`, `feature/safety/card/NfcTagWriter.kt:189-253` — `RuntimeException` từ binder làm kẹt `writingGuard` trên `"Đang ghi..."`, Back/Hủy ngắt ghi EEPROM giữa chừng, và `NdefFormatable.format()` ném `IOException` trên thẻ sinh viên/ngân hàng non-NDEF báo nhầm `IoError` không log `tag.techList`.
- **`U26` (Low)**: `app/src/main/java/vn/uit/healthos/feature/safety/SafetyCleanupModule.kt:15-19`, `feature/meds/BootReceiver.kt:38-51`, `feature/safety/SafetyBootReceiver.kt:32-43` — `FallDetectionService` không dừng khi `onSessionEnded()` và 2 boot receiver thiếu `catch` trong `goAsync()`.

## Pre-Execution Scout Pass (--deep)

- [x] Đọc lại `app/src/main/AndroidManifest.xml` (lưu ý bảo toàn toàn bộ diff `ic_stat_healthos` đang có trong working tree!) và kiểm tra `SosCountdownActivity` / `EmergencyCardActivity` attributes.
- [x] Kiểm tra `SmsSender.kt` toàn file (`lines 1-182`) và `SosDispatcher.kt` để xác nhận nơi gọi `SmsSender.send(...)` và callback `onParts`.
- [x] Kiểm tra `SafetyScreen.kt` quanh `NfcWriteTagDialog` (`lines 650-770`) và `strings_safety.xml` để tái dùng khóa chuỗi hợp lệ.

## Thiết kế & Quyết định kỹ thuật

1. **Dual-SIM & Data-Only eSIM SOS SMS (`U2`) `[RT#7]`**:
   - Thêm hàm đọc danh sách thuê bao đang hoạt động tương thích `minSdk = 29` trong `SmsSender.kt`:
     - Tính số khe SIM an toàn với `minSdk = 29`: chỉ gọi `telephonyManager.activeModemCount` khi `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R` (API 30+), fallback về `0..1` trên API 29 để vượt qua `lintDebug` `NewApi` `[RT#7]`.
     - Trên API 34+ (`Build.VERSION.SDK_INT >= 34`): duyệt `slot in 0 until slotCount` gọi `SubscriptionManager.getSubscriptionId(slot)` (không cần quyền `READ_PHONE_STATE`).
     - Trên API 29–33: bọc `subMgr.getSubscriptionIds(slot)?.firstOrNull()` và `activeSubscriptionInfoList` (lọc bỏ SIM `isOpportunistic`) trong `runCatching` (vì API 29–33 yêu cầu `READ_PHONE_STATE` nếu đã cấp quyền, không bao giờ làm crash khi thiếu quyền) `[RT#7]`.
   - Đổi thứ tự ưu tiên của `resolveSmsSubscriptionId(...)` thành:
     1) `defaultSmsSubId`
     2) `defaultVoiceSubId`
     3) Các `activeSubIds` **không trùng** `defaultDataSubId` (tránh eSIM chỉ dữ liệu)
     4) `defaultSubId`
     5) `defaultDataSubId` và phần còn lại của `activeSubIds`.
   - Thêm danh sách ứng viên `candidateSmsSubscriptionIds(...)` (đã loại trùng, tối đa 2 SIM hoạt động) và **hỗ trợ failover cả đồng bộ lẫn bất đồng bộ (`[RT#7]`)**:
     - Giữ nguyên thứ tự gọi `onParts(parts.size)` **trước** `sendMultipartTextMessage` (idempotent qua `recordPartCount`) để tránh race với `SosEventReceiver`.
     - Nếu `sendMultipartTextMessage` ném `RuntimeException` tức thì trên SIM 1 thì thử ngay SIM 2; **và quan trọng hơn**, khi eSIM chỉ dữ liệu trả `QUEUED` đồng bộ rồi báo lỗi bất đồng bộ `RESULT_ERROR_NO_SERVICE` / `RESULT_ERROR_GENERIC_FAILURE` / `RESULT_ERROR_RADIO_OFF` về `SosEventReceiver.ACTION_SMS_SENT`, `SosEventReceiver` / `SosController` kiểm tra nếu liên hệ đó chưa vượt quá `1` lần failover và có `alternateSubId` khác `subId` vừa dùng thì gửi lại đúng 1 lần trên `alternateSubId` `[RT#7]`.
2. **Tháo bẫy UX SOS `DISPATCHING`, hiển thị banner trên App Lock & tách Task (`U5`) `[RT#11]`**:
   - Trong `SosCountdownActivity.kt:142-202`:
     - Chỉ chặn Back bằng `BackHandler` trong `SosPhase.COUNTDOWN` (giữ hành vi nhấn giữ/hủy chủ động trong 5s); trong `SosPhase.DISPATCHING`, **cho phép Back** và bổ sung nút phụ *"Thu nhỏ về ứng dụng"* gọi `startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))` rồi `finish()` (để dù `SosCountdownActivity` được mở từ màn hình khóa/widget vẫn quay về đúng `MainActivity` mà không hủy tiến trình gửi trên `SosAlertService` `[RT#11]`). Không gắn lối tắt *"Xem thẻ khẩn cấp"* vượt cổng `showCardOnLockScreen` khi máy đang khóa.
   - Trong `MainActivity.kt:238-305`:
     - Khi `gate == LockGate.Open`: **giữ nguyên** `ActiveSosDispatchBanner` nằm trong `Column` phía trên `AppNavHost` (không đặt lên `GlassRoot.foreground` để tránh đè lên thanh tiêu đề/nút Back của các màn hình đang mở khóa `[RT#11]`), hiển thị cho `DISPATCHING` (và `COUNTDOWN` nếu vừa thu nhỏ).
     - Khi `gate == LockGate.Locked`: hiển thị một thanh trạng thái khẩn cấp **chỉ đọc không lộ PHI** (*"Đang gửi cảnh báo SOS khẩn cấp..."*) ở mép trên trong `GlassRoot.foreground` phía trên `AppLockOverlay`, chỉ cho phép chạm mở `SosCountdownActivity` nếu thiết bị đang ở màn hình không bị khóa sinh trắc học hoặc đã bật tùy chọn lock-screen safety — không để người lạ bấm hủy đếm ngược hay đọc tọa độ GPS/danh bạ khi App Lock đang khóa `[RT#11]`.
   - Trong `app/src/main/AndroidManifest.xml:141-151` & `EmergencyCardActivity.kt`:
     - Thêm `android:taskAffinity=""` và `android:excludeFromRecents="true"` cho cả `SosCountdownActivity` và `EmergencyCardActivity`; tạo factory `EmergencyCardActivity.openIntent(context)` gắn `Intent.FLAG_ACTIVITY_NEW_TASK` và cập nhật **toàn bộ 4 caller** (`HomeScreen.kt:270`, `SafetyScreen.kt:470`, `EmergencyCardTileService.kt:69`, `SosWidget.kt:117`) `[RT#11]` để `taskAffinity=""` thực sự tách tác vụ khỏi `MainActivity` (`singleTask`).
3. **Vòng đời ghi thẻ NFC & chẩn đoán thẻ không hỗ trợ NDEF (`U22`) `[RT#12]`**:
   - Trong `NfcTagWriter.kt`:
     - Bọc `formatBlankTag`: **bắt và `throw e` cho `TagLostException` TRƯỚC** khi bắt `IOException` / `FormatException` (`[RT#12]`, vì `TagLostException` kế thừa `IOException` — không được báo nhầm mất sóng RF trên thẻ NTAG215 thật thành thẻ không hỗ trợ!). Mọi `IOException` / `FormatException` còn lại từ `NdefFormatable.format(message)` ánh xạ sang `NfcWriteFailureReason.UnsupportedTag`, đồng thời ghi `Log.w("NfcTagWriter", "NFC write failed (${reason}): techs=${tag.techList.joinToString()}")`.
     - Bắt thêm `RuntimeException` (ngoại trừ `CancellationException`) trong `writeEmergencyUrl` → trả `NfcWriteFailureReason.IoError` thay vì làm crash coroutine binder.
   - Trong `SafetyScreen.kt:675-746`:
     - Dùng cờ `var succeeded = false` trong `enableReaderMode`: chỉ gọi `writingGuard.set(false)` trong `finally` khi `!succeeded` (`[RT#12]`, giữ nguyên khóa bảo vệ chống ghi đúp khi `NfcWriteResult.Success` trong lúc chờ `adapter.disableReaderMode` hoàn tất!).
     - Trong `NfcWriteTagDialog`, khóa `confirmEnabled = dialogState !is NfcWriteDialogState.Writing` và `onDismissRequest = { if (dialogState !is NfcWriteDialogState.Writing) onDismiss() }` để không vô tình tắt `readerMode` giữa lúc đang ghi các trang EEPROM của thẻ NTAG.
     - Cập nhật chuỗi thông báo lỗi `UnsupportedTag` tiếng Việt rõ ràng (*"Thẻ không hỗ trợ chuẩn NDEF hoặc đã bị khóa chỉ đọc (ví dụ thẻ sinh viên/ngân hàng). Hãy dùng thẻ NFC trắng NTAG213/215/216."*).
4. **Dọn phiên `FallDetectionService` & an toàn `BootReceiver` (`U26`) `[RT#11]`**:
   - Trong `SosController.kt` + `SafetyCleanupModule.kt`: đặt phương thức `onSessionEnded()` ngay trên `SosController` (tái dùng `@ApplicationContext` và `stopFallDetection()` sẵn có thay vì thêm `Context` vào `SafetyCleanupModule` `[RT#11]`) và gọi từ `SafetyCleanupModule.onSessionEnded()`; chỉ bỏ qua việc dừng `FallDetectionService` khi `event.value?.isActive == true` (bảo vệ cả hai pha `COUNTDOWN` và `DISPATCHING` `[RT#11]`), đồng thời giữ nguyên `SafetyPreferences` để tự bật lại khi đăng nhập lại.
   - Trong `feature/meds/BootReceiver.kt:38-51` và `feature/safety/SafetyBootReceiver.kt:32-43`: bổ sung `catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "...", e) }` trước `finally { pendingResult.finish() }`. <!-- Updated: Validation Session 1 - apply RT#7, RT#11, RT#12 -->

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `app/src/main/java/vn/uit/healthos/feature/safety/SmsSender.kt`, `SosEventReceiver.kt`, `SosController.kt` | Modify | ~105 LoC | Guard `minSdk=29` + failover bất đồng bộ SIM 2 qua `ACTION_SMS_SENT` + `onSessionEnded()` `[RT#7, RT#11]` |
| `app/src/main/java/vn/uit/healthos/feature/safety/SosCountdownActivity.kt` & `card/EmergencyCardActivity.kt` | Modify | ~45 LoC | Back/Minimize mở `MainActivity` + `EmergencyCardActivity.openIntent()` với `FLAG_ACTIVITY_NEW_TASK` `[RT#11]` |
| `app/src/main/java/vn/uit/healthos/feature/home/HomeScreen.kt`, `card/EmergencyCardTileService.kt`, `widget/SosWidget.kt` | Modify | ~15 LoC | Cập nhật toàn bộ 4 caller sang `EmergencyCardActivity.openIntent(context)` `[RT#11]` |
| `app/src/main/java/vn/uit/healthos/MainActivity.kt` | Modify | ~35 LoC | Giữ `Column` banner lúc `LockGate.Open`, chỉ đọc không lộ PHI lúc `LockGate.Locked` `[RT#11]` |
| `app/src/main/AndroidManifest.xml` | Modify | ~6 LoC | Giữ nguyên diff `ic_stat_healthos`; chạy `lintDebug` |
| `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt` | Modify | ~40 LoC | Rethrow `TagLostException` trước `IOException` + log `techList` `[RT#12]` |
| `app/src/main/java/vn/uit/healthos/feature/safety/SafetyScreen.kt` | Modify | ~30 LoC | Reset `writingGuard` chỉ khi `!succeeded` + gọi `EmergencyCardActivity.openIntent` `[RT#11, RT#12]` |
| `app/src/main/res/values/strings_safety.xml` | Modify | ~10 LoC | Thêm chuỗi nút thu nhỏ SOS & thông báo thẻ non-NDEF rõ ràng |
| `app/src/main/java/vn/uit/healthos/feature/safety/SafetyCleanupModule.kt` | Modify | ~8 LoC | Gọi `controller.onSessionEnded()` (bỏ qua khi `event.isActive`) `[RT#11]` |
| `app/src/main/java/vn/uit/healthos/feature/meds/BootReceiver.kt` | Modify | ~8 LoC | Thêm `catch` trong `goAsync()` |
| `app/src/main/java/vn/uit/healthos/feature/safety/SafetyBootReceiver.kt` | Modify | ~8 LoC | Thêm `catch` trong `goAsync()` |

## Tasks & Steps

- [x] Nối `activeSubIds` tương thích `minSdk=29` (API 30+ `activeModemCount`, API 34+ `getSubscriptionId`, `runCatching` cho API 29–33), xếp hạng lại `resolveSmsSubscriptionId`, giữ `onParts` trước gửi, và nối failover bất đồng bộ 1 lần sang SIM 2 từ `SosEventReceiver` / `SosController` (`[RT#7]`).
- [x] Cập nhật `SosCountdownActivity.kt` cho phép Back & nút *"Thu nhỏ về ứng dụng"* (mở `MainActivity` + `finish()`) trong `SosPhase.DISPATCHING`, tạo `EmergencyCardActivity.openIntent(context)` có `FLAG_ACTIVITY_NEW_TASK` cho cả 4 caller (`HomeScreen`, `SafetyScreen`, `EmergencyCardTileService`, `SosWidget`) (`[RT#11]`).
- [x] Giữ `ActiveSosDispatchBanner` trong `Column` khi `LockGate.Open`, hiển thị banner chỉ đọc không lộ PHI khi `LockGate.Locked` trong `MainActivity.kt`, và thêm `taskAffinity=""` + `excludeFromRecents="true"` trong `AndroidManifest.xml` (`[RT#11]`).
- [x] Cứng hóa `NfcTagWriter.kt` & `SafetyScreen.kt`: bắt `RuntimeException`, rethrow `TagLostException` trước `IOException` trong `formatBlankTag` + log `tag.techList`, chỉ reset `writingGuard.set(false)` trong `finally` khi `!succeeded`, và khóa Back/Hủy trong lúc `Writing` (`[RT#12]`).
- [x] Cài đặt `SosController.onSessionEnded()` (không dừng nếu `event.value?.isActive == true`) gọi từ `SafetyCleanupModule.kt` (`[RT#11]`), và bổ sung `catch` trong `goAsync()` của `BootReceiver.kt` và `SafetyBootReceiver.kt`.
- [x] Viết đầy đủ unit tests cho Dual-SIM/eSIM fallback, SOS banner trên lock gate, NFC error mapping, và `SafetyCleanupModule.onSessionEnded()`.

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | Dual-SIM "Hỏi mỗi lần" + eSIM chỉ dữ liệu | `defaultSms=-1`, `defaultVoice=-1`, `defaultData=2` (eSIM), `activeSubIds=[1, 2]` | Chọn `subId=1` (SIM thoại/SMS) thay vì `2`; nếu SIM `1` lỗi thì thử tiếp SIM `2` | `app/src/test/.../SosDispatchLifecycleTest.kt` |
| Critical | SOS `DISPATCHING` bấm Back hoặc khóa App Lock `[RT#11]` | Chuyển từ `COUNTDOWN` sang `DISPATCHING`; kiểm tra cả `LockGate.Open` và `LockGate.Locked` | Back/Thu nhỏ trên `SosCountdownActivity` mở `MainActivity` + `finish()` không hủy SOS; khi `LockGate.Open` banner nằm trong `Column` (không đè thanh tiêu đề); khi `LockGate.Locked` chỉ hiện banner trạng thái chỉ đọc không lộ PHI trên `AppLockOverlay` | `app/src/test/.../MainActivityLockGateTest.kt` & `SosCountdownPolicyTest.kt` |
| High | Mở Shortcut/Launcher lúc đang mở `EmergencyCardActivity` | Mở `EmergencyCardActivity`, sau đó gửi Intent vào `MainActivity` (`singleTask`) | `EmergencyCardActivity` chạy trên task riêng (`taskAffinity=""`) nên không bị `CLEAR_TOP` hủy | Kiểm chứng Manifest + thực nghiệm `adb shell dumpsys activity activities` trên Pixel 8 |
| High | Chạm thẻ non-NDEF, mất sóng RF (`TagLostException`), hoặc binder ném `IllegalStateException` `[RT#12]` | `NdefFormatable.format()` ném `IOException` vs `TagLostException`; `Ndef.connect()` ném `IllegalStateException` vs ghi thành công | `IOException` → `UnsupportedTag` kèm thông báo non-NDEF/khóa; `TagLostException` → `TagLost`; `writingGuard` chỉ reset về `false` khi `!succeeded` (giữ khóa chống ghi đúp khi `Success`) | `app/src/test/.../NfcPayloadPolicyTest.kt` |
| Medium | Hết phiên (refresh 401) khi bật phát hiện ngã `[RT#11]` | Gọi `SosController.onSessionEnded()` lúc không có SOS vs lúc `event.isActive == true` | Khi không có SOS: dừng `FallDetectionService`; khi SOS đang ở `COUNTDOWN`/`DISPATCHING`: giữ nguyên không cắt ngang | `app/src/test/.../SafetyCleanupTest.kt` |

## Dependency Map (--deep)

- **Upstream**: Phase 2 (đã cập nhật `NfcPayloadPolicy.validateShareUrl` trong `NfcTagWriter.kt`).
- **Downstream**: Phase 7 cập nhật tài liệu hướng dẫn bảo vệ `docs/demo-script.md` (`C4`) về ghi đè thẻ NFC sau khi xoay QR và hành vi SOS mới.

## Verification

- `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.safety.*" --tests "vn.uit.healthos.MainActivity*"` → 100% xanh.
- `.\gradlew.bat :app:lintDebug` → 0 lỗi.
- Thực nghiệm máy thật Pixel 8: kích hoạt SOS Test → kiểm tra bấm Back khi `DISPATCHING` thấy banner trên `MainActivity`; chạm thẻ sinh viên → thấy thông báo thẻ không hỗ trợ NDEF và `logcat` in `techList`.

## Risk & Rollback

- **Rủi ro**: Đặt `taskAffinity=""` cho `SosCountdownActivity` cần đảm bảo mọi lời gọi `startActivity(SosCountdownActivity.openIntent(...))` từ `Service` hoặc `Activity` dùng `FLAG_ACTIVITY_NEW_TASK` nhất quán để không bị ngoại lệ hoặc kẹt back stack.
- **Giảm thiểu**: Kiểm tra bằng `git grep -n "SosCountdownActivity\|EmergencyCardActivity"` và đảm bảo `openIntent()` luôn gắn `FLAG_ACTIVITY_NEW_TASK`.
- **Rollback**: Khôi phục 2 thuộc tính Manifest và các file trong `feature/safety/` độc lập với các phase backend.
