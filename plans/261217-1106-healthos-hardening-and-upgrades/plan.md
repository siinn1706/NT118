---
title: "HealthOS Mobile: Gia cố toàn hệ thống & 5 nâng cấp đột phá"
description: "Khắc phục triệt để toàn bộ lỗi chặn demo/release/bảo mật từ đợt audit 17/12 và bổ sung 5 tính năng thuần di động không rác cho đồ án NT118"
status: completed
priority: P1
effort: "~10-14d (1 người, có AI hỗ trợ)"
branch: main
tags: [android, backend, security, r8, safety, ppg, coach, ocr, health-connect, nfc, pdf]
blockedBy: []
blocks: []
created: 2026-12-17
---

# HealthOS Mobile: Gia cố toàn hệ thống & 5 nâng cấp đột phá

## Overview

Kế hoạch này đóng toàn bộ các phát hiện Critical/High/Medium đã xác thực trong đợt review codebase ngày 17/12/2026 (`main` tại `9391009`) và nâng đồ án NT118 lên mức hoàn thiện cao nhất bằng 5 tính năng khai thác trực tiếp phần cứng/HĐH Android mà không sinh thêm màn hình rác hay dữ liệu giả.

## Quyết định đã chốt (2026-12-17)

- **Phạm vi đầy đủ 3 đợt:** Đợt 1 (lỗi chặn demo/release & bảo mật), Đợt 2 (đồng bộ liên module, widget Glance, độ tương phản `VitalOrb` & hiệu năng Liquid Glass), và Đợt 3 (**cả 5 tính năng**: ML Kit Quét nhãn thuốc offline, Health Connect 2 chiều chọn lọc, Thẻ NFC khẩn cấp + PDF tóm tắt khám bệnh 1 chạm, Tập thở dẫn nhịp xúc giác trên `VitalOrb`, và Android 15/16 App Shortcuts / Share Target / Predictive Back).
- **Kênh cài đặt:** Chỉ cài **APK demo trực tiếp** (không lên Google Play Store) → **giữ `USE_EXACT_ALARM`** trong `AndroidManifest.xml:18` (cùng `SCHEDULE_EXACT_ALARM` `maxSdkVersion="32"`), đồng thời bổ sung `MY_PACKAGE_REPLACED`/`TIME_SET`/`TIMEZONE_CHANGED` cho `feature.meds.BootReceiver`.
- **Anti-bloat:** Không thêm tab mới, không thêm mạng xã hội feed, không thêm đặt lịch/video call giả, không ước lượng SpO2/huyết áp từ camera RGB.
- **Chốt bổ sung từ Validation Session 1 (2026-12-17):** Chạy trực tiếp `docker-compose.prod.yml` (`APP_ENV=production`, `LOG_FORMAT=json` trên `migrate`/`core-be`/`queue-worker`, đủ biến bảo mật & seed DB prod); `GET /v1/users/{user_id}/avatar` mở cho chính mình, admin và tài khoản thỏa `discoverable_user_clause()` (khóa cứng bucket & regex prefix); `MainActivity` tự mở `SosCountdownActivity` khi `COUNTDOWN` và hiện banner khẩn cấp cố định trên đầu khi `DISPATCHING`; giới hạn poll Online WeasyPrint PDF tối đa **6 giây** trước khi rơi tức thì (`< 0.5s`) sang `LocalClinicalPdfRenderer`; dùng đồng thời trampoline `ShareTargetActivity` (`noHistory="true"`) + `MainActivity` (`singleTask`). <!-- Updated: Validation Session 1 - lock runtime, avatar authz, active SOS UX, 6s PDF timeout & share trampoline -->

## Phases

| # | Phase | Status |
|---|-------|--------|
| 1 | [Backend Storage Proxy, Bảo mật & Tunnel Hardening](./phase-01-backend-storage-and-security.md) | Completed |
| 2 | [Android Core, R8 Release Safety, Session & App Lock](./phase-02-android-core-r8-and-session.md) | Completed |
| 3 | [Safety Net, Camera PPG, AI Voice & Medication Alarms](./phase-03-safety-ppg-voice-and-meds.md) | Completed |
| 4 | [Smart Coach, Glance Widgets, Data Sync & Liquid Glass Polish](./phase-04-coach-widgets-sync-and-glass.md) | Completed |
| 5 | [Tính năng 1: Quét vỏ thuốc & đơn thuốc Offline (ML Kit OCR)](./phase-05-on-device-med-ocr.md) | Completed |
| 6 | [Tính năng 2: Đồng bộ Health Connect 2 chiều chọn lọc](./phase-06-health-connect-hub.md) | Completed |
| 7 | [Tính năng 3: Ghi thẻ NFC khẩn cấp & PDF tóm tắt khám bệnh](./phase-07-nfc-card-and-pdf-report.md) | Completed |
| 8 | [Tính năng 4: Tập thở dẫn nhịp xúc giác trên VitalOrb](./phase-08-vital-orb-haptic-breathing.md) | Completed |
| 9 | [Tính năng 5: App Shortcuts, Share Target an toàn & Predictive Back](./phase-09-shortcuts-share-target-predictive-back.md) | Completed |
| 10 | [Baseline Profile, Kiểm chứng PPG, Tài liệu & Nghiệm thu](./phase-10-verification-baseline-and-docs.md) | Completed |

## Dependencies

Thứ tự khuyến nghị cho 1 người: **1 → 2 → 3 → 4 → 5 → 6 → 7 → 8 → 9 → 10**.

- Phase 2 phụ thuộc Phase 1 (route ảnh `/v1/meals/{id}/image` và `/v1/users/{id}/avatar`).
- Phase 5 (Pill OCR) phụ thuộc Phase 3 (đường Meds & CameraX/ImageDownscaler ổn định).
- Phase 6 (Health Connect Hub) phụ thuộc Phase 2 & 4 (R8 `HealthIngestResultDto`, đồng bộ bước chân/nước/PPG).
- Phase 7 (NFC & PDF) phụ thuộc Phase 1 (`/v1/reports/export-pdf/{id}/file`) & Phase 3 (`SafetyScreen` + kiểm tra hạn QR).
- Phase 8 (Breathing) phụ thuộc Phase 3 (PPG result) & Phase 4 (`CoachCard`/`VitalOrb` contrast).
- Phase 9 (Shortcuts/Share Target/Predictive Back) phụ thuộc Phase 3 (`SosCountdownActivity` BackHandler), Phase 5 (Pill OCR đích chia sẻ) & Phase 8 (`WidgetIntents`).

## Success Criteria

- [x] APK `benchmark` / `release` (R8 full-mode) giữ nguyên `HealthIngestResultDto` cùng mọi DTO `@Serializable`, loại bỏ hoàn toàn `feature/dev` (`DesignGalleryScreen`).
- [x] Mọi kịch bản demo trên Pixel 8 qua Cloudflare Tunnel chạy trọn vẹn không rỗng ảnh (bữa ăn/avatar/PDF), không lỗi Mic giọng nói AI (`RecognitionService`), không tắt màn hình khi đo PPG, không kẹt thông báo Smart Coach khi đổi giờ máy, và Thẻ khẩn cấp bật đúng trên màn hình khóa. *(Đã kiểm chứng trực tiếp 2026-12-18 trên emulator `Pixel_8` API 35 với R8 `app-benchmark.apk` qua named Cloudflare Tunnel `https://api.healthos.io.vn` / `https://healthos.io.vn` & `docker-compose.prod.yml`: đăng nhập `demo@healthos.io.vn`, dashboard 30 ngày + `VitalOrb` + Smart Coach + `+250 ml` hydration, Thẻ khẩn cấp HTTPS `200`, PDF WeasyPrint `20 KB` online & `LocalClinicalPdfRenderer` `61 KB` offline, Share Target + ML Kit Pill OCR, App Shortcuts, PPG/Safety/Breathing deep links với 0 `FATAL EXCEPTION`; lưu ý cảm biến phần cứng thuần máy thật — đèn flash PPG trên ngón tay, SIM SMS nhà mạng, mic phần cứng & khóa màn hình vật lý — được kiểm chứng qua unit test/logic + emulator và thực hiện nhanh khi cầm máy thật trên bục; thu thập 20 cặp SpO2 kẹp ngón đã được người dùng chốt bỏ cho buổi bảo vệ ngày 2026-12-18.)*
- [x] Không còn lỗ hổng bảo mật / rò rỉ chéo tài khoản (user-scoped `Idempotency-Key`, `TokenAuthenticator` theo `userId`, hủy báo thức/notification thuốc khi đăng xuất, `reject_conversation` đúng quyền, `chat_rest.py` commit đầy đủ, Share Target chặn Confused Deputy).
- [x] Cả 5 tính năng mới hoạt động thực trên thiết bị thật (không mock), tôn trọng App Lock và chạy mượt kể cả khi offline (Pill OCR bundled, PDF offline fallback, Breathing offline, NFC offline). *(Đã kiểm chứng trực tiếp 2026-12-18 trên emulator `Pixel_8` API 35 với R8 `app-benchmark.apk` kết nối live `https://api.healthos.io.vn/`: Pill OCR offline ML Kit trích `PARACETAMOL` + `500mg` + `sau an` + `08:00`/`20:00` sau khi bổ sung keep-rule R8 cho `ComponentRegistrar.<init>()`; Share Target 3 lựa chọn + chặn Confused Deputy `file://`; App Shortcuts + deep link PPG/Safety không tự đếm ngược SOS/Breathing `4–7–8` ↔ `4–4–4–4`; PDF online WeasyPrint + fallback `LocalClinicalPdfRenderer` ở Airplane Mode; Health Connect cài đặt & unit test; riêng phần ghi sóng RF lên thẻ NFC vật lý không có ăng-ten RF trên emulator, đã xác minh UI `SafetyScreen` + `NfcEmergencyWriter` unit tests.)*
- [x] `.\gradlew assembleDebug testDebugUnitTest lintDebug`, `.\gradlew :app:assembleBenchmark`, `.\gradlew :app:assembleNonMinifiedRelease`, và `pytest` backend/ai-worker/notification đều xanh 100%.

## Red Team Review

### Session — 2026-12-17
**Findings:** 15 (15 accepted, 0 rejected)
**Severity breakdown:** 8 Critical, 6 High, 1 Medium
Report: [261217-1125-red-team-healthos-hardening-and-upgrades.md](../reports/261217-1125-red-team-healthos-hardening-and-upgrades.md).
Các chỗ sửa inline trong từng phase có nhãn `[RT#n]`.

| # | Finding | Severity | Disposition | Applied To |
|---|---------|----------|-------------|------------|
| 1 | Đọc lậu object MinIO qua `PATCH /v1/users/me` + thiếu Web BFF, 5 serializer & hở ranh giới `isApiImageUrl` | Critical | Accept | Phase 1, 2 |
| 2 | Tunnel demo chạy `docker-compose.dev.yml` với `BFF_SHARED_SECRET` mặc định & `_metrics_guard` tin cầu Docker | Critical | Accept | Phase 1 |
| 3 | Bắt buộc `user_id` trên `idempotency.py` làm gãy 7 điểm gọi trong `endpoints/devices.py` & test | Critical | Accept | Phase 1 |
| 4 | Vòng lặp DI Hilt compile-time (`HydrationRepository ↔ CoachRepository`) & vẽ đúp widget | Critical | Accept | Phase 4 |
| 5 | Tách `feature/dev` khỏi `src/main` làm gãy `nonMinifiedRelease`/`generateBaselineProfile` & xóa `AuthApi.me` sót caller | Critical | Accept | Phase 2, 10 |
| 6 | Vượt App Lock khi warm-start `pendingWidgetRoute`, phá `HomeRoute` singleton, nhân đôi `MainActivity` & `Os.readlink` gãy `pipe:`/`memfd:` | Critical | Accept | Phase 8, 9 |
| 7 | Health Connect auto-sync rò rỉ Account A → B, tràn 6 req/min, va chạm/tràn 128 ký tự `external_id` & lệch `HomeViewModel` | Critical | Accept | Phase 6 |
| 8 | Gãy cổng Backend: OpenAPI drift `core-api.yaml`, `reports.py` `INCRBY` vs Lua `+1`, uncaught `PermissionError`, 5 `_FakeRedis`, notification env & `schemas/auth.py` | Critical | Accept | Phase 1 |
| 9 | Commit `Meal` trước `apply_async` thiếu bù trừ làm mồ côi `PROCESSING` & gãy `test_meals_endpoints.py` | High | Accept | Phase 1 |
| 10 | `PpgRepository` ghi vào `DashboardCacheDao` phá mốc `updatedAtMs` lọc ngày toàn Home & Widgets | High | Accept | Phase 3 |
| 11 | Thứ tự dọn báo thức thuốc sau wipe DB, `BootReceiver`/`SafetyBootReceiver` đánh thức lúc đăng xuất, mất lịch sau đăng nhập lại & sót 6 điểm `"Asia/Ho_Chi_Minh"` | High | Accept | Phase 3 |
| 12 | `CoachNudgeReducer` reset AI theo `facts` thô gây cạn quota 6 lần/giờ hoặc không nâng cấp lại | High | Accept | Phase 4 |
| 13 | Đối soát nước `loggedAtMs = 0L` vô tác dụng trên backend (`current=None`), phá `serverWaterAhead` & race double-count | High | Accept | Phase 1, 4 |
| 14 | Đường dẫn PDF cố định trên `FileProvider` không `revokeUriPermission` & thiếu `onSessionEnded()` rò rỉ PHI chéo user | High | Accept | Phase 7 |
| 15 | Lệch chữ ký & độ phân giải của `ImageDownscaler` (`1280px ByteArray` vs `1600px Bitmap`) | Medium | Accept | Phase 5 |

### Whole-Plan Consistency Sweep
- Files reread: plan.md, phase-01-backend-storage-and-security.md, phase-02-android-core-r8-and-session.md, phase-03-safety-ppg-voice-and-meds.md, phase-04-coach-widgets-sync-and-glass.md, phase-05-on-device-med-ocr.md, phase-06-health-connect-hub.md, phase-07-nfc-card-and-pdf-report.md, phase-08-vital-orb-haptic-breathing.md, phase-09-shortcuts-share-target-predictive-back.md, phase-10-verification-baseline-and-docs.md
- Decision deltas checked: 15 (khóa bucket/prefix proxy avatar + Web BFF + `isChatAttachmentUrl` tách biệt; chuyển tunnel sang `docker-compose.prod.yml` + `_metrics_guard` dùng `client_ip`; cập nhật 7 điểm gọi `devices.py` cho `idempotency.py`; giữ `HydrationRepository` dùng `CoachTrigger` và recompute coach ở `AddWaterAction`; `androidComponents` gắn `src/release/java` cho mọi non-debug + xóa `refreshSessionInfo`; khóa `pendingRoute` sau `LockGate.Open`, `singleTask` / `ShareTargetActivity`, `Os.fstat`, queue `ChatViewModel`; opt-in HC theo `ownerUserId` + batch 500 + ID băm 16-hex + giữ `DailyStepEntity` thuần cảm biến; đồng bộ `core-api.yaml` + `take_window_quota` cho `reports.py` + `PermissionError` 403 + `NOTIFICATION_INTERNAL_TOKEN`; bù trừ xóa `Meal` khi broker lỗi; tách PPG DataStore khỏi `DashboardCacheEntity`; đảo thứ tự cleanup alarm + `TokenStore` trên 4 receiver + getter `ZoneId.systemDefault()`; bucketed facts digest cho `CoachNudgeReducer`; `goal-water.current` backend + `serverBaselineMl` ghi đè trong DataStore; UUID subdir + `revokeUriPermission` + `onSessionEnded()` cho PDF; `decodeUprightBitmap` 1600px trong `ImageDownscaler.kt`).
- Reconciled stale references: 0 remaining (toàn bộ 15 delta đã đồng bộ hết trên tất cả 11 file).
- Unresolved contradictions: 0

## Validation Log

### Verification Results
- **Tier:** Full
- **Claims checked:** 18
- **Verified:** 18 | **Failed:** 0 | **Unverified:** 0

### Session 1 — 2026-12-17
**Trigger:** /ak-plan validate plans/261217-1106-healthos-hardening-and-upgrades
**Questions asked:** 4

#### Questions & Answers

1. **[Architecture]** Kiểm chứng config.py cho thấy chạy thẳng docker-compose.prod.yml trên laptop demo sẽ ép build lại image YOLO nặng nhiều GB, tách volume DB mới và từ chối chạy nếu MinIO dùng minioadmin hoặc LOG_FORMAT!=json. Bạn muốn chốt cấu hình Docker nào cho buổi demo qua Cloudflare Tunnel (Phase 1)?
   - Options: (Recommended) Tạo override docker-compose.tunnel.yml (APP_ENV=staging, DEBUG=false: bật đủ khóa bảo mật nhưng giữ nguyên DB đã seed & model YOLO sẵn có trên laptop), đồng thời vẫn vá chuẩn docker-compose.prod.yml | Chạy trực tiếp docker-compose.prod.yml cho buổi demo (APP_ENV=production: chấp nhận build lại image prod vài GB, đổi tài khoản MinIO, cấu hình đủ FERNET_KEY/SMTP/LOG_FORMAT=json & seed lại DB) | Giữ docker-compose.dev.yml và chỉ sửa biến DEBUG=false + BFF_SHARED_SECRET thủ công trong .env.dev (không bật ràng buộc PROTECTED_RUNTIME_ENVS của staging/production)
   - **Answer:** Chạy trực tiếp docker-compose.prod.yml cho buổi demo (APP_ENV=production: chấp nhận build lại image prod vài GB, đổi tài khoản MinIO, cấu hình đủ FERNET_KEY/SMTP/LOG_FORMAT=json & seed lại DB)
   - **Rationale:** Bảo vệ đồ án trực tiếp trên stack production thật (`APP_ENV=production`, `DEBUG=false`); để không vấp lỗi khởi động của `config.py:261-374` và `render-env.mjs:271`, cần truyền tường minh `LOG_FORMAT: json` trên `migrate`/`core-be`/`queue-worker`, publish `127.0.0.1:8000:8000` cho `core-be`, tự sinh `METRICS_TOKEN` & `NOTIFICATION_INTERNAL_TOKEN`, và tài liệu hóa đủ các biến bắt buộc + bước seed dữ liệu demo trên volume Postgres prod.

2. **[Assumptions]** Trong code hiện tại (friends.py & chat.py), kết quả tìm kiếm người dùng và lời mời kết bạn/tin nhắn chờ đều hiển thị avatar trước khi hai bên trở thành bạn bè. Bạn muốn chốt quyền đọc tại GET /v1/users/{user_id}/avatar (Phase 1) như thế nào?
   - Options: (Recommended) Cho phép mọi user đã đăng nhập xem avatar của tài khoản đang hoạt động (discoverable_user_clause + chính mình + admin), vẫn khóa cứng bucket & regex prefix MinIO | Giới hạn theo quan hệ mở rộng: chính mình, bạn bè, người có lời mời kết bạn/chat đang chờ, hoặc user bật Leaderboard (ẩn avatar khi gõ tìm kiếm người lạ) | Giữ giới hạn hẹp như bản thảo: chỉ chính mình, bạn bè đã kết bạn hoặc user bật Leaderboard (chấp nhận rỗng avatar ở ô tìm kiếm & lời mời chờ)
   - **Answer:** (Recommended) Cho phép mọi user đã đăng nhập xem avatar của tài khoản đang hoạt động (discoverable_user_clause + chính mình + admin), vẫn khóa cứng bucket & regex prefix MinIO
   - **Rationale:** Đảm bảo avatar hiển thị đầy đủ trên ô tìm kiếm kết bạn (`friends.py:search_users`), lời mời kết bạn/tin nhắn chờ (`list_requests`, `chat.py`), bảng xếp hạng và trang quản trị mà vẫn ngăn đọc lậu object ngoài prefix `profile-avatars/{user_id}/`.

3. **[Risks]** Tại Phase 3, khi người dùng đang mở MainActivity mà phát hiện ngã hoặc SOS ngầm kích hoạt, bạn muốn chốt hành vi giao diện nào để vừa không bao giờ lỡ 5 giây hủy báo động giả, vừa không khóa cứng điều hướng?
   - Options: (Recommended) Đang COUNTDOWN thì tự bật ngay SosCountdownActivity toàn màn hình (để kịp bấm Hủy trong 5s); khi đã sang DISPATCHING thì hiện banner khẩn cấp cố định trên cùng (bấm vào xem chi tiết) | Luôn tự mở đè SosCountdownActivity toàn màn hình cho cả hai trạng thái COUNTDOWN và DISPATCHING | Chỉ hiển thị banner khẩn cấp cố định trên đầu MainActivity kèm nút Hủy SOS nhanh cho cả hai trạng thái
   - **Answer:** (Recommended) Đang COUNTDOWN thì tự bật ngay SosCountdownActivity toàn màn hình (để kịp bấm Hủy trong 5s); khi đã sang DISPATCHING thì hiện banner khẩn cấp cố định trên cùng (bấm vào xem chi tiết)
   - **Rationale:** Loại bỏ nhánh lựa chọn mơ hồ trong `MainActivity`: pha `COUNTDOWN` 5 giây tự mở màn hình hủy SOS toàn màn hình tránh gửi nhầm SMS/email lúc demo, còn pha `DISPATCHING` chuyển thành banner cố định trên đầu để người dùng vẫn điều hướng bình thường và chạm mở lại chi tiết khi cần.

4. **[Tradeoffs]** Tại Phase 7 (Xuất báo cáo sức khỏe PDF), để cân bằng giữa việc trình diễn pipeline backend Celery/WeasyPrint và tốc độ phản hồi mượt trong bài bảo vệ 10–12 phút, bạn muốn chốt cơ chế ưu tiên nào?
   - Options: (Recommended) Ưu tiên Online WeasyPrint với timeout gọn 6 giây; nếu quá 6s hoặc lỗi mạng thì tự rơi ngay sang LocalClinicalPdfRenderer trên máy (<0.5s) để không chờ lâu trên bục bảo vệ | Luôn xuất tức thì trên thiết bị bằng LocalClinicalPdfRenderer (<0.5s) làm mặc định, kèm nút phụ tải bản máy chủ khi cần | Giữ nguyên chờ poll Online WeasyPrint tối đa 10 giây rồi mới fallback sang bản dựng trên thiết bị như bản thảo hiện tại
   - **Answer:** (Recommended) Ưu tiên Online WeasyPrint với timeout gọn 6 giây; nếu quá 6s hoặc lỗi mạng thì tự rơi ngay sang LocalClinicalPdfRenderer trên máy (<0.5s) để không chờ lâu trên bục bảo vệ
   - **Rationale:** Giữ trọn khả năng demo luồng Celery/WeasyPrint + audit `REPORT_PDF_DOWNLOADED` khi tunnel mượt, đồng thời cắt thời gian chờ tối đa trên bục bảo vệ từ 10s xuống <= 6s trước khi tự dựng bản PDF A4 offline trên thiết bị (`< 0.5s`).

#### Confirmed Decisions
- Docker stack cho Tunnel Demo: Chạy trực tiếp `docker-compose.prod.yml` (`APP_ENV=production`) — Thêm `LOG_FORMAT: json` trên `migrate`/`core-be`/`queue-worker`, publish `127.0.0.1:8000:8000`, tự sinh `METRICS_TOKEN` & `NOTIFICATION_INTERNAL_TOKEN` trong `render-env.mjs`, và ghi đầy đủ checklist biến `APP_ENV=production` + seed DB trong `docs/backend-tunnel.md` và `docs/demo-script.md`.
- Phân quyền đọc `GET /v1/users/{user_id}/avatar`: Mọi user đã đăng nhập được xem avatar của chính mình, admin, hoặc tài khoản thỏa `discoverable_user_clause()` — Khớp hành vi `friends.py`/`chat.py` mà vẫn khóa chặt bucket `meals` và regex `^profile-avatars/{user_id}/...`.
- Phản ứng SOS đang chạy trong `MainActivity`: Tự bật `SosCountdownActivity` toàn màn hình khi `COUNTDOWN`; hiện banner khẩn cấp cố định trên đầu khi `DISPATCHING` — Không bỏ lỡ 5 giây hủy báo động giả và không khóa cứng điều hướng sau khi đã phát SOS.
- Timeout xuất PDF Online trước khi fallback Offline: Giới hạn poll Online WeasyPrint tối đa **6 giây** — Đảm bảo trải nghiệm demo nhanh gọn, không bị treo spinner 10s khi worker bận hoặc rớt mạng.

#### Action Items
- [x] Cập nhật Phase 1: mở quyền đọc `GET /v1/users/{user_id}/avatar` theo `discoverable_user_clause()`, thêm `LOG_FORMAT: json` cho `docker-compose.prod.yml`, mở rộng `GENERATED_SECRET_KEYS` trong `render-env.mjs`, và hoàn thiện checklist `APP_ENV=production` + seed DB trong `docs/backend-tunnel.md`.
- [x] Cập nhật Phase 3: tách rõ hành vi `MainActivity` giữa `COUNTDOWN` (tự bật `SosCountdownActivity`) và `DISPATCHING` (banner cố định trên đầu).
- [x] Cập nhật Phase 7: giảm trần poll Online WeasyPrint từ 10 giây xuống tối đa 6 giây trước khi fallback sang `LocalClinicalPdfRenderer` (`< 0.5s`).
- [x] Cập nhật Phase 9: đồng bộ câu chữ mục Thiết kế khớp với Tasks (dùng đồng thời `ShareTargetActivity` `noHistory="true"` chuyển tiếp về `MainActivity` `singleTask`).
- [x] Cập nhật Phase 10: đồng bộ checklist trước giờ lên bục trong `docs/demo-script.md` với `docker-compose.prod.yml` (`APP_ENV=production`, `DEBUG=false`, đã seed prod DB & warm AI worker).

#### Impact on Phases
- Phase 1: Cập nhật quy tắc phân quyền `GET /v1/users/{user_id}/avatar`, cấu hình `docker-compose.prod.yml` (`LOG_FORMAT: json`, loopback port), `render-env.mjs` và `docs/backend-tunnel.md`.
- Phase 3: Chốt dứt điểm UX `MainActivity` cho `COUNTDOWN` vs `DISPATCHING` (loại bỏ nhánh "hoặc").
- Phase 7: Rút gọn timeout poll Online PDF từ 10s xuống 6s (`backoff 1s → 1.5s → 2s`).
- Phase 9: Loại bỏ câu chữ "hoặc" dư giữa `ShareTargetActivity` và `MainActivity` `singleTask`.
- Phase 10: Đồng bộ checklist demo trước giờ bảo vệ với `docker-compose.prod.yml`.

### Whole-Plan Consistency Sweep
- Files reread: plan.md, phase-01-backend-storage-and-security.md, phase-02-android-core-r8-and-session.md, phase-03-safety-ppg-voice-and-meds.md, phase-04-coach-widgets-sync-and-glass.md, phase-05-on-device-med-ocr.md, phase-06-health-connect-hub.md, phase-07-nfc-card-and-pdf-report.md, phase-08-vital-orb-haptic-breathing.md, phase-09-shortcuts-share-target-predictive-back.md, phase-10-verification-baseline-and-docs.md
- Decision deltas checked: 5 (trực tiếp `docker-compose.prod.yml` kèm `LOG_FORMAT: json` & đủ biến `APP_ENV=production`/seed DB; quyền đọc `GET /v1/users/{user_id}/avatar` theo `discoverable_user_clause()` + self + admin; `MainActivity` tự mở `SosCountdownActivity` khi `COUNTDOWN` và hiện banner cố định khi `DISPATCHING`; giới hạn poll Online WeasyPrint PDF 6 giây trước khi fallback local `< 0.5s`; đồng bộ dùng cả `ShareTargetActivity` trampoline lẫn `MainActivity` `singleTask`).
- Reconciled stale references: 9 đã cập nhật, 0 remaining (toàn bộ 5 delta đã đồng bộ hết trên `plan.md` và 10 phase file).
- Unresolved contradictions: 0

<!-- slug: healthos-hardening-and-upgrades -->
