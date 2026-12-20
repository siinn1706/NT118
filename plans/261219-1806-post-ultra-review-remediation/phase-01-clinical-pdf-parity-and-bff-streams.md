---
phase: 1
title: "Server Clinical PDF Parity & Web BFF Streaming Proxies"
status: pending
priority: P1
effort: "1.5d"
dependencies: []
---

# Phase 1: Server Clinical PDF Parity & Web BFF Streaming Proxies

## Goal

Đưa báo cáo PDF WeasyPrint trên server đạt độ chính xác lâm sàng và bản địa hóa tương đương `LocalClinicalPdfRenderer` trên Android (`U1`), đồng thời thay toàn bộ 4 luồng tải presigned URL nội bộ `http://minio:9000` trên Web BFF (`U3`) và chuẩn hóa proxy ảnh chat `get_chat_attachment` (`U19`).

## Findings Addressed

- **`U1` (Critical)**: `server/backend/app/services/insights.py:67-76, 424-731`, `server/backend/app/tasks/report_pdf.py:84-140`, `server/backend/app/templates/reports/i18n.py:29-95`, `server/backend/app/templates/reports/health-report.html.j2:91-155`, `app/src/main/java/vn/uit/healthos/feature/profile/report/HealthReportPdfExporter.kt:355-366` — PDF server in mã enum thô (`VITALS`, `STEPS_LOW`, `MEDICATION_ADHERENCE_LOW`), đơn vị `"gio"`, mốc UTC thô, thiếu thông tin bệnh nhân/khẩn cấp/nước uống/thuốc, bị Android truyền `includeSensitive = false` cắt mục thuốc, tính tuân thủ thuốc sai gấp 7–30 lần do mảng đệm `0` từ `Reminder.done`, in `0 bpm`/`0 kg/m2` khi trống dữ liệu, và chờ `_get_report_ai_summary()` không được render.
- **`U3` (High)**: `server/frontend/src/components/dashboard/reports/PdfDownloadHandler.tsx:36-49`, `server/frontend/src/app/[locale]/(app)/dashboard/settings/page.tsx:298-308`, `server/backend/app/api/v1/endpoints/reports.py:365`, `users.py:385`, `services/appointment_assets.py:225-236`, `services/prescription_assets.py:182-194` — 4 luồng tải Web BFF trả URL `http://minio:9000/...` không phân giải được qua Cloudflare Tunnel.
- **`U19` (Medium)**: `server/backend/app/api/v1/endpoints/conversations.py:321-332, 439-453` — `get_chat_attachment` tự gọi boto3 làm rò `500` thay vì `503 STORAGE_UNAVAILABLE`, bỏ qua kẹp MIME `CHAT_IMAGE_ALLOWED_MIME_TYPES` và thiếu `X-Content-Type-Options: nosniff`.

## Thiết kế & Quyết định kỹ thuật

### 1. Đồng bộ PDF WeasyPrint với `LocalClinicalPdfRenderer` (`U1`)
1. **Loại bỏ cuộc gọi LLM thừa trong Celery PDF worker**:
   - Thêm tham số tùy chọn `include_ai_summary: bool = True` vào `insight_svc.get_health_report(db, user, period, include_ai_summary=True)` trong `server/backend/app/services/insights.py` (giữ mặc định `True` để không phá vỡ REST `GET /v1/reports/health`).
   - Trong `server/backend/app/tasks/report_pdf.py:_build_snapshot_async`, gọi `insight_svc.get_health_report(db, user, period, include_ai_summary=False)` để render PDF hoàn tất trong `< 1.5s`, nằm gọn trong ngưỡng poll 6 giây của Android.
2. **Sửa công thức tuân thủ thuốc và chỉ số rỗng trong `insights.py`**:
   - Truy vấn `MedicationPlan` đang hoạt động và `ReminderOccurrence` trong cửa sổ `period` (fallback sang `Reminder` chỉ khi người dùng chưa có `MedicationPlan`/`ReminderOccurrence`). Tính tỷ lệ tuân thủ theo đúng số liều đã lên lịch (`taken / scheduled * 100`) và chỉ đưa các ngày có lịch thực tế vào chuỗi tính `_safe_stats`, tuyệt đối không đệm `N - 1` phần tử `0` để tránh làm 100% thành `14.29%` (7 ngày) hoặc `3.33%` (30 ngày).
   - Bổ sung trường cờ `has_data: bool` (hoặc giữ `stats` là `None`/đánh dấu `sample_count = len(values)`) cho từng section; khi `sample_count == 0`, template PDF hiển thị `"Không có dữ liệu"` (`vi`) / `"No data"` (`en`) thay vì `0 bpm` / `0 kcal` / `0 giờ` / `0 kg/m2`.
   - Khi chưa có dòng `HealthMetric(BMI)` hoặc `HealthMetric(WEIGHT_KG)` trong kỳ, fallback tính BMI từ `user.profile.weight_kg` và `user.profile.height_cm` (giống `LocalClinicalPdfRenderer`).
   - Truy vấn thêm tổng lượng nước uống (`HYDRATION_ML`) trong kỳ để đưa vào snapshot PDF.
3. **Bản địa hóa hoàn chỉnh & bổ sung khối lâm sàng trong `i18n.py`, `report_pdf.py`, `health-report.html.j2`**:
   - Trong `server/backend/app/templates/reports/i18n.py`, bổ sung các bảng dịch `vi`/`en` cho:
     - `summary_labels` (`VITALS`, `NUTRITION`, `ACTIVITY`, `SLEEP`, `BMI`, `MEDICATION`)
     - `metric_labels` (`HEART_RATE`, `STEPS`, `CALORIES`, `SLEEP`, `BMI`, `MEDICATION`, ...)
     - `alert_messages` (`HEART_RATE_HIGH`, `CALORIE_HIGH`, `STEPS_LOW`, `SLEEP_LOW`, `BMI_OVERWEIGHT`, `MEDICATION_ADHERENCE_LOW`, ...)
     - `unit_labels` (`gio` → `"giờ"` / `"h"`, `steps` → `"bước"` / `"steps"`, `bpm`, `kcal`, `kg/m²`, `ml`, `%`)
     - `no_data_label` (`"Không có dữ liệu"` / `"No data"`).
   - Định dạng `generated_at` sang múi giờ `Asia/Ho_Chi_Minh` (`dd/MM/yyyy HH:mm`, ví dụ `19/12/2026 22:45`) thay vì ISO UTC micro-giây.
   - Trong `report_pdf.py:_build_snapshot_async`, nạp thêm hồ sơ bệnh nhân cơ bản (`UserProfile`: họ tên, ngày sinh, giới tính, chiều cao, cân nặng), và **chỉ khi `params.include_sensitive` là `True`** (`[RT#1]`) mới nạp/hiển thị khối thông tin nhạy cảm (`EmergencyProfile`: nhóm máu, dị ứng/NKDA, bệnh nền, danh sách liên hệ khẩn cấp ICE) cùng danh sách thuốc đang dùng (`MedicationPlan`: tên, hàm lượng, dạng bào chế, khung giờ uống — đồng thời kiểm tra thêm `"medication" in params.sections`) đưa vào context `clinical_header` cho `health-report.html.j2` để bảo toàn tuyệt đối lựa chọn ẩn dữ liệu nhạy cảm trên Web (`ExportPdfDialog.tsx:70-115`).
   - Truyền một `url_fetcher` từ chối mọi giao thức mạng/tệp cục bộ (`http://`, `https://`, `file://`) vào `weasyprint.HTML(string=html, url_fetcher=_deny_all_url_fetcher)` trong `report_pdf.py:61` (`[RT#1]`) để chặn hoàn toàn bề mặt SSRF/đọc tệp cục bộ từ container `queue-worker`.
   - Trong `app/src/main/java/vn/uit/healthos/feature/profile/report/HealthReportPdfExporter.kt:333-342`, truyền `includeSensitive = true` khi người dùng chủ động xuất báo cáo tóm tắt khám bệnh 1 chạm (quyết định khuyến nghị đã chốt; đồng thời rà soát/cập nhật khẳng định tại `LocalClinicalPdfModelTest.kt:288` `[RT#2]`). <!-- Updated: Validation Session 1 - gate clinical_header behind include_sensitive and sandbox WeasyPrint url_fetcher -->

### 2. Proxy Stream Nhị Phân `/file` Cho 4 Luồng Web BFF (`U3`) `[RT#2]`
1. **Giữ `X-Content-Type-Options: nosniff` tại tầng proxy BFF (`[RT#2]`)**: Thêm `"x-content-type-options"` vào `BINARY_SAFE_RESPONSE_HEADERS` trong `server/frontend/src/lib/core-api-proxy.ts:498-516` (và đặt mặc định `"nosniff"` trong `pickBinaryHeaders`) để mọi route stream nhị phân (`coreFetchStream(..., { binary: true })`) đều giữ trọn `nosniff` xuyên tầng.
2. **Web PDF Report**: Giữ nguyên Core `GET /v1/reports/export-pdf/{request_id}/file`, tạo mới BFF route `server/frontend/src/app/api/v1/reports/export-pdf/[requestId]/file/route.ts` dùng `coreFetchStream(..., { method: "GET", binary: true })`, và cập nhật `PdfDownloadHandler.tsx` tải/mở trực tiếp `/api/v1/reports/export-pdf/${requestId}/file` thay vì `/download`.
3. **Account GDPR/PHI Data Export (`[RT#2]`)**: Thêm Core endpoint `GET /v1/users/me/export/{request_id}/file` trong `server/backend/app/api/v1/endpoints/users.py` (dùng `asyncio.to_thread(read_object_with_meta, ...)`, bắt `FileNotFoundError → 404` và `RuntimeError → 503 STORAGE_UNAVAILABLE`, kiểm tra chủ sở hữu, `status == "completed"`, chưa hết hạn, `media_type="application/gzip"`, `X-Content-Type-Options: nosniff`, `Content-Disposition: attachment; filename="healthos-export-{req.id}.tar.gz"` khớp đúng định dạng tarball `.tar.gz` từ `tasks/data_export.py:279`), tạo BFF route `server/frontend/src/app/api/v1/users/me/export/[requestId]/file/route.ts`, và cập nhật `settings/page.tsx` chuyển sang `/file`.
4. **Appointment & Prescription Assets (`[RT#2]`)**: Thêm Core endpoints `GET /v1/appointments/{appointment_id}/assets/{asset_id}/file` trong `server/backend/app/api/v1/endpoints/appointment_assets.py` và `GET /v1/appointments/{appointment_id}/prescription/assets/{asset_id}/file` trong `server/backend/app/api/v1/endpoints/prescriptions.py` (dùng `asyncio.to_thread(read_object_with_meta, ...)`, bắt `FileNotFoundError → 404` và `RuntimeError → 503`, kiểm tra quyền sở hữu lịch hẹn và kẹp MIME an toàn `image/jpeg`, `image/png`, `image/webp`, `application/pdf`, fallback `application/octet-stream` + `Content-Disposition: attachment`, luôn kèm `X-Content-Type-Options: nosniff`); tạo BFF routes `/file/route.ts` tương ứng và cập nhật các component frontend đang gọi `/url`.
5. Đồng bộ toàn bộ endpoint Core mới vào `server/contracts/openapi/core-api.yaml` để `test_openapi_no_drift.py` xanh 100%.

### 3. Chuẩn hóa `get_chat_attachment` (`U19`) `[RT#2]`
- Trong `server/backend/app/api/v1/endpoints/conversations.py:321-332, 439-453`, xóa helper `_read_storage_object_with_meta` tự viết và tái dùng `asyncio.to_thread(read_object_with_meta, bucket, key)` (import `read_object_with_meta` tại module level trong `conversations.py`), bắt `FileNotFoundError` → `404 CHAT_ATTACHMENT_NOT_FOUND` và `RuntimeError` → `503 STORAGE_UNAVAILABLE` (khớp `reports.py:436-447`); đồng thời cập nhật 3 test tại `server/backend/tests/api/v1/test_conversations_upload_image.py:178, 211, 252` để monkeypatch `conv_ep.read_object_with_meta`.
- Kẹp `media_type` theo đúng `CHAT_IMAGE_ALLOWED_MIME_TYPES` hiện hành (`frozenset({"image/jpeg", "image/png", "image/webp"})`, không bổ sung `image/gif` để nhất quán với `conversations.py:94` và BFF regex `route.ts:15`); nếu ngoài danh sách thì dùng `application/octet-stream` kèm `Content-Disposition: attachment`, luôn gắn `X-Content-Type-Options: nosniff` và `Cache-Control: private, max-age=300`.

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `server/backend/app/services/insights.py` | Modify | ~120 LoC | Cập nhật/thêm unit test báo cáo sức khỏe & tuân thủ thuốc |
| `server/backend/app/tasks/report_pdf.py` | Modify | ~70 LoC | Thêm test snapshot PDF bỏ AI summary + nạp hồ sơ lâm sàng |
| `server/backend/app/templates/reports/i18n.py` | Modify | ~90 LoC | Thêm test kiểm tra không còn key thô `VITALS`/`STEPS_LOW`/`gio` |
| `server/backend/app/templates/reports/health-report.html.j2` | Modify | ~110 LoC | Test render HTML với dữ liệu đầy đủ và dữ liệu rỗng (`Không có dữ liệu`) |
| `app/src/main/java/vn/uit/healthos/feature/profile/report/HealthReportPdfExporter.kt` | Modify | ~5 LoC | Cập nhật `LocalClinicalPdfModelTest.kt:288` xác nhận `includeSensitive = true` `[RT#2]` |
| `server/backend/app/api/v1/endpoints/users.py` | Modify | ~65 LoC | Thêm test `/v1/users/me/export/{id}/file` (`application/gzip`, `.tar.gz`, 200/403/404/410/503) `[RT#2]` |
| `server/backend/app/api/v1/endpoints/appointment_assets.py` & `prescriptions.py` | Modify | ~90 LoC | Thêm test `/assets/{id}/file` và `/prescription/assets/{id}/file` `[RT#2]` |
| `server/backend/app/api/v1/endpoints/conversations.py` & `tests/api/v1/test_conversations_upload_image.py` | Modify | ~55 LoC | Bắt `FileNotFoundError→404`/`RuntimeError→503`, cập nhật 3 mock `read_object_with_meta` `[RT#2]` |
| `server/frontend/src/lib/core-api-proxy.ts` | Modify | ~6 LoC | Thêm `"x-content-type-options"` vào `BINARY_SAFE_RESPONSE_HEADERS` `[RT#2]` |
| `server/frontend/src/app/api/v1/reports/export-pdf/[requestId]/file/route.ts` | Create | ~30 LoC | BFF stream route test / `test_bff_route_mapping.py` |
| `server/frontend/src/app/api/v1/users/me/export/[requestId]/file/route.ts` | Create | ~30 LoC | BFF stream route test |
| `server/frontend/src/app/api/v1/appointments/[id]/assets/[assetId]/file/route.ts` | Create | ~30 LoC | BFF stream route test |
| `server/frontend/src/app/api/v1/appointments/[id]/prescription/assets/[assetId]/file/route.ts` | Create | ~30 LoC | BFF stream route test |
| `server/frontend/src/components/dashboard/reports/PdfDownloadHandler.tsx` | Modify | ~20 LoC | Cập nhật caller sang `/file` |
| `server/frontend/src/app/[locale]/(app)/dashboard/settings/page.tsx` | Modify | ~15 LoC | Cập nhật caller GDPR export sang `/file` |
| `server/frontend/src/components/dashboard/appointments/*` (callers `/url`) | Modify | ~25 LoC | Kiểm tra qua `git grep` và đổi sang `/file` |
| `server/contracts/openapi/core-api.yaml` | Modify | ~120 LoC | `test_openapi_no_drift.py` phải xanh 100% |

## Tasks & Steps

- [x] Thêm `include_ai_summary: bool = True` vào `insights.get_health_report()` và gọi `include_ai_summary=False` trong `report_pdf.py:_build_snapshot_async`.
- [x] Sửa logic tính tuân thủ thuốc trong `insights.py` (dùng `MedicationPlan`/`ReminderOccurrence`, loại bỏ đệm `0` trên ngày không có lịch), thêm BMI fallback từ `UserProfile`, truy vấn `HYDRATION_ML`, và đánh dấu trạng thái rỗng (`has_data`) thay vì `0`.
- [x] Bổ sung từ điển bản địa hóa đầy đủ trong `i18n.py`, định dạng thời gian `Asia/Ho_Chi_Minh`, mở rộng `report_pdf.py` + `health-report.html.j2` (khóa `EmergencyProfile`/danh sách thuốc trong `clinical_header` sau `params.include_sensitive` + truyền deny-all `url_fetcher` cho WeasyPrint `[RT#1]`).
- [x] Cập nhật `HealthReportPdfExporter.kt` gửi `includeSensitive = true` và đồng bộ `LocalClinicalPdfModelTest.kt:288` `[RT#2]`.
- [x] Thêm `"x-content-type-options"` vào `BINARY_SAFE_RESPONSE_HEADERS` trong `core-api-proxy.ts` `[RT#2]` và bổ sung Core streaming routes `/v1/users/me/export/{id}/file` (`.tar.gz` / `application/gzip`), `appointment_assets.py` (`/file`), `prescriptions.py` (`/file`) với `FileNotFoundError → 404`, `RuntimeError → 503`, kẹp MIME và `nosniff`.
- [x] Tạo 4 BFF binary stream routes `/file/route.ts` trên Next.js và cập nhật `PdfDownloadHandler.tsx`, `settings/page.tsx` cùng các caller tệp lịch hẹn/đơn thuốc.
- [x] Chuẩn hóa `get_chat_attachment` trong `conversations.py` tái dùng `read_object_with_meta` (`FileNotFoundError → 404`, `RuntimeError → 503`), kẹp đúng `CHAT_IMAGE_ALLOWED_MIME_TYPES` (`jpeg/png/webp`), gắn `nosniff` và cập nhật 3 mock trong `test_conversations_upload_image.py` `[RT#2]`.
- [x] Cập nhật `server/contracts/openapi/core-api.yaml` và viết đầy đủ unit/integration tests cho `U1`, `U3`, `U19`.

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | Tuân thủ thuốc 100% trong 7d / 30d | 1 `MedicationPlan`, 100% `ReminderOccurrence` đã uống trong kỳ | `adherence = 100%` (không chia cho 7/30), HTML hiển thị đúng tên thuốc & 100% | `server/backend/tests/services/test_report_pdf_parity.py` |
| Critical | Báo cáo không có mẫu nhịp tim/giấc ngủ | Tài khoản mới không có `HealthMetric` nhịp tim/ngủ, có `UserProfile` chiều cao/cân nặng | HTML hiển thị `"Không có dữ liệu"` (không có `0 bpm`/`0 gio`), BMI fallback từ profile, không có chuỗi `VITALS`/`STEPS_LOW` | `server/backend/tests/services/test_report_pdf_parity.py` |
| Critical | Worker PDF không gọi AI summary | `render_health_report_pdf` chạy với mock `_get_report_ai_summary` raise nếu bị gọi | Render thành công, `_get_report_ai_summary` có `call_count == 0`, thời gian định dạng `dd/MM/yyyy HH:mm` VN | `server/backend/tests/services/test_report_pdf_parity.py` |
| Critical | Web PDF với `include_sensitive=false` không lộ PHI nhạy cảm `[RT#1]` | Export PDF với `include_sensitive=false`, `sections=["activity"]` | Không hiển thị danh sách `MedicationPlan`, dị ứng, bệnh nền, ICE trong `clinical_header` hoặc body | `server/backend/tests/services/test_report_pdf_parity.py` |
| High | Android PDF export gửi `includeSensitive=true` | Gọi `HealthReportPdfExporter.export(...)` online thành công | Request payload chứa `include_sensitive = true` và `sections` có `"medication"` | `app/src/test/.../LocalClinicalPdfModelTest.kt` |
| High | 4 luồng tải file Web BFF qua proxy `/file` `[RT#2]` | Yêu cầu tải PDF, GDPR `.tar.gz`, tệp lịch hẹn, tệp đơn thuốc bởi chủ sở hữu vs người lạ | Chủ sở hữu nhận `200` stream bytes + `X-Content-Type-Options: nosniff` giữ nguyên qua `pickBinaryHeaders`, GDPR có `application/gzip` & `.tar.gz`, không chứa `minio:9000`; người lạ nhận `403/404` | `server/backend/tests/api/test_file_stream_proxies.py` |
| Medium | `get_chat_attachment` gặp `text/html`, missing key hoặc lỗi MinIO `[RT#2]` | S3 object có `ContentType="text/html"`, `FileNotFoundError`, hoặc `RuntimeError` | Trả `application/octet-stream` + `Content-Disposition: attachment` + `nosniff`; `FileNotFoundError → 404`; lỗi MinIO trả `503 STORAGE_UNAVAILABLE` | `server/backend/tests/api/v1/test_conversations_upload_image.py` |

## Dependency Map (--deep)

- **Upstream**: Không có (Phase độc lập đầu tiên).
- **Downstream**:
  - Phase 2 cập nhật `bff-api.yaml` (`U28`) dựa trên 4 BFF route `/file` mới tạo ở Phase 1.
  - Phase 7 chạy `test_mobile_route_mapping.py` và `test_openapi_no_drift.py` dựa trên `core-api.yaml` đã đồng bộ ở Phase 1.

## Verification

- `pytest server/backend/tests/services/test_report_pdf_parity.py server/backend/tests/api/test_file_stream_proxies.py server/backend/tests/api/v1/test_conversations_upload_image.py server/backend/tests/contracts/test_openapi_no_drift.py` → 100% xanh.
- `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.profile.report.*"` → 100% xanh.
- Kiểm tra `git grep -n "export-pdf/.*download\|me/export/.*download" server/frontend/src/` không còn luồng mở thẳng URL MinIO trong trình duyệt.

## Risk & Rollback

- **Rủi ro**: Thay đổi cấu trúc payload `get_health_report()` có thể ảnh hưởng màn hình Web Dashboard đang đọc mã enum (`VITALS`, `STEPS_LOW`) để dịch bằng `next-intl`.
- **Giảm thiểu**: Giữ nguyên hợp đồng JSON công khai của `GET /v1/reports/health` cho Web (`next-intl` vẫn đọc mã gốc), chỉ thực hiện ánh xạ bản địa hóa ở tầng render PDF (`i18n.py` + `health-report.html.j2` + `report_pdf.py`), và bổ sung thêm trường phụ không phá vỡ ngược (`has_data`, `sample_count`, `clinical_header`).
- **Rollback**: Khôi phục các file template/route mới; giữ nguyên route `/download` cũ nếu cần tương thích tạm thời với bản web cũ (nhưng mặc định frontend gọi `/file`).
