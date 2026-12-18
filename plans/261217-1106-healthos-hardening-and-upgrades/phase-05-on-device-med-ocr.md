---
phase: 5
title: "Tính năng 1: Quét vỏ thuốc & đơn thuốc Offline (ML Kit OCR)"
status: completed
priority: P1
effort: "1.5d"
dependencies: [3]
---

# Phase 5: Tính năng 1 — Quét vỏ thuốc & đơn thuốc Offline (ML Kit OCR)

## Goal

Cho phép người dùng chụp vỏ hộp thuốc, vỉ thuốc hoặc đơn thuốc ngay từ màn thêm lịch uống thuốc (`MedPlanFormScreen`) để ML Kit nhận dạng văn bản 100% offline trên thiết bị và tự điền sẵn tên thuốc, hàm lượng, dạng bào chế, giờ uống và hướng dẫn.

## Thiết kế & Quyết định kỹ thuật

1. **Thư viện Edge AI đóng gói sẵn (100% Offline):**
   - Dùng `com.google.mlkit:text-recognition:16.0.1` (**bản bundled**, không dùng bản `play-services-mlkit-text-recognition` unbundled) để đảm bảo chạy ngay từ lần đầu ở chế độ Máy bay mà không phải chờ Google Play Services tải model OCR.
   - Bổ sung kiểm tra rule R8 của ML Kit trong `assembleBenchmark` để xác nhận không mất lớp JNI/native nào.
2. **Bộ phân tích nhãn thuốc thuần Kotlin (`MedLabelParser.kt`):**
   - Tách 100% khỏi Android SDK để viết unit test bảng toàn diện (nhãn tiếng Việt có dấu/rớt dấu từ ML Kit Latin và nhãn tiếng Anh).
   - Quy tắc trích xuất `ParsedMedLabel(name, strength, form, doseTimes, instructions, confidence)`:
     - **Hàm lượng (`strength`):** Regex ưu tiên `\b\d+(?:[.,]\d+)?\s*(?:mg|mcg|ug|g|ml|iu|ui|%)(?:\s*/\s*\d+(?:[.,]\d+)?\s*(?:mg|ml))?\b` (không phân biệt hoa thường; vd. `500 mg`, `5mg/5ml`, `20 mcg`).
     - **Dạng thuốc (`form`):** Chuẩn hóa bỏ dấu (tái dùng hàm bỏ dấu đ/Đ + NFD): `vien nang`/`capsule` → `"capsule"`, `siro`/`dung dich`/`hon dich`/`ong uong`/`ml` → `"liquid"`, `vien nen`/`vien bao`/`tablet`/`vien` → `"tablet"`, mặc định `"tablet"`.
     - **Khung giờ uống (`doseTimes`):** Bắt giờ tường minh (`07:00`, `8h30`, `20h`) trước; nếu không có thì bắt từ khóa buổi (`sang` → `"08:00"`, `trua` → `"12:00"`, `chieu` → `"17:00"`, `toi` → `"20:00"`) hoặc tần suất (`1 lan/ngay`/`qd` → `["08:00"]`; `2 lan/ngay`/`bid` → `["08:00","20:00"]`; `3 lan/ngay`/`tid` → `["08:00","13:00","20:00"]`).
     - **Hướng dẫn (`instructions`):** Gom cụm chỉ dẫn bữa ăn & liều (`sau an`, `truoc an`, `moi lan \d+ vien`).
     - **Tên thuốc (`name`):** Chọn dòng nổi bật nhất không thuộc danh sách nhiễu hành chính (`nha thuoc`, `don thuoc`, `benh vien`, `bac si`, `so dk`, `sdk`, `nsx`, `hsd`, `han dung`, số điện thoại, ngày tháng), cắt phần hàm lượng dư ở cuối để không lặp với ô `strength`.
3. **Luồng quét & Quyền riêng tư:**
   - Thêm nút nổi bật `"Quét vỏ thuốc / đơn thuốc"` ở đầu `MedPlanFormScreen.kt` (hỗ trợ cả chụp nhanh bằng CameraX lẫn chọn ảnh từ Thư viện).
   - `MedLabelScanner.kt` & `ImageDownscaler.kt` `[RT#15]`: Bổ sung hàm `decodeUprightBitmap(context, uri, maxDimension = 1600): Bitmap?` vào `feature/meals/ImageDownscaler.kt` (cạnh `downscaleToJpegBytes` 1280px hiện có) để xoay EXIF & giải mã trực tiếp `Bitmap` 1600px sắc nét cho `InputImage.fromBitmap(...)` → chạy `TextRecognizer` trên `Dispatchers.Default` → xóa tệp ảnh tạm trong `finally` ngay sau khi trích xuất (văn bản OCR không bao giờ rời máy hay ghi log).
   - Điền sẵn kết quả vào `MedPlanFormState` kèm một `GlassBanner` tóm tắt (*"Đã điền từ nhãn thuốc — hãy kiểm tra lại trước khi lưu"*); người dùng luôn rà soát/chỉnh sửa trước khi tạo `AlarmManager` exact alarm.
   - Tách sẵn hàm `scanUri(uri: Uri)` trên `MedLabelScanner` / `MedsViewModel` để Phase 9 (Share Target) tái sử dụng trực tiếp mà không nhân đôi code.

## Files to Create / Modify

- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts` (`com.google.mlkit:text-recognition:16.0.1`)
- Create: `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelParser.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelScanner.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelScanSheet.kt` (CameraX preview + nút chọn ảnh thư viện)
- Modify: `app/src/main/java/vn/uit/healthos/feature/meals/ImageDownscaler.kt` (`decodeUprightBitmap` 1600px `[RT#15]`)
- Modify: `app/src/main/java/vn/uit/healthos/feature/meds/MedPlanFormScreen.kt`, `MedsViewModel.kt`, `MedsGraph.kt`
- Modify: `app/src/main/res/values/strings_meds.xml`
- Create test: `app/src/test/java/vn/uit/healthos/feature/meds/ocr/MedLabelParserTest.kt`

## Tasks & Steps

- [x] Khai báo dependency `com.google.mlkit:text-recognition:16.0.1` trong `libs.versions.toml` và `app/build.gradle.kts`.
- [x] Viết `MedLabelParser` thuần Kotlin + `MedLabelParserTest` (tối thiểu 15 test case: vỉ thuốc Việt/Anh, đơn thuốc nhiều dòng, chữ rớt dấu, hàm lượng ghép `mg/ml`, dòng nhiễu NSX/HSD/Nhà thuốc, văn bản rỗng).
- [x] Bổ sung `decodeUprightBitmap(context, uri, maxDimension = 1600)` vào `ImageDownscaler.kt` `[RT#15]` và viết `MedLabelScanner` đóng `TextRecognizer` + xóa ảnh tạm trong `finally`.
- [x] Dựng `MedLabelScanSheet` (CameraX + Gallery picker) và nối vào `MedPlanFormScreen` + `MedsViewModel` (giữ trạng thái banner rà soát, không tự động submit form).
- [x] Kiểm chứng đóng gói R8 với `:app:assembleBenchmark`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → `MedLabelParserTest` xanh 100%.
- `.\gradlew :app:assembleBenchmark` → build thành công, không lỗi R8 với ML Kit.
- Thử thực tế ở Chế độ máy bay trên Pixel 8: chụp hộp Paracetamol/Metformin hoặc đơn thuốc → form điền đúng tên, hàm lượng, giờ uống trong < 1 giây.
