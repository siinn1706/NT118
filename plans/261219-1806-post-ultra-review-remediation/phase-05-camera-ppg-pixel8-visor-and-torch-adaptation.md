---
phase: 5
title: "Camera PPG Real-Device Adaptation for Pixel 8 Visor & Bright Torch"
status: pending
priority: P1
effort: "1d"
dependencies: []
---

# Phase 5: Camera PPG Real-Device Adaptation for Pixel 8 Visor & Bright Torch

## Goal

Khắc phục triệt để các lỗi đo nhịp tim Camera PPG trên phần cứng thật — đặc biệt là cụm thanh camera ngang của **Google Pixel 8** (khoảng cách ống kính chính tới đèn flash ~28 mm) và các máy đèn flash mạnh (`U4`).

## Findings Addressed

- **`U4` (High)**: `app/src/main/java/vn/uit/healthos/feature/ppg/PpgSignalProcessor.kt:24-39, 69-75, 101-116, 272-283`, `PpgAnalyzer.kt`, `PpgScreen.kt:422-501`, `PpgViewModel.kt:71-111`, `app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt:156-168`:
  1. Vùng chết đại số BT.601 YUV ở cả hai cực: đèn flash mạnh (`Y > 217.15` làm `V >= 155` bất khả thi dù `R = 255`, chặn nhánh `-G` và làm AE/AWB nhấp nháy) lẫn thanh visor Pixel 8 chiếu sáng từ mép (`Y ∈ [18, 44] < 45` dù độ trội đỏ `V > 158`, `R - G > 50`).
  2. Fixture `"dark pocket"` tại `PpgSignalProcessorTest.kt:159` dùng `(Y=25, U=95, V=170)` thực chất là màu đỏ thuần (`R≈84, G≈6`), vô tình khóa cứng lỗi từ chối Pixel 8.
  3. Không có độ trễ chống nhiễu (`0-frame hysteresis`): 1 khung hình trượt ngưỡng xóa sạch tới 19.9s sóng đã thu.
  4. `PpgViewModel.sessionStartMs` chốt ngay khung hình đầu tiên lúc `NO_FINGER`, gây hết giờ 30s giữa chừng khi người dùng mất >10s dò đúng ống kính.
  5. Chưa khóa lấy nét (`CONTROL_AF_MODE_OFF`) làm mô-tơ VCM dò nét ở 1–3 Hz ngay trong dải nhịp tim `0.7–3.5 Hz`, chưa tắt tự chuyển ống kính macro (`CONTROL_EXTENDED_SCENE_MODE_DISABLED`), và chưa có khung `PreviewView` tròn gọn giúp căn đúng ống kính chính trên cụm đa camera.

## Pre-Execution Scout Pass (--deep)

- [x] Đọc toàn bộ `PpgAnalyzer.kt`, `PpgSignalProcessor.kt`, `PpgViewModel.kt`, `PpgScreen.kt` và `PpgSignalProcessorTest.kt` để xác nhận chính xác các hằng số hiện hành (`minFingerY`, `maxFingerY`, `minFingerV`, `TARGET_SECONDS`, `MAX_SESSION_SECONDS`) và chuỗi UI trong `strings_ppg.xml`.
- [x] Kiểm tra xem `androidx.camera:camera-camera2` đã có sẵn `Camera2Interop` trong `app/build.gradle.kts` / `libs.versions.toml` chưa.

## Thiết kế & Quyết định kỹ thuật

1. **Cổng nhận diện ngón tay BT.601 hai chế độ chống false-positive (`PpgSignalProcessor.kt`) `[RT#8]`**:
   - Dùng trực tiếp kênh tái tạo `r = PpgChannels.red(y, v)` và `g = PpgChannels.green(y, u, v)` kết hợp `u`, `v`, `vStdDev` với ngưỡng đã kiểm toán ngược chống nhận nhầm bàn gỗ ấm (`Y=140, U=125, V=150`) và ánh sáng trắng chói (`U≈128, V≈128`) `[RT#8]`:
     - **Chế độ 1a — Ánh sáng bình thường (giữ chặt như hiện hành để chặn bàn ấm)**:
       `y in 45.0..235.0 && v >= 155.0 && u <= 122.0 && (r - g) >= 50.0 && vStdDev <= 26.0` (chặn hoàn toàn bàn gỗ ấm `Y=140, U=125, V=150` tại `PpgSignalProcessorTest.kt:145`!).
     - **Chế độ 1b — Chiếu xuyên mép thanh visor Pixel 8 (`Y` đỏ mờ)**:
       `y in 18.0..<45.0 && r >= 55.0 && (r - g) >= 45.0 && v >= 156.0 && u <= 118.0 && vStdDev <= 24.0` (chấp nhận đầu ngón tay che kín ống kính chính và bắt ánh sáng đỏ từ mép flash Pixel 8, đồng thời vẫn loại bỏ túi tối trung tính `U≈128, V≈128`).
     - **Chế độ 2 — Bão hòa đỏ đèn flash mạnh (kích hoạt nhánh `-G`)**:
       `y in 180.0..242.0 && r >= 245.0 && (r - g) >= 28.0 && u <= 118.0 && v >= 142.0 && vStdDev <= 26.0` (loại bỏ vùng chết đại số `Y ∈ [217.2, 235.0]` nhưng vẫn từ chối đèn trắng chói `Y=245+` hoặc `U≈128, V≈128`).
   - Cập nhật **đủ 3 fixture** trong `PpgSignalProcessorTest.kt` (`[RT#8]`): (1) giữ nguyên & xác nhận test bàn gỗ ấm (`line 145`) vẫn trả `NO_FINGER`; (2) đổi fixture `"dark pocket"` (`line 159`) sang tối trung tính `(Y=15.0, U=128.0, V=128.0)` và fixture `"overexposed"` (`line 171`) sang trắng chói thực tế `(Y=248.0, U=128.0, V=128.0)`; (3) cập nhật `liftingTheFingerDropsTheWindowAndRestartsTheSegment` (`line 90`) phù hợp với cửa sổ grace hysteresis; cộng thêm 2 test mới cho Pixel 8 visor đỏ mờ `(Y=28, U=105, V=168)` và bão hòa đỏ `-G` `(Y=225, U=108, V=149)`.
2. **Độ trễ chống nhiễu khung hình khớp `maxFrameGapMs` (`Dropout Grace Hysteresis`) `[RT#8]`**:
   - **Chỉ kích hoạt hysteresis khi `samples.isNotEmpty()`** (tuyệt đối không áp dụng khi chưa có ngón tay lúc mới mở màn hình để tránh khóa AE lên cảnh phòng trống `[RT#8]`).
   - Lưu `lastValidSnapshot` và `firstNoFingerAtMs`: trong lúc `consecutiveNoFingerFrames < 10 && (timestampMs - firstNoFingerAtMs) <= 350L`, bỏ qua khung nhiễu và trả lại `lastValidSnapshot` (giữ nguyên `fingerDetected = true` và `CONTROL_AE_LOCK`); khi vượt quá `9` khung **hoặc** `> 350 ms` mới gọi `reset()`.
   - Nâng `config.maxFrameGapMs` từ `500L` lên `750L` để ngay cả ở `15–18 fps` trong điều kiện thiếu sáng trên Pixel 8, khung hình phục hồi sau một đợt nhiễu `< 350 ms` không bị `gapMs > maxFrameGapMs` xóa trắng bộ đệm `[RT#8]`.
3. **Khóa Camera2 AF/Macro (không bị `Camera2CameraControl` ghi đè) & Khung `PreviewView` Tròn (`PpgScreen.kt`) `[RT#8]`**:
   - Kiểm tra hỗ trợ phần cứng qua `CameraCharacteristics` trước khi đặt `CONTROL_EXTENDED_SCENE_MODE_DISABLED` (API 30+), và **truyền đồng thời `CONTROL_AF_MODE_OFF`, `LENS_FOCUS_DISTANCE = 0f` và `CONTROL_EXTENDED_SCENE_MODE_DISABLED` (nếu hỗ trợ) vào cùng `CaptureRequestOptions.Builder` của `Camera2CameraControl.setCaptureRequestOptions(...)`** cùng với `CONTROL_AE_LOCK` và `CONTROL_AWB_LOCK` (`PpgScreen.kt:495-501`) để mỗi lần bật/tắt khóa AE không bao giờ ghi đè làm mất khóa AF/macro `[RT#8]`.
   - Ưu tiên `CameraInfo` mặt sau có `hasFlashUnit()` và giữ zoom `1.0f`.
   - Bổ sung một `PreviewView` tròn gọn (khoảng `56.dp`–`64.dp`, bo tròn `CircleShape`, có viền đổi màu đỏ/xanh theo `fingerDetected`) ngay phía trên/trong thẻ hướng dẫn đo của `PpgScreen.kt` kèm hướng dẫn ngắn tiếng Việt phù hợp cụm camera ngang Pixel (*"Đặt đầu ngón tay che kín ống kính chính (vòng tròn chuyển đỏ đều); trên máy cụm camera ngang như Pixel, chỉ cần để đèn flash chiếu từ mép ngón tay, không cần che kín cả đèn flash"*).
4. **Đồng hồ phiên đo neo theo thời điểm đặt tay (`PpgViewModel.kt`) `[RT#8]`**:
   - Tách riêng `guideIdleStartMs` (timeout chờ đặt tay hào phóng `45f` giây khi vẫn ở `NO_FINGER`) và `measurementStartMs` (chốt khi `snap.quality != PpgQuality.NO_FINGER`, áp dụng `MAX_SESSION_SECONDS = 35f`, và **đặt lại `measurementStartMs = null` bất cứ khi nào processor thực sự reset về `NO_FINGER` sau khi hết hysteresis** `[RT#8]`, kèm trần tổng phiên `60f` giây để không bị treo vô hạn). <!-- Updated: Validation Session 1 - apply RT#8 -->

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `app/src/main/java/vn/uit/healthos/feature/ppg/PpgSignalProcessor.kt` | Modify | ~65 LoC | Mở rộng `PpgSignalProcessorTest.kt` |
| `app/src/main/java/vn/uit/healthos/feature/ppg/PpgViewModel.kt` | Modify | ~30 LoC | Thêm unit test timeout neo theo lúc đặt tay |
| `app/src/main/java/vn/uit/healthos/feature/ppg/PpgScreen.kt` | Modify | ~85 LoC | Camera2Interop AF/Macro lock + PreviewView tròn + gợi ý visor |
| `app/src/main/res/values/strings_ppg.xml` | Modify | ~10 LoC | Chuỗi hướng dẫn cụm camera ngang Pixel 8 |
| `app/src/test/java/vn/uit/healthos/feature/ppg/PpgSignalProcessorTest.kt` | Modify | ~90 LoC | Sửa fixture tối trung tính + thêm test visor đỏ mờ, bão hòa `-G`, hysteresis |
| `app/src/test/java/vn/uit/healthos/feature/ppg/PpgViewModelTest.kt` | Create/Modify | ~60 LoC | Test đặt tay sau 15s không bị timeout 30s sớm |

## Tasks & Steps

- [x] Nâng cấp `isFingerPresent` (1a bình thường chặn bàn ấm, 1b visor Pixel 8 đỏ mờ, 2 bão hòa `-G`), thêm hysteresis chỉ bật khi `samples.isNotEmpty()` (`<= 9` khung & `<= 350 ms`, lưu `lastValidSnapshot`, `maxFrameGapMs = 750L`) trong `PpgSignalProcessor.kt` (`[RT#8]`).
- [x] Tách `guideIdleStartMs` (45s), `measurementStartMs` (35s và reset về `null` khi quay về `NO_FINGER`), và trần tổng phiên 60s trong `PpgViewModel.kt` (`[RT#8]`).
- [x] Gộp `CONTROL_AF_MODE_OFF`, `LENS_FOCUS_DISTANCE = 0f`, và `CONTROL_EXTENDED_SCENE_MODE_DISABLED` (có kiểm tra `CameraCharacteristics`) vào `Camera2CameraControl.setCaptureRequestOptions` cùng `AE_LOCK`/`AWB_LOCK` để không bị ghi đè trong `PpgScreen.kt` (`[RT#8]`).
- [x] Gắn `PreviewView` tròn gọn vào `PpgScreen.kt` cùng hướng dẫn đặt ngón tay cho cụm camera ngang Pixel 8 trong `strings_ppg.xml`.
- [x] Cập nhật đủ 3 test case cũ (`warm tabletop` giữ pass, `dark pocket` + `overexposed` trung tính, `liftingTheFingerDropsTheWindowAndRestartsTheSegment` vượt grace) và thêm test Pixel 8 đỏ mờ, bão hòa `-G`, hysteresis trong `PpgSignalProcessorTest.kt` + `PpgViewModelTest.kt` (`[RT#8]`).

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | Pixel 8 visor đỏ mờ (`Y < 45`) | Chuỗi sóng 72 BPM tại `Y=28, U=105, V=168` (`R≈84, G≈6`) | `isFingerPresent == true`, tính ra `72 ± 2 BPM` thay vì `NO_FINGER` | `PpgSignalProcessorTest.kt` |
| Critical | Bão hòa đèn flash mạnh (`Y ∈ [218, 242]`, kênh `-G`) `[RT#8]` | Chuỗi sóng 75 BPM với `R=255` bão hòa, biên độ trên `G`, `Y=225, U=108, V=149` | `isFingerPresent == true`, không mở khóa AE, tính ra `75 ± 2 BPM` qua `-G` | `PpgSignalProcessorTest.kt` |
| Critical | Bàn gỗ ấm, túi tối trung tính & ánh sáng trắng chói (không false positive) `[RT#8]` | Bàn ấm `(Y=140, U=125, V=150)`, túi tối `(Y=15, U=128, V=128)`, trắng chói `(Y=248, U=128, V=128)`, cảnh phòng `(Y=130, U=128, V=128, vStdDev=35)` | Tất cả đều trả `NO_FINGER` (`fingerDetected == false`) | `PpgSignalProcessorTest.kt` |
| High | Nhiễu khung ngắn giữa lúc đang đo 12 giây `[RT#8]` | Chèn 3 khung `!fingerPresent` (`≤ 350 ms`) tại `t=12s` rồi quay lại tín hiệu tốt (kể cả ở 15 fps) | Bộ đệm KHÔNG bị `reset()` (`maxFrameGapMs=750L`), vẫn hoàn tất đủ cửa sổ đo; vượt 9 khung hoặc `> 350 ms` mới `reset()` và reset `measurementStartMs = null` | `PpgSignalProcessorTest.kt` |
| High | Đặt tay chậm 18 giây sau khi mở màn PPG | Gửi 18s khung `NO_FINGER`, sau đó đặt tay 20s tín hiệu tốt | Không bị timeout ở `t=30s`; hoàn tất đo thành công tại `t=38s` | `PpgViewModelTest.kt` |

## Dependency Map (--deep)

- **Upstream**: Độc lập với các phase khác.
- **Downstream**: Phase 7 cập nhật hướng dẫn kiểm thử thực tế trên Pixel 8 trong `docs/demo-script.md` (`C4`).

## Verification

- `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.ppg.*"` → 100% xanh.
- `.\gradlew.bat :app:lintDebug :app:assembleBenchmark` → 0 lỗi, xác nhận không xung đột `Camera2Interop` opt-in hay R8.
- Thực nghiệm máy thật Google Pixel 8: mở *Đo nhịp tim*, che ống kính chính thấy vòng preview chuyển đỏ đều (đèn flash chiếu từ mép ngón tay), hoàn tất đo BPM ổn định trong 15–20 giây mà không báo *"Tín hiệu chưa đủ rõ sau 30 giây"*.

## Risk & Rollback

- **Rủi ro**: Bind đồng thời `Preview` và `ImageAnalysis` ở độ phân giải quá cao trên máy tầm trung có thể làm giảm tốc độ khung hình dưới 25 fps.
- **Giảm thiểu**: Giữ `PreviewView` ở `ResolutionSelector` độ phân giải thấp (`320x240` hoặc `480x360`, `PreviewView.ImplementationMode.COMPATIBLE` nếu cần hòa trộn Compose mượt), không ảnh hưởng pipeline `ImageAnalysis` YUV.
- **Rollback**: Revert riêng các file trong `feature/ppg/` nếu cần quay lại ngưỡng cũ.
