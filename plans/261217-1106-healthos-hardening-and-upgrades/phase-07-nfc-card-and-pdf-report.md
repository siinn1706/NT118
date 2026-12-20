---
phase: 7
title: "Tính năng 3: Ghi thẻ NFC khẩn cấp & PDF tóm tắt khám bệnh"
status: completed
priority: P2
effort: "1.5d"
dependencies: [1, 3]
---

# Phase 7: Tính năng 3 — Ghi thẻ NFC khẩn cấp & PDF tóm tắt khám bệnh

## Goal

Bổ sung khả năng ghi liên kết Thẻ Y tế Khẩn cấp vào sticker/thẻ NFC bằng 1 chạm ngay trên `SafetyScreen`, và xuất Báo cáo Tóm tắt Sức khỏe PDF (online WeasyPrint + offline `PdfDocument`) chia sẻ qua Android Sharesheet / In ngay từ `MeScreen`.

## Thiết kế & Quyết định kỹ thuật

### 3A. Ghi thẻ NFC Y tế Khẩn cấp (`feature/safety/card/NfcTagWriter.kt`)
1. **Manifest & Phần cứng tùy chọn:**
   - Thêm `<uses-permission android:name="android.permission.NFC" />` và `<uses-feature android:name="android.hardware.nfc" android:required="false" />` vào `AndroidManifest.xml`.
   - **Không** đăng ký `<intent-filter>` bắt `NDEF_DISCOVERED` trên `MainActivity` để không tranh giành thẻ NFC khi người dùng không mở hộp thoại ghi.
2. **An toàn vòng đời bằng `NfcAdapter.enableReaderMode`:**
   - Trên `SafetyScreen.kt`, ngay dưới thẻ QR (chỉ bật khi `state.local.shareUrl` tồn tại và chưa hết hạn): thêm nút phụ `"Ghi vào thẻ NFC"`.
   - Kiểm tra `NfcAdapter.getDefaultAdapter(context)`:
     - `null` → thông báo *"Thiết bị không hỗ trợ NFC"*.
     - `!isEnabled` → hộp thoại mời mở nhanh `Settings.ACTION_NFC_SETTINGS`.
   - Khi mở `GlassDialog` *"Đưa thẻ NFC sát mặt lưng điện thoại..."*, kích hoạt `adapter.enableReaderMode(activity, callback, FLAG_READER_NFC_A or FLAG_READER_NFC_B or FLAG_READER_NFC_F or FLAG_READER_NFC_V, null)` trong `DisposableEffect` + `LifecycleEventEffect(ON_PAUSE)` để **luôn** gọi `adapter.disableReaderMode(activity)` khi đóng dialog hoặc rời màn hình.
   - `NfcTagWriter`: Xây `NdefMessage(NdefRecord.createUri(shareUrl))` trên `Dispatchers.IO`; hỗ trợ cả thẻ `Ndef` (kiểm tra `isWritable` và `maxSize >= byteSize`, trả thông báo lỗi tiếng Việt rõ ràng nếu thẻ bị khóa chỉ đọc hoặc thiếu dung lượng) lẫn thẻ trắng `NdefFormatable`. Phát rung xác nhận khi ghi thành công.
   - Không ghi khóa cứng vĩnh viễn (`makeReadOnly`) để người dùng có thể ghi đè khi xoay vòng mã QR khẩn cấp mới!

### 3B. Báo cáo Tóm tắt Sức khỏe PDF 1 chạm (`feature/profile/report/`)
1. **FileProvider & Dọn rác bảo mật chống rò rỉ URI chéo tài khoản `[RT#14]`:**
   - Khai báo `androidx.core.content.FileProvider` (`authorities="${applicationId}.fileprovider"`, `exported="false"`, `grantUriPermissions="true"`) với `app/src/main/res/xml/file_paths.xml` chỉ chia sẻ `<cache-path name="reports" path="reports/" />`.
   - **Thư mục con UUID ngẫu nhiên & thu hồi URI grant:** Mỗi lần xuất ghi tệp vào đường dẫn duy nhất `cacheDir/reports/<uuid>/healthos-summary-<period>-<date>.pdf` (không bao giờ tái dùng URI giữa các lần xuất hay giữa User A và User B), lưu danh sách URI vừa cấp quyền để gọi `context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)`, và đăng ký một `object : UserDataCleanup` tường minh cài **cả hai `clear()` lẫn `onSessionEnded()`** để thu hồi grant + xóa sạch `cacheDir/reports/` khi đăng xuất, đổi tài khoản, **và cả khi phiên hết hạn**.
2. **Kiến trúc Hybrid Online + Offline Fallback (chống rủi ro demo mất mạng):**
   - Thêm API client `ReportsApi` (`POST v1/reports/export-pdf`, `GET v1/reports/export-pdf/{id}`, `GET v1/reports/export-pdf/{id}/file` trả `ResponseBody`, đã được Phase 1 thêm trên backend để hoạt động qua Cloudflare Tunnel).
   - **Đường Online:** Yêu cầu xuất PDF (`7d` hoặc `30d`) → poll có giới hạn tối đa **6 giây** (backoff 1s → 1.5s → 2s) → tải binary PDF vào `cacheDir/reports/<uuid>/healthos-summary-<period>-<date>.pdf`. <!-- Updated: Validation Session 1 - cap online WeasyPrint poll timeout at 6s before instant local PDF fallback -->
   - **Đường Offline / Fallback (`LocalClinicalPdfRenderer.kt`):** Nếu không có mạng, backend lỗi, hoặc Celery WeasyPrint quá **6 giây** chưa xong, tự động rơi ngay sang dựng tệp PDF A4 1 trang sắc nét ngay trên thiết bị (`< 0.5s`) bằng `android.graphics.pdf.PdfDocument` với font nhúng `Be Vietnam Pro` (`res/font/`), tổng hợp dữ liệu thực từ Room (`ProfileRepository` + `SafetyPreferences` nhóm máu/dị ứng/bệnh nền + trung bình bước/nước/calo 7 ngày + tỷ lệ tuân thủ & danh sách thuốc đang dùng + các lần đo nhịp tim PPG gần nhất + dòng miễn trừ y khoa).
   - **Chia sẻ & In:** Thêm 1 dòng `"Xuất báo cáo sức khỏe (PDF)"` trong `MeScreen.kt` → mở `GlassDialog` chọn `7 ngày` hoặc `30 ngày` → hoàn tất hiện 2 nút **Chia sẻ** (`Intent.ACTION_SEND`, `application/pdf`, `FLAG_GRANT_READ_URI_PERMISSION`) và **In / Lưu PDF** (`PrintManager` với `PrintDocumentAdapter`).

## Files to Create / Modify

- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/file_paths.xml`
- Create: `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/safety/SafetyScreen.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/profile/report/ReportsApi.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/profile/report/HealthReportPdfExporter.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/profile/report/LocalClinicalPdfRenderer.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/profile/report/PdfPrintAdapter.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/profile/MeScreen.kt`, `ProfileViewModel.kt`
- Modify: `app/src/main/res/values/strings_safety.xml`, `strings_profile.xml`
- Create tests: `NfcPayloadPolicyTest.kt`, `LocalClinicalPdfModelTest.kt`

## Tasks & Steps

- [x] Khai báo quyền NFC (`required="false"`) và `FileProvider` + `res/xml/file_paths.xml` trong `AndroidManifest.xml`.
- [x] Viết `NfcTagWriter` (`Ndef` + `NdefFormatable`, kiểm tra dung lượng/khóa ghi, không gọi `makeReadOnly`) + `NfcPayloadPolicyTest`, tích hợp hộp thoại `enableReaderMode` vào `SafetyScreen.kt`.
- [x] Viết `ReportsApi`, `HealthReportPdfExporter` (online proxy stream + fallback tối đa 6s sang local renderer `< 0.5s` + lưu trong `cacheDir/reports/<uuid>/...` + `object : UserDataCleanup` cài cả `clear()` và `onSessionEnded()` kèm `revokeUriPermission` `[RT#14]`). <!-- Updated: Validation Session 1 - 6s online poll cap -->
- [x] Viết `LocalClinicalPdfRenderer` (A4 `PdfDocument` dùng `Be Vietnam Pro`) + `PdfPrintAdapter` + `LocalClinicalPdfModelTest`.
- [x] Thêm dòng `"Xuất báo cáo sức khỏe (PDF)"` cùng hộp thoại chọn 7/30 ngày và nút Chia sẻ / In vào `MeScreen.kt`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → pass toàn bộ test mới & cũ.
- Thử thực tế trên Pixel 8:
  1. Bấm `"Ghi vào thẻ NFC"`, chạm sticker NTAG215/216 → báo thành công; lấy máy thứ hai chạm sticker → mở thẳng trang `https://app.<domain>/e/{token}`.
  2. Bấm `"Xuất báo cáo sức khỏe (PDF)"` cả lúc có mạng lẫn lúc bật Chế độ máy bay → mở Android Sharesheet gửi/xem PDF tiếng Việt không lỗi font, và khi đăng xuất `cacheDir/reports/` bị xóa sạch.
