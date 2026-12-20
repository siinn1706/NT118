---
phase: 6
title: "Offline Medication OCR Parser, Drops Form & Scan Sheet Guards"
status: pending
priority: P1
effort: "1d"
dependencies: []
---

# Phase 6: Offline Medication OCR Parser, Drops Form & Scan Sheet Guards

## Goal

Loại bỏ toàn bộ các lỗi nhận dạng giờ uống, dạng thuốc và tên thuốc trên đơn/vỏ thuốc Việt-Anh thực tế của `MedLabelParser` (`U6`), bật hỗ trợ dạng thuốc nhỏ (`drops`, đã có sẵn trên backend `MedicationFormEnum.DROPS`), và vá lỗi vuốt ẩn kẹt trạng thái trên `MedLabelScanSheet` (`U25`).

## Findings Addressed

- **`U6` (High)**: `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelParser.kt:33-105, 207-235, 305-336, 476-530`, `MedPlanFormScreen.kt:46-51` —
  1. `H_TIME_REGEX` nhận nhầm khoảng thời gian (`"trước ăn 1h"`, `"sau ăn 2h"`, `"cách 8h"`, `"mỗi 6h khi sốt"`, `"kéo dài 12h"`) thành báo thức `01:00`, `02:00`, `08:00`, `06:00` rồi thoát sớm, bỏ qua `"sáng/trưa/chiều/tối"` và `"ngày N lần"`.
  2. `COLON_TIME_REGEX` bắt nhầm dấu giờ in đơn/tái khám (`"Ngày kê: 18/12/2026 14:35"`).
  3. Chưa có quy đổi tần suất giãn cách (`"cách 8h"`, `"mỗi 6h"`, `"every 8 hours"`, `"q8h"` → 3–4 lần/ngày) và xử lý thuốc uống khi cần PRN (`"khi sốt"`, `"khi đau"`).
  4. Thiếu dạng `drops` (`"nhỏ mắt"`, `"nhỏ mũi"`, `"nhỏ tai"`, `"eye drops"`) khiến `"LOTEPREDNOL 0,5% Nhỏ mắt 4 lần/ngày"` bị rơi về `"tablet"`.
  5. `extractName` bỏ cả dòng khi gặp dòng gộp `"1. Amoxicillin 500mg - Ngày uống 2 lần"` hoặc `"Rx Thuốc kê đơn Amoxicillin 500mg"`, để dòng hành chính `"Tuổi: 42"` thắng thuốc không hàm lượng (`"Smecta"`), và không cắt tiền tố dạng thuốc ở đầu dòng (`"Viên nén bao phim Paracetamol 500mg"`).
- **`U25` (Low)**: `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelScanSheet.kt:85-88, 121-126` — `ModalBottomSheet` thiếu `sheetGesturesEnabled = !busy` và `confirmValueChange`, làm vuốt xuống giữa lúc chạy OCR kẹt `showScanSheet = true` nếu OCR trả lỗi.

## Pre-Execution Scout Pass (--deep)

- [x] Đọc `app/src/test/java/vn/uit/healthos/feature/meds/ocr/MedLabelParserTest.kt` để bảo toàn 100% test case hiện có khi mở rộng parser.
- [x] Kiểm tra `app/src/main/res/values/strings_meds.xml` và `MedPlanFormScreen.kt` (và các nơi map label của `form` như `MedsScreen.kt` nếu có) để đảm bảo hiển thị tiếng Việt nhất quán cho `"drops"`.

## Thiết kế & Quyết định kỹ thuật

1. **Chống nhận nhầm giờ tương đối & giờ in đơn (`MedLabelParser.kt`)**:
   - Trước khi chạy `H_TIME_REGEX` trên mỗi dòng không phải `isAdminNoise`, kiểm tra cửa sổ ngữ cảnh liền trước (`~28` ký tự trên `foldedLine`) và liền sau (`~15` ký tự): từ chối bất kỳ khớp `Xh` nào (khi không có phút và không đi sau `"lúc"`/`"vào"`) nếu liền trước có cụm chỉ khoảng thời gian/bữa ăn:
     `(?:truoc|sau)(?:\s+bua)?\s+an`, `cach(?:\s+nhau)?(?:\s+it\s+nhat)?(?:\s+moi)?`, `cach\s+bua\s+an`, `moi`, `trong(?:\s+vong)?`, `keo\s+dai`, `tac\s+dung`, `khoang`, `every`, `after`, `before`, `for`, hoặc nằm trong khoảng `4h - 6h` đi sau `cach`/`moi`.
   - Trước khi chạy `COLON_TIME_REGEX`, loại bỏ mọi cụm `DATE_REGEX` kèm giờ `HH:mm` theo sau (ví dụ `18/12/2026 14:35`) và bổ sung `"ngay ke"`, `"ngay in"`, `"gio in"`, `"ngay kham"`, `"tai kham"` vào `ADMIN_NOISE_PHRASES`.
2. **Hỗ trợ tần suất giãn cách Việt-Anh & PRN (`MedLabelParser.kt`)**:
   - Bổ sung `INTERVAL_HOURS_REGEX` nhận các mẫu:
     - Tiếng Việt: `\b(?:cach(?:\s+nhau)?(?:\s+moi)?|moi)\s*(4|6|8|12|24)\s*(?:h|gio)\b` (và dải `\b(?:cach(?:\s+nhau)?|moi)\s*4\s*[-–]\s*6\s*(?:h|gio)\b`)
     - Tiếng Anh / viết tắt y khoa: `\bevery\s+(4|6|8|12|24)\s*(?:h|hrs?|hours?)\b`, `\bq(4|6|8|12|24)h\b`.
   - Quy đổi sang khung giờ uống (chạy ở Bước 3 cùng `FREQ_*` nếu không có giờ tường minh hay buổi `sáng/trưa/chiều/tối`):
     - `24h` → 1 lần/ngày `["08:00"]`
     - `12h` → 2 lần/ngày `["08:00", "20:00"]`
     - `8h` → 3 lần/ngày `["08:00", "14:00", "22:00"]` (hoặc `["08:00", "13:00", "20:00"]` khớp chuẩn 3 lần/ngày hiện tại — chọn `["08:00", "13:00", "20:00"]` để nhất quán toàn bộ test 3 lần/ngày)
     - `6h` → 4 lần/ngày `["08:00", "12:00", "17:00", "21:00"]`
     - Riêng thuốc có chỉ định PRN (`"khi sot"`, `"khi dau"`, `"khi can"`, `"as needed"`, `"prn"`): giữ câu hướng dẫn đầy đủ trong `instructions` (ví dụ `"Mỗi 6h uống 1 viên khi sốt"`), và nếu có tần suất giãn cách `"mỗi 6h"` khi sốt thì không tạo báo thức sai `06:00` (trả `emptyList()` cho PRN thuần, hoặc chỉ giữ lịch nếu người dùng có chỉ định đều đặn không gắn PRN — với `"Mỗi 6h uống 1 viên khi sốt"` có thể trả `emptyList()` + `instructions` chứa `"Mỗi 6h uống 1 viên khi sốt"` để người dùng chủ động bật giờ nếu muốn, tuyệt đối không tạo `["06:00"]`!).
3. **Hỗ trợ dạng thuốc `"drops"` và `"other"` (`MedLabelParser.kt`, `MedPlanFormScreen.kt`)**:
   - Thêm `"drops" to R.string.meds_form_drops` (*"Thuốc nhỏ"*) vào `MED_FORMS` trong `MedPlanFormScreen.kt:46-51` (khớp trực tiếp `MedicationFormEnum.DROPS = "drops"` đã có sẵn ở `server/backend/app/models/core.py:172` và `schemas/medications.py:28` — không cần migration DB!).
   - Trong `MedLabelParser.kt`, kiểm tra `DROPS_KEYWORDS` (`"nho mat"`, `"nho mui"`, `"nho tai"`, `"thuoc nho"`, `"nho giot"`, `"eye drops"`, `"ear drops"`, `"nasal drops"`, `"ophthalmic"`) → trả `"drops" to true` trước `LIQUID_KEYWORDS` và `TABLET_KEYWORDS`, và kiểm tra `OTHER_FORM_KEYWORDS` (`"thuoc boi"`, `"kem boi"`, `"thuoc mo"`, `"xit mui"`, `"xit hong"`, `"cream"`, `"ointment"`, `"nasal spray"`, `"inhaler"`) → `"other" to true`.
4. **Cải thiện trích xuất tên thuốc (`extractName`, `cleanDrugName`, `ADMIN_NOISE_PHRASES`)**:
   - Bổ sung cụm nhân khẩu học/đơn thuốc Việt Nam vào `ADMIN_NOISE_PHRASES`: `"tuoi"`, `"gioi tinh"`, `"nam sinh"`, `"bhyt"`, `"so the"`, `"ma bn"`, `"ngay kham"`, `"ngay ke"`, `"ngay in"`, `"gio in"`, `"tai kham"`, `"loi dan"`, đồng thời trừ điểm mạnh cho dòng dạng `"<Nhãn>: <chỉ gồm số>"` (`"Tuổi: 42"`).
   - Bổ sung `LEADING_FORM_PREFIX` trong `cleanDrugName` cắt các tiền tố dạng bào chế/Rx ở đầu dòng (`"Rx"`, `"Thuốc kê đơn"`, `"Viên nén bao phim"`, `"Viên nang cứng"`, `"Thuốc nhỏ mắt"`, `"Hỗn dịch uống"`, `"Dung dịch uống"`).
   - Trong `extractName`: nếu một dòng có khớp `STRENGTH_REGEX` và phần đứng trước hàm lượng sau khi làm sạch (`cleanDrugName`) có ≥ 2 chữ cái và không phải toàn `PURE_FORM_WORDS`, vẫn đưa tiền tố đó vào tập ứng viên ngay cả khi phần sau của dòng có cụm tần suất (`isDosageLine`) hoặc `"thuốc kê đơn"` (`"1. Amoxicillin 500mg - Ngày uống 2 lần"`, `"Cefuroxim 500mg BID"`, `"Rx Thuốc kê đơn Amoxicillin 500mg"`).
5. **Khóa vuốt ẩn `MedLabelScanSheet` khi đang bận (`U25`) `[RT#13]`**:
   - Trong `MedLabelScanSheet.kt:85-126`: giữ đúng API `rememberBottomSheetState` của Compose BOM `2026.11.01` (không dùng `rememberModalBottomSheetState` không khớp chữ ký `[RT#13]`), di chuyển khai báo `val busy = capturing || scanning` và `val latestBusy by rememberUpdatedState(busy)` lên **trước** `rememberBottomSheetState(...)` (tránh forward reference và tránh closure `confirmValueChange` bị đóng băng giá trị `false` cũ trong `rememberSaveable` `[RT#13]`).
   - Truyền `enabledValues = if (busy) setOf(SheetValue.Expanded) else setOf(SheetValue.Hidden, SheetValue.Expanded)` (hoặc `confirmValueChange = { !latestBusy || it != SheetValue.Hidden }` đúng tham số BOM), `sheetGesturesEnabled = !busy`, và `properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !busy)` vào `ModalBottomSheet`. <!-- Updated: Validation Session 1 - apply RT#13 -->

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelParser.kt` | Modify | ~110 LoC | Mở rộng toàn diện `MedLabelParserTest.kt` |
| `app/src/main/java/vn/uit/healthos/feature/meds/MedPlanFormScreen.kt` | Modify | ~5 LoC | Thêm chip `"drops"` khớp backend `MedicationFormEnum.DROPS` |
| `app/src/main/res/values/strings_meds.xml` | Modify | ~3 LoC | Thêm `meds_form_drops` (*"Thuốc nhỏ"*) |
| `app/src/main/java/vn/uit/healthos/feature/meds/ocr/MedLabelScanSheet.kt` | Modify | ~10 LoC | Khóa swipe gesture khi `busy` |
| `app/src/test/java/vn/uit/healthos/feature/meds/ocr/MedLabelParserTest.kt` | Modify | ~140 LoC | Thêm ≥ 12 regression test cases bao phủ mọi mẫu lỗi thực tế |

## Tasks & Steps

- [x] Guard `H_TIME_REGEX` chống khoảng giờ tương đối và lọc cụm `DATE_REGEX + HH:mm` trước `COLON_TIME_REGEX` trong `MedLabelParser.kt`.
- [x] Thêm `INTERVAL_HOURS_REGEX` (`cách 8h`, `mỗi 6h`, `every 8 hours`, `q8h`) và nhận diện chỉ định PRN (`khi sốt`, `khi đau`, `as needed`).
- [x] Thêm `DROPS_KEYWORDS` (`"drops"`), `OTHER_FORM_KEYWORDS` (`"other"`) vào `MedLabelParser.kt` và chip `"drops"` vào `MedPlanFormScreen.kt` + `strings_meds.xml`.
- [x] Cải thiện `extractName` (cho phép tiền tố trước `STRENGTH_REGEX` trên dòng gộp `Drug + Frequency` & `"Rx Thuốc kê đơn"`), thêm `LEADING_FORM_PREFIX` và mở rộng `ADMIN_NOISE_PHRASES` nhân khẩu học đơn thuốc.
- [x] Di chuyển `val busy` + `val latestBusy by rememberUpdatedState(busy)` lên trước `rememberBottomSheetState`, áp dụng `enabledValues`/`confirmValueChange`, `sheetGesturesEnabled = !busy` và `shouldDismissOnBackPress = !busy` trong `MedLabelScanSheet.kt` (`[RT#13]`).
- [x] Bổ sung bộ test bảng đầy đủ trong `MedLabelParserTest.kt` cho toàn bộ mẫu test thực tế từ báo cáo Pixel 8 và review `--ultra`.

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | Khoảng giờ bữa ăn không ghi đè buổi uống | `"Omeprazol 20mg\nNgày uống 2 lần sáng tối, uống trước ăn 1h"` & `"Uống trước ăn 2h"` | `["08:00", "20:00"]` (không có `01:00`); riêng `"Uống trước ăn 2h"` không ra `["02:00"]` | `MedLabelParserTest.kt` |
| Critical | Tần suất giãn cách Việt & Anh | `"Cách 8h uống 1 viên"`, `"Take 1 tablet every 8 hours"`, `"Mỗi 6h uống 1 viên khi sốt"` | 3 lần/ngày `["08:00", "13:00", "20:00"]` cho `cách 8h`/`every 8 hours`; PRN `"khi sốt"` không tạo báo thức `06:00` | `MedLabelParserTest.kt` |
| High | Thuốc nhỏ mắt | `"LOTEPREDNOL 0,5%\nNhỏ mắt 4 lần/ngày"` | `name="LOTEPREDNOL"`, `strength="0,5%"`, `form="drops"`, `doseTimes=4x` | `MedLabelParserTest.kt` |
| High | Dòng đơn thuốc gộp & tiêu đề `"Rx Thuốc kê đơn"` | `"1. Amoxicillin 500mg - Ngày uống 2 lần, mỗi lần 1 viên"`, `"Rx Thuốc kê đơn Amoxicillin 500mg"`, `"Viên nén bao phim Paracetamol 500mg"` | Trích đúng `"Amoxicillin"` / `"Paracetamol"`, không bao giờ rỗng `""` | `MedLabelParserTest.kt` |
| High | Dòng nhân khẩu học & giờ in đơn | `"Tuổi: 42\nNgày kê: 18/12/2026 14:35\n1. Smecta\nNgày uống 2 lần"` | `name="Smecta"` (không chọn `"Tuổi: 42"`), `doseTimes=["08:00","20:00"]` (không bị `14:35` cướp) | `MedLabelParserTest.kt` |
| Medium | Giữ nguyên tương thích giờ tường minh | `"Paracetamol 500mg\nUống lúc 8h30 và 20h"` | Vẫn trích chính xác `["08:30", "20:00"]` | `MedLabelParserTest.kt` |

## Dependency Map (--deep)

- **Upstream**: Không phụ thuộc phase khác (backend `MedicationFormEnum.DROPS` đã sẵn sàng tại `models/core.py:172`).
- **Downstream**: Không chặn phase nào khác; Phase 7 chạy lại toàn bộ `:app:testDebugUnitTest` và `:app:assembleBenchmark`.

## Verification

- `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.meds.*"` → 100% xanh.
- `.\gradlew.bat :app:lintDebug :app:assembleBenchmark` → 0 lỗi.

## Risk & Rollback

- **Rủi ro**: Chặn quá tay `H_TIME_REGEX` có thể bỏ sót các mẫu giờ hợp lệ dạng `"8h - 20h"` hoặc `"Sáng 7h, tối 19h"`.
- **Giảm thiểu**: Chỉ loại trừ `Xh` không có phút khi có tiền tố khoảng thời gian/bữa ăn rõ ràng (`trước ăn`, `sau ăn`, `cách`, `mỗi`, `trong`, `kéo dài`, `every`, `after`, `before`), và khóa bảo vệ bằng các test case `"8h - 20h"`, `"7h30"`, `"20h"` sẵn có trong `MedLabelParserTest.kt`.
- **Rollback**: Revert cô lập các file dưới `feature/meds/`.
