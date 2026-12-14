---
phase: 4
title: "Widget Smart Coach"
status: completed
priority: P1
effort: "1.5d"
dependencies: [3]
---

# Phase 4: Widget Smart Coach

## Goal

Widget Glance mới, responsive 3 cỡ, gộp gợi ý AI + số liệu hôm nay + nút hành động một chạm, dùng lại `WidgetUi.kt`
(`GlassPanel`, `PillButton`, `WidgetIcon`, `WidgetColors`, `ProgressRing`) để đồng bộ phong cách Vital Bloom.

## Bố cục

| Cỡ | Nội dung |
|---|---|
| 2x2 (`COMPACT`) | icon khoảnh khắc + tiêu đề gợi ý (2 dòng) + 1 nút hành động |
| 4x2 (`WIDE`) | trái: tiêu đề + body gợi ý (3 dòng) + nút hành động; phải: 3 `ProgressRing` nhỏ bước / nước / kcal [RT#15] |
| 4x3+ (`TALL`) | như WIDE + chip "sự kiện tới" (loại + giờ, vd. "Học · 7:30") và "liều thuốc tới" + dòng nhỏ `source` |

- Nút hành động theo `action`: `log_water` → +250 ml chạy ngay trong widget (`AddWaterAction` sẵn có trong
  `WidgetActions.kt`, vốn đã kiểm `WidgetAccess`); `log_meal` → mở Snap bữa ăn; `open_chat` → mở chat với prompt điền
  sẵn từ gợi ý; `walk`/`sleep_hygiene`/`none` → mở Home.
- Chạm vào thân widget → mở Home tại thẻ Coach (deep link qua `WidgetIntents`).
- Nút ⟳ (cỡ WIDE/TALL) là `ActionCallback` kiểm `access() == VISIBLE` rồi gọi `coachTrigger.poke()` [RT#8].
- Màu nhấn theo nhóm moment: nước = teal, bữa ăn = coral, ngủ = tím đêm, vận động = xanh lá; icon drawable mới.
- Privacy: `SignedOut` → "Đăng nhập để nhận gợi ý"; `Locked` → "Mở khoá app để xem". Gate áp ở widget này, trên
  `observeNudge()` không gate của phase 3 [RT#9].
- Nudge đã quá `validUntil` (vd. alarm bị trễ) → hiển thị câu tiến độ trung tính thay vì câu theo giờ [RT#2].

## Nối vào hệ thống cập nhật widget [RT#14]

- Thêm `WidgetKind.SMART_COACH` và nhánh `SMART_COACH -> SmartCoachWidget()` trong `widgetFor` (`when` đầy đủ, không
  `else`) **trong phase này**, cùng lúc lớp widget ra đời.
- Thêm `SMART_COACH` vào `STEP_DEPENDENT`, `HYDRATION_DEPENDENT`, `DASHBOARD_DEPENDENT` (vòng tiến độ đọc các số này),
  và tạo `COACH_DEPENDENT = {SMART_COACH}` (phase 5 bổ sung). Cập nhật `WidgetFormatTest.kt:24-25`.
- `WidgetAppStateWatcher` thêm nguồn `coachRepository.observeNudge().map { it?.fingerprint }.distinctUntilChanged()
  .drop(1)` → `update(COACH_DEPENDENT)`.

## Files to Create / Modify

- Create: `feature/widget/SmartCoachWidget.kt` (+ `SmartCoachWidgetReceiver`)
- Create: `res/xml/smart_coach_widget_info.xml` (min 2x2, resizable, `previewLayout`, `updatePeriodMillis=0`)
- Create: drawable icon/preview
- Modify: `AndroidManifest.xml` (receiver), `res/values/strings_widgets.xml` (`widget_coach_name`, mô tả picker)
- Modify: `feature/widget/WidgetUpdater.kt` (enum, các tập, `widgetFor`, watcher), `WidgetIntents.kt` (đích Coach)
- Modify: `app/src/test/java/vn/uit/healthos/feature/widget/WidgetFormatTest.kt`

## Tasks & Steps

1. Khung widget + privacy states + cỡ COMPACT; nối `WidgetKind` và watcher.
2. WIDE với `ProgressRing`, TALL với chip sự kiện/thuốc.
3. Nút hành động, ⟳ và deep link.
4. Ảnh preview cho picker widget.

## Verification

- `.\gradlew :app:testDebugUnitTest --tests "*WidgetFormat*"`, `.\gradlew :app:assembleDebug lintDebug`
- Thủ công trên Pixel 8 Pro: thêm widget 3 cỡ; đổi giờ máy sang 18:00, 22:30, 06:45 (sự kiện "Học Mạng" lúc 07:30) →
  widget đổi khoảnh khắc ngay (nhờ receiver đổi giờ ở phase 3); đi bộ → vòng bước cập nhật; bấm +250 ml → số nước và
  gợi ý đổi trong ≤ 2 giây cả khi offline; bật app lock → nội dung ẩn.
