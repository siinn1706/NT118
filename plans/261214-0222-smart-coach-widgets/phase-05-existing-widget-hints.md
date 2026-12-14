---
phase: 5
title: "Gợi ý trong widget cũ"
status: completed
priority: P2
effort: "0.5d"
dependencies: [3]
---

# Phase 5: Gợi ý trong widget cũ

## Goal

Thêm một dòng gợi ý ngắn, đúng chủ đề, vào Steps, Hydration và Vital Score khi widget đủ cao — không làm vỡ bố cục
nhỏ nhất hiện có.

## Thiết kế

- Hàm thuần `WidgetHint.forKind(kind, nudge, metrics): String?`:
  - Hydration: chỉ hiện khi moment là `HYDRATION_GAP`/`HEAT_HYDRATION` (dùng `title` của nudge), không thì câu tiến độ
    cục bộ ("Còn 750 ml, ~3 cốc nữa").
  - Steps: `MOVE_NUDGE` → title nudge; không thì "Còn 2.400 bước ≈ 20 phút đi bộ".
  - Vital Score: luôn là `title` của nudge hiện tại.
- Chỉ hiện ở cỡ cao (thêm một mốc `SizeMode.Responsive` nếu widget đó chưa có), 1 dòng, `maxLines = 1`.
- Các widget này đọc `CoachRepository.observeNudge()` (không gọi mạng) qua `WidgetPrivacy.gate` như số liệu của
  chúng; thêm `HYDRATION`, `STEPS`, `VITAL_SCORE` vào `COACH_DEPENDENT` và cập nhật `WidgetFormatTest` nếu test có
  khẳng định tập này. [RT#9][RT#14]

## Files to Create / Modify

- Create: `feature/widget/WidgetHint.kt` + `WidgetHintTest`
- Modify: `feature/widget/HydrationWidget.kt`, `StepsWidget.kt`, `VitalScoreWidget.kt`, `WidgetUpdater.kt`
- Modify: `res/xml/*_widget_info.xml` chỉ khi cần cho phép resize cao hơn

## Verification

- `.\gradlew :app:testDebugUnitTest --tests "*WidgetHint*"`
- Thủ công: widget cỡ nhỏ nhất trông y như trước; cỡ cao có dòng gợi ý.
