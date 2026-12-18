---
phase: 9
title: "Tính năng 5: App Shortcuts, Share Target an toàn & Predictive Back"
status: completed
priority: P2
effort: "1d"
dependencies: [3, 5, 8]
---

# Phase 9: Tính năng 5 — App Shortcuts, Share Target an toàn & Predictive Back

## Goal

Hoàn thiện tích hợp chuẩn hệ điều hành Android 15/16 trên Pixel 8: 3 lối tắt launcher (App Shortcuts), nhận chia sẻ ảnh từ Thư viện/Zalo có phòng thủ Confused Deputy (Share Target), và bật Predictive Back an toàn.

## Thiết kế & Quyết định kỹ thuật

1. **Launcher App Shortcuts (`res/xml/shortcuts.xml`):**
   - Khai báo `<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />` trên `MainActivity` trong `AndroidManifest.xml`.
   - 3 static shortcuts khi nhấn giữ biểu tượng HealthOS ngoài màn hình chính:
     1. `shortcut_meal_snap` (*"Chụp bữa ăn"*) → `WidgetIntents.Destination.MEAL_SNAP`.
     2. `shortcut_ppg` (*"Đo nhịp tim"*) → `WidgetIntents.Destination.PPG`.
     3. `shortcut_safety` (*"An toàn & SOS"*) → `WidgetIntents.Destination.SAFETY` (mở `SafetyRoute` an toàn — **tuyệt đối không tự kích hoạt đếm ngược SOS 5s** khi người dùng chạm nhầm shortcut trong túi quần!).
   - **Chống vượt qua App Lock lúc Warm-Start & Chống nhân đôi `MainActivity` `[RT#6]`:**
     - Đặt `android:launchMode="singleTask"` cho `MainActivity` trong `AndroidManifest.xml:49-54` **và** dùng trampoline `ShareTargetActivity` (`noHistory="true"`, `excludeFromRecents="true"`) chuyển tiếp `ACTION_SEND` `image/*` đã kiểm định bằng `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP` để cả static shortcuts lẫn ảnh chia sẻ từ Photos/Zalo luôn quay về đúng một `MainActivity` duy nhất, không kẹt HealthOS trong task của Zalo và không đẻ thêm task thứ 2 dùng chung `ColdStartLock`. <!-- Updated: Validation Session 1 - reconcile prose with Tasks: use both ShareTargetActivity trampoline and MainActivity singleTask -->
     - Lưu `pendingWidgetRoute`, `pendingBreathingRequest`, và đường dẫn ảnh chia sẻ tạm trong Activity-scoped `ViewModel` (`SavedStateHandle`) để sống sót qua xoay màn hình (`savedInstanceState != null`).
     - Tại `MainActivity.kt:198`, **khóa cứng `pendingRoute = if (gate == LockGate.Open) pendingRoute else null`** để khi app warm-start sau `AppLockOverlay` (`navHostComposed == true`), shortcut/widget không bao giờ điều hướng ngầm trước khi mở khóa sinh trắc học.
     - Trong `AppNavHost.kt:242-248`, tách rõ tab top-level (`MealsRoute`, `ChatRoute`, `MedsRoute`, `HomeRoute`) khỏi màn đẩy (`PpgRoute`, `SafetyRoute` — đẩy thẳng không dùng `saveState/restoreState`), và luôn đặt tab cha (`MealsRoute` / `MedsRoute`) lên back stack trước khi vào màn con (`SnapDestination`, `MedPlanFormDestination` đổi từ `private` sang `internal`/public).
2. **Android Share Target (`Intent.ACTION_SEND` `image/*`) chống tấn công Confused Deputy & hỗ trợ `pipe:`/`memfd:` `[RT#6]`:**
   - Nhận `android.intent.action.SEND` + `CATEGORY_DEFAULT` + `mimeType="image/*"` qua trampoline `ShareTargetActivity` (`noHistory="true"`, `excludeFromRecents="true"`) rồi chuyển tiếp sang `MainActivity` (`launchMode="singleTask"`). <!-- Updated: Validation Session 1 - reconcile ShareTargetActivity trampoline forwarding to singleTask MainActivity -->
   - Tạo `core/ui/IncomingSharedImage.kt` (hàm kiểm định chính sách thuần tách riêng để unit test):
     - **Phòng thủ Confused Deputy tương thích Android 14–16:** (a) **Từ chối vô điều kiện mọi URI có `uri.scheme != ContentResolver.SCHEME_CONTENT`** (chặn hoàn toàn `file://`); (b) Tra `PackageManager.resolveContentProvider(uri.authority, 0)` và **từ chối nếu `providerInfo.applicationInfo.uid == Process.myUid()`** (chặn tự đọc lại `FileProvider` Phase 7); (c) Sau khi mở FD bằng `contentResolver.openFileDescriptor(uri, "r")`, kiểm tra **`Os.fstat(pfd.fileDescriptor).st_uid != Process.myUid()`** (chặn tuyệt đối mọi tệp thuộc UID HealthOS bất kể symlink `/data/data`, `/data/user/0`, `deviceProtectedDataDir` hay `cacheDir/api_image_cache`, đồng thời **vẫn cho phép luồng `pipe:`/`memfd:` hợp lệ từ Google Photos/Zalo trên Android 14–16**!).
     - Kiểm tra kích thước đọc tối đa `<= 10 MiB` và kiểm tra magic bytes đầu tệp (`JPEG`, `PNG`, `WEBP`).
     - Sao chép vào tệp tạm riêng `cacheDir/shared/shared_<uuid>.img` (đăng ký `object : UserDataCleanup` cài cả `clear()` và `onSessionEnded()` xóa sạch, tự xóa sau khi tiêu thụ), rồi xóa sạch `EXTRA_STREAM`, `intent.clipData = null`, và đặt `intent.action = Intent.ACTION_MAIN`.
   - Khi app mở khóa (`LockGate.Open`) và đã đăng nhập (`SessionBootstrapState.READY`), hiện `GlassDialog` gọn hỏi đích xử lý ảnh vừa chia sẻ:
     1. *"Phân tích dinh dưỡng bữa ăn"* → mở `MealsRoute` → `SnapDestination` nạp thẳng vào `MealsViewModel.analyzeSharedImage`.
     2. *"Quét nhãn thuốc tạo lịch uống"* → mở `MedsRoute` → `MedPlanFormDestination` (đổi visibility từ `private` ở `MedsGraph.kt:18`), gọi `MedLabelScanner` từ Phase 5 và điền sẵn form.
     3. *"Đính kèm hỏi Bác sĩ AI"* → mở `ChatRoute` và **xếp hàng URI đính kèm chờ trong `ChatViewModel` cho tới khi `conversationId != null` rồi mới tự động gọi `attachPhoto()`** (tránh rớt ảnh tại `ChatViewModel.kt:205` lúc cold start, chỉ xóa file tạm sau khi upload xong).
3. **Predictive Back (`android:enableOnBackInvokedCallback="true"`):**
   - Bật `android:enableOnBackInvokedCallback="true"` trên thẻ `<application>` trong `AndroidManifest.xml` (chỉ thực hiện sau khi Phase 3 đã cài `BackHandler` cho `SosCountdownActivity`).
   - Kiểm tra đồng nhất toàn bộ `BackHandler` đang có (`AppLockOverlay`, `GlassRoot` modal/popover, `SosCountdownActivity`, `BreathingSheet`, `NavHost`).

## Files to Create / Modify

- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/shortcuts.xml`
- Create: `app/src/main/java/vn/uit/healthos/core/ui/IncomingSharedImage.kt`, `ShareTargetActivity.kt` (trampoline `noHistory="true"` `[RT#6]`)
- Modify: `app/src/main/java/vn/uit/healthos/feature/widget/WidgetIntents.kt`
- Modify: `app/src/main/java/vn/uit/healthos/MainActivity.kt`, `navigation/AppNavHost.kt`, `navigation/Destinations.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/meals/MealsViewModel.kt`, `MealsGraph.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/meds/MedsViewModel.kt`, `MedsGraph.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/chat/ChatViewModel.kt`, `ChatGraph.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Create tests: `IncomingSharedImagePolicyTest.kt`, cập nhật `WidgetIntentsTest.kt`

## Tasks & Steps

- [x] Tạo `res/xml/shortcuts.xml`, gắn `<meta-data android:name="android.app.shortcuts">`, đặt `launchMode="singleTask"` trên `MainActivity`, lưu pending routes/share trong `ViewModel`/`SavedStateHandle`, khóa `pendingRoute` sau `LockGate.Open`, và mở rộng `WidgetIntents.Destination` (`PPG`, `SAFETY` — `BREATHING` đã thêm ở Phase 8) qua `MainActivity` + `AppNavHost` (tách tab vs màn đẩy) `[RT#6]`.
- [x] Thêm `ShareTargetActivity` (`noHistory="true"`) nhận `ACTION_SEND` `image/*` và viết `IncomingSharedImage` với cơ chế chặn Confused Deputy (`scheme == SCHEME_CONTENT` + chặn authority cùng UID + `Os.fstat(fd).st_uid != Process.myUid()` + magic-byte + giới hạn 10 MiB + `object : UserDataCleanup` cho cả `clear()`/`onSessionEnded()`) `[RT#6]`.
- [x] Viết `IncomingSharedImagePolicyTest` kiểm tra từ chối `file://`, tự-authority `FileProvider`, UID HealthOS, tệp không phải ảnh, tệp > 10 MiB, và cho phép stream `content://` hợp lệ.
- [x] Dựng `GlassDialog` chọn đích sau khi mở khóa (Bữa ăn qua `MealsRoute -> SnapDestination` / Nhãn thuốc OCR qua `MedsRoute -> MedPlanFormDestination` / Bác sĩ AI xếp hàng chờ `conversationId != null` trong `ChatViewModel`) `[RT#6]`.
- [x] Bật `android:enableOnBackInvokedCallback="true"` và xác minh mọi `BackHandler`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → pass toàn bộ test.
- Thử trên Pixel 8:
  1. Nhấn giữ icon HealthOS → thấy 3 shortcut, chạm *Đo nhịp tim* khi App Lock bật → hỏi sinh trắc học trước rồi mới mở PPG.
  2. Mở Google Photos chọn ảnh món phở hoặc hộp thuốc → bấm *Chia sẻ → HealthOS* → hộp thoại 3 lựa chọn bật ra và chuyển đúng màn hình với ảnh đã nạp sẵn.
  3. Vuốt cạnh màn hình xem hiệu ứng Predictive Back mượt mà; vuốt Back trên `SosCountdownActivity` vẫn hủy SOS an toàn.
