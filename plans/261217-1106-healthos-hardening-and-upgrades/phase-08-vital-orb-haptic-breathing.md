---
phase: 8
title: "Tính năng 4: Tập thở dẫn nhịp xúc giác trên VitalOrb"
status: completed
priority: P2
effort: "1d"
dependencies: [3, 4]
---

# Phase 8: Tính năng 4 — Tập thở dẫn nhịp xúc giác trên VitalOrb

## Goal

Khép kín vòng lặp giữa Smart Coach (`BEDTIME_WINDDOWN` / `SLEEP_HYGIENE`), Camera PPG (nhịp tim nghỉ cao) và component biểu tượng `VitalOrb` bằng một bài tập thở 60 giây có dẫn nhịp xúc giác (haptic biofeedback), không thêm tab mới và không thêm thư viện ngoài.

## Thiết kế & Quyết định kỹ thuật

1. **Máy trạng thái nhịp thở thuần Kotlin (`BreathingCycle.kt`):**
   - Hỗ trợ 2 chế độ chọn nhanh qua `GlassSegmentedControl`:
     - **4-7-8 (Dễ ngủ — mặc định cho `SLEEP_HYGIENE`):** Hít vào 4s → Giữ hơi 7s → Thở ra chậm 8s (3 chu kỳ ≈ 57–60 giây).
     - **4-4-4-4 (Cân bằng nhịp tim — mặc định khi mở từ PPG):** Hít 4s → Giữ 4s → Thở ra 4s → Nghỉ 4s (60 giây).
   - Hàm thuần `BreathingCycle.frameAt(elapsedMs, mode)` trả về `BreathingFrame(phase, phaseRemainingSec, totalRemainingSec, orbScale [0.72f..1.08f], completed)`.
   - Tôn trọng `LocalReducedMotion`: khi tắt hiệu ứng chuyển động, giữ `orbScale = 1.0f` và chỉ cập nhật đồng hồ đếm + nhãn pha + vòng tiến trình tĩnh.
2. **Dẫn nhịp xúc giác bằng motor rung tuyến tính (`BreathingHaptics.kt`):**
   - Trên API 31+ (Pixel 8 có motor LRA), kiểm tra `vibrator.areAllPrimitivesSupported(PRIMITIVE_LOW_TICK, PRIMITIVE_SLOW_RISE)` để phát xung mềm khi bắt đầu pha *Hít vào* (`PRIMITIVE_SLOW_RISE`), nhịp nhẹ khi chuyển sang *Giữ hơi* (`PRIMITIVE_LOW_TICK`), và xung giảm dần khi *Thở ra* → người dùng nhắm mắt vẫn bắt đúng nhịp.
   - Fallback API 29–30 bằng `VibrationEffect.createOneShot` biên độ thấp.
   - Có nút bật/tắt rung ngay trên góc sheet; **luôn** gọi `vibrator.cancel()` trong `DisposableEffect.onDispose` và `LifecycleEventEffect(ON_STOP)`.
3. **3 điểm chạm tự nhiên (Zero Tab Clutter):**
   - **Điểm 1 — `CoachCard.kt:113-125`:** Khi `nudge.action == CoachAction.SLEEP_HYGIENE` (hiện đang rơi vào `else -> Unit`), hiển thị nút `PrimaryButton("Thở thư giãn 1 phút")` mở `BreathingSheet(initialMode = BreathingMode.CALM_478)`.
   - **Điểm 2 — `SmartCoachWidget.kt`, `WidgetIntents.kt` & `MainActivity.kt` `[RT#6]`:** Thêm `WidgetIntents.Destination.BREATHING` để bấm nút trên `SmartCoachWidget` ở khoảnh khắc `BEDTIME_WINDDOWN` mở `BreathingSheet` trên `HomeRoute`. **Giữ nguyên `HomeRoute` là `@Serializable data object` singleton** (tránh phá mọi chỗ gọi `getBackStackEntry(HomeRoute)`), truyền tín hiệu mở `BreathingSheet` qua state/event riêng (`pendingBreathingRequest` lưu trong Activity ViewModel / `SavedStateHandle`) và **chỉ chuyển xuống `AppNavHost` khi `gate == LockGate.Open`** (`MainActivity.kt:198`) để không bao giờ mở hay rung phía sau `AppLockOverlay` lúc warm-start.
   - **Điểm 3 — `PpgScreen.kt` (`PpgPhase.RESULT`):** Khi `finalBpm >= 90`, hiển thị gợi ý nhẹ `SecondaryButton("Nhịp tim hơi nhanh — Thở chậm 1 phút rồi đo lại")` mở `BreathingSheet(initialMode = BreathingMode.BOX_4444)`; khi hoàn tất 60 giây có nút `"Đo lại nhịp tim"` gọi thẳng `onStart()` để đối chiếu nhịp tim hạ xuống!

## Files to Create / Modify

- Create: `app/src/main/java/vn/uit/healthos/feature/coach/breathing/BreathingCycle.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/coach/breathing/BreathingHaptics.kt`
- Create: `app/src/main/java/vn/uit/healthos/feature/coach/breathing/BreathingSheet.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/coach/CoachCard.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/home/HomeScreen.kt`, `HomeGraph.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/ppg/PpgScreen.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/widget/WidgetIntents.kt`, `SmartCoachWidget.kt`
- Modify: `app/src/main/java/vn/uit/healthos/MainActivity.kt`, `navigation/AppNavHost.kt`, `navigation/Destinations.kt`
- Modify: `app/src/main/res/values/strings_coach.xml`, `strings_ppg.xml`
- Create test: `app/src/test/java/vn/uit/healthos/feature/coach/breathing/BreathingCycleTest.kt`

## Tasks & Steps

- [x] Viết `BreathingCycle` thuần Kotlin (4-7-8, 4-4-4-4, biên hoàn tất 60s, scale mượt) + `BreathingCycleTest`.
- [x] Viết `BreathingHaptics` (API 31+ `VibrationEffect.Composition` có kiểm tra hỗ trợ primitive, fallback API 29–30, hủy rung ở `ON_STOP`).
- [x] Xây `BreathingSheet` tái sử dụng `VitalOrb` (đã đạt tương phản WCAG AA từ Phase 4), có công tắc tắt rung và nút hành động cuối buổi (đóng hoặc `"Đo lại nhịp tim"`).
- [x] Nối vào `CoachCard` (`SLEEP_HYGIENE`), `SmartCoachWidget` (`WidgetIntents.Destination.BREATHING` qua `pendingBreathingRequest` giữ nguyên `HomeRoute` là `data object` và chỉ kích hoạt khi `gate == LockGate.Open` `[RT#6]`), và `PpgScreen` (`finalBpm >= 90`).

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → `BreathingCycleTest` & `WidgetIntentsTest` xanh.
- Thử trên Pixel 8: chỉnh giờ máy đến 22:20 (giờ ngủ 23:00) → `CoachCard` hiện nút `"Thở thư giãn 1 phút"` → bấm mở `BreathingSheet`, cảm nhận xung rung chuyển pha rõ ràng; khóa màn hình giữa chừng thì rung tắt lập tức.
