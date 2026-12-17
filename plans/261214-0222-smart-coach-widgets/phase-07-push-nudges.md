---
phase: 7
title: "Thông báo nhắc nhở"
status: completed
priority: P2
effort: "1.5d"
dependencies: [3, 6]
---

# Phase 7: Thông báo nhắc nhở

## Goal

Đẩy thông báo cho các khoảnh khắc đáng ngắt lời (nước, bữa ăn, trước sự kiện, giờ ngủ), với giới hạn chặt để không
thành spam, và không để lộ dữ liệu sức khoẻ trên màn hình khoá.

## Thiết kế

**Moment nào được thông báo:** chỉ `HYDRATION_GAP`, `HEAT_HYDRATION`, `PRE_EVENT_FUEL`, `MEAL_*` và
`BEDTIME_WINDDOWN`. Các moment còn lại chỉ hiện ở widget và thẻ Home.

**Kênh [RT#15]:** bốn kênh `coach_water`, `coach_meal`, `coach_bedtime`, `coach_pre_event`, đều mức DEFAULT. Người
dùng tắt từng loại bằng cài đặt kênh của Android; trong app chỉ có công tắc tổng `coachNotificationsEnabled`.

**`NudgePolicy`** là hàm thuần, có test. Nó cho phép gửi khi đủ các điều kiện sau:

- người dùng đã đăng nhập [RT#8];
- công tắc tổng đang bật;
- đang ngoài giờ ngủ;
- hôm nay (theo **coach day**) đã gửi dưới 4 thông báo [RT#4];
- đã qua ít nhất 90 phút từ thông báo trước;
- moment này chưa được gửi trong coach day hiện tại;
- nudge chưa quá `validUntil` [RT#2];
- liều thuốc kế tiếp còn hơn 30 phút;
- app không ở foreground.

Riêng `BEDTIME_WINDDOWN` được gửi ở mép đầu giờ ngủ.

**Gửi nguyên tử [RT#3]:** kiểm `NudgePolicy` và ghi nhật ký gửi diễn ra trong **cùng một** `store.edit {}` của
`healthos_coach`, và chỉ post notification khi lần edit đó quyết định gửi. Hai lần chạy đồng thời không thể cùng gửi.

**Riêng tư [RT#7]:** `CoachNotificationPolicy` làm theo `DoseNotificationPolicy` (`DoseAlarmReceiver.kt:37-46`).

- `WidgetAccess.VISIBLE`: nội dung đầy đủ, gồm title, body và action.
- `LOCKED` (app lock bật):
  - `VISIBILITY_PRIVATE`, với `publicVersion` chung chung ("HealthOS có gợi ý mới cho bạn");
  - phần chi tiết chỉ hiện khi đã mở khoá máy;
  - action đặt `setAuthenticationRequired(true)`.
- `SIGNED_OUT`: không gửi.
- Kênh đặt `lockscreenVisibility = VISIBILITY_PRIVATE`.

**Action:**

- "+250 ml" (với nudge nước) và "Để sau" đi qua `CoachNotificationReceiver`, khai báo `exported="false"`, dùng
  `PendingIntent` `FLAG_IMMUTABLE`. Receiver kiểm lại `access() == VISIBLE` trước khi ghi, giống `WidgetActions.kt:19`.
- "Ghi bữa" mở Snap bữa ăn.
- "Để sau" chỉ đóng thông báo; moment đã được ghi là đã gửi trong coach day nên không nhắc lại. Không tạo trạng
  thái snooze riêng. [RT#15]

**Thời điểm:** việc kích hoạt đến từ `recomputeLocal()` của phase 3, sau mỗi lần nudge đổi, nên chạy được cả khi
offline [RT#1]. `PRE_EVENT_FUEL` và `BEDTIME_WINDDOWN` đến đúng giờ nhờ alarm exact của `CoachTickScheduler`.
Phase này không dùng WorkManager hẹn giờ riêng. [RT#2]

**Dọn khi đăng xuất [RT#8]:** `CoachCleanup` huỷ thêm mọi thông báo của bốn kênh coach. Nhật ký gửi nằm trong
`healthos_coach`, nên đã được xoá cùng store.

## Files to Create / Modify

- Create: `feature/coach/NudgePolicy.kt`, `feature/coach/CoachNotificationPolicy.kt` + tests
- Create: `feature/coach/CoachNotifier.kt`, `feature/coach/CoachNotificationReceiver.kt`
- Modify: `feature/coach/CoachRepository.kt` (gọi notifier), `feature/coach/CoachCleanup.kt`, `AndroidManifest.xml`,
  `strings.xml`

## Verification

- `.\gradlew :app:testDebugUnitTest --tests "*NudgePolicy*" --tests "*CoachNotificationPolicy*"`. Các ca cần có:
  - giới hạn ngày và khoảng cách giữa hai thông báo;
  - bedtime 00:30 với `now` = 23:45 rồi 00:05: không gửi lần hai;
  - liều thuốc sắp tới;
  - app đang ở foreground;
  - chưa đăng nhập;
  - app lock bật: dùng public version và action yêu cầu xác thực;
  - nudge đã quá `validUntil`;
  - hai lần gọi đồng thời chỉ post một thông báo.
- Thủ công:
  - Hai giờ không uống nước: có đúng một thông báo. Bấm "+250 ml": lượng nước tăng, widget cập nhật, và trong 90 phút
    không có thông báo nước nào nữa.
  - Bật app lock: màn hình khoá chỉ hiện câu chung chung.
  - Đăng xuất: thông báo cũ biến mất, và không có thông báo mới.
