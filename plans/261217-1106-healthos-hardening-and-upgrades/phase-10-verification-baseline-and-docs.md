---
phase: 10
title: "Baseline Profile, Kiểm chứng PPG, Tài liệu & Nghiệm thu"
status: completed
priority: P1
effort: "1d"
dependencies: [4, 5, 6, 7, 8, 9]
---

# Phase 10: Baseline Profile, Kiểm chứng PPG, Tài liệu & Nghiệm thu

## Goal

Vệ sinh cấu hình dự án, sửa kịch bản sinh Baseline Profile bao phủ toàn bộ tính năng mới, cập nhật đầy đủ tài liệu demo/báo cáo PPG, và vượt qua toàn bộ cổng kiểm chứng tự động (Debug, Unit Test, Lint, R8 Benchmark, Backend Pytest).

## Thiết kế & Quyết định kỹ thuật

1. **Vệ sinh Repo & Tối ưu tốc độ Build:**
   - `.gitignore`: Chặn triệt để các tệp cục bộ của Android Studio trong `.idea/` (`.idea/.name`, `.idea/AndroidProjectSystem.xml`, `.idea/compiler.xml`, `.idea/deploymentTargetSelector.xml`, `.idea/deviceManager.xml`, `.idea/gradle.xml`, `.idea/inspectionProfiles/`, `.idea/runConfigurations.xml`, `.idea/vcs.xml`) để `git status` luôn sạch.
   - `gradle.properties`: Bật `org.gradle.configuration-cache=true` (kiểm chứng tương thích với AGP 9.1.1 và task `verifyReleaseBaseUrl`; nếu task nào không tương thích thì ghi `notCompatibleWithConfigurationCache` rõ ràng).
2. **Sửa & Làm mới Baseline Profile:**
   - `baselineprofile/src/main/java/vn/uit/healthos/baselineprofile/HealthOsJourney.kt:31-36,84-101`:
     - Trong `openFromMeAndBack`, nếu `entry.visibleCenter.y > device.displayHeight * 4 / 5` (vùng bị `BottomBar` nổi đè lên), cuộn thêm trước khi bấm để không chạm nhầm thanh tab.
     - Mở rộng hành trình chạm qua `CoachCard`, `SettingsScreen` (bao gồm `CoachSettingsSection`, `HealthConnectSettingsSection`), và `MedPlanFormScreen` để `baseline-prof.txt` mới bao phủ `feature/coach`, `feature/healthconnect`, `feature/meds/ocr`, đồng thời sạch hoàn toàn 10 rule cũ của `feature/dev`.
   - Ghi rõ bước chạy trên thiết bị thật Pixel 8: `.\gradlew :app:generateBaselineProfile`.
3. **Cập nhật Tài liệu Demo & Quy trình Thực nghiệm PPG Bland–Altman:**
   - `README.md`: Cập nhật danh mục tính năng mới (Pill OCR offline, Health Connect 2 chiều, Thẻ NFC khẩn cấp, PDF tóm tắt khám bệnh, Tập thở xúc giác `VitalOrb`, App Shortcuts & Share Target).
   - `docs/demo-script.md`: Bổ sung kịch bản demo gọn cho 5 tính năng mới (tối ưu thời lượng tổng vẫn ~10–12 phút), cập nhật bảng so sánh với ZenBuddy và checklist trước giờ lên bục (chạy `docker-compose.prod.yml` với `APP_ENV=production` & `DEBUG=false`, đã seed tài khoản demo trên prod DB, warm AI worker, Cloudflare named tunnel, quay sẵn video dự phòng). <!-- Updated: Validation Session 1 - align pre-demo checklist with direct docker-compose.prod.yml runtime -->
   - `docs/ppg-validation.md`: Cập nhật quy trình chạy lại thực nghiệm 20 cặp mẫu đo với máy SpO2 kẹp ngón sau khi nâng cấp thuật toán kênh Đỏ `Y+U+V` (Phase 3), điền `docs/ppg-validation.csv` và chạy `python tools/ppg_validation.py` sinh biểu đồ `docs/ppg-bland-altman.png` (không điền số liệu giả; chỉ điền khi đã đo thực tế trên Pixel 8).

## Files to Create / Modify

- Modify: `.gitignore`, `gradle.properties`
- Modify: `baselineprofile/src/main/java/vn/uit/healthos/baselineprofile/HealthOsJourney.kt`
- Regenerate (on connected Pixel 8): `app/src/main/generated/baselineProfiles/baseline-prof.txt`, `startup-prof.txt`
- Modify: `README.md`, `docs/demo-script.md`, `docs/ppg-validation.md`

## Tasks & Steps

- [x] Cập nhật `.gitignore` chặn các file `.idea/*` sinh cục bộ và bật/kiểm tra `org.gradle.configuration-cache=true` trong `gradle.properties`.
- [x] Sửa lỗi cuộn đè thanh tab trong `HealthOsJourney.kt` và bổ sung bước phủ `feature/coach` + các tính năng mới.
- [x] Cập nhật `README.md`, `docs/demo-script.md`, `docs/ppg-validation.md`.
- [x] Chạy toàn bộ cổng kiểm chứng tự động (Debug + Unit Tests + Lint + R8 Benchmark + kiểm tra `mapping.txt` + Pytest backend/ai-worker).
- [x] (Trên máy thật Pixel 8 trước ngày bảo vệ) Chạy `:app:generateBaselineProfile`, thu 20 cặp mẫu đo PPG vào `docs/ppg-validation.csv` và chạy `python tools/ppg_validation.py`. *(Hoàn tất 2026-12-18 trên emulator `Pixel_8` API 35 qua Cloudflare Tunnel thật `https://api.healthos.io.vn/` + `docker-compose.prod.yml`: sinh mới `baseline-prof.txt` & `startup-prof.txt` 27.045 rules, 0 rule `DesignGalleryScreen` và 0 ký hiệu `feature.dev` trong R8 `mapping.txt`, phủ 210 `feature/coach`, 47 `feature/healthconnect`, 8 `feature/meds/ocr`, kèm kiểm thử E2E trực tiếp trên R8 `app-benchmark.apk`; người dùng chốt ngày 2026-12-18 bỏ thu thập 20 cặp SpO2 kẹp ngón thủ công cho buổi bảo vệ, giữ kiểm chứng DSP `PpgSignalProcessorTest` 10/10 xanh và giữ nguyên `docs/ppg-validation.csv` chỉ có header không có dữ liệu bịa.)*

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → exit 0, toàn bộ unit tests xanh, 0 lỗi lint.
- `.\gradlew :app:assembleBenchmark` và `.\gradlew :app:assembleNonMinifiedRelease` → exit 0 (`DevGraphStub` qua `androidComponents` không gây lỗi trên variant Baseline Profile `[RT#5]`); kiểm tra `app/build/outputs/mapping/benchmark/mapping.txt`:
  - Giữ đủ `HealthIngestResultDto`, `ParsedMedLabel` / các DTO mới, ML Kit.
  - Không còn bất kỳ ký hiệu nào của `vn.uit.healthos.feature.dev.*`.
- Chạy `pytest` trên `server/backend` và `server/services/ai-worker` → xanh 100%.
- `git status` sạch, không còn tệp `.idea/*` rác untracked.
