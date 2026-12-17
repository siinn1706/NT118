---
phase: 6
title: "Thẻ Coach trên Home & Settings"
status: completed
priority: P1
effort: "1.5d"
dependencies: [3]
---

# Phase 6: Thẻ Coach trên Home & Settings

## Goal

Thẻ Coach trên Home dùng cùng `CoachRepository`. Settings có mục "Smart Coach" để chỉnh giờ ngủ/dậy, bật dùng lịch
(xin quyền đúng lúc) và bật thông báo.

## Thẻ Coach (Home)

**Vị trí [RT#14]:** thẻ Coach được vẽ trong ô `HomeTile.AI_TIP` sẵn có, giữ id `ai_tip`.

- Thứ tự và trạng thái ẩn mà người dùng đã lưu trong "Sửa bố cục" vẫn giữ nguyên.
- Không thêm tile mới, vì tile mới sẽ bị `HomeLayout.decode` nối xuống cuối.
- Nhãn của tile đổi thành "Smart Coach".

**Bỏ AI advice cũ trên mobile [RT#14]:**

- Bỏ lời gọi `getAiAdvice` trong `HomeRepository.refresh` (`HomeRepository.kt:56`) và ngừng ghi `aiAdviceJson`.
- Gỡ `aiInsightFallback` (`HomeViewModel.kt:357-358`), sửa `TodayMetricsTest.kt:41` cho khớp.
- Endpoint `/v1/dashboard/ai-advice` giữ nguyên cho web.

**Nội dung thẻ:**

- Dùng `BentoCard` và `liquidGlass`. Thẻ có icon moment, title, body, nút hành động giống widget. Khi `source=AI` thì
  thêm nhãn nhỏ "Gợi ý AI" và disclaimer thu gọn.
- Nút phụ "Hỏi thêm" mở chat với prompt điền sẵn từ gợi ý.
- Chip "vì sao" cho người dùng thấy gợi ý dựa trên gì, vd. "33 °C · 2,5 giờ chưa uống" hoặc "Học lúc 7:30".

**Dữ liệu:**

- Thẻ đọc `observeNudge()` **không gate**, nên vẫn đủ số liệu khi bật app lock (app đã được mở khoá). [RT#9]
- Mở Home thì gọi `coachTrigger.poke()`.

## Settings → Smart Coach

- Giờ đi ngủ / giờ thức:
  - Hiện giá trị đang dùng kèm nguồn: "Theo điện thoại (Health Connect)", "Theo tài khoản" hoặc "Mặc định".
  - Có nút "Lấy từ Health Connect" để xin quyền `READ_SLEEP`. Máy không có Health Connect thì ẩn nút này.
  - Có công tắc "Dùng lịch ngủ từ điện thoại", bật sẵn. Khi tắt, hoặc khi điện thoại không có dữ liệu, time picker ghi
    vào `sleep_schedule` của tài khoản.
  - Mỗi lần đổi thì gọi `coachTrigger.poke()`.
- "Dùng lịch để gợi ý":
  - Lần đầu bật, app giải thích ngắn ("Chỉ đọc loại và giờ sự kiện, tiêu đề không rời máy") rồi xin `READ_CALENDAR`.
  - Người dùng từ chối: công tắc tự tắt lại.
  - Bị từ chối vĩnh viễn: hiện nút mở App info.
- "Thông báo nhắc nhở": **một** công tắc tổng. Muốn chỉnh từng loại thì có nút "Tuỳ chỉnh từng loại" mở trang
  cài đặt kênh thông báo của hệ thống. Không làm công tắc riêng cho từng loại trong app. [RT#15]
- Thẻ Coach hiện gợi ý bật lịch một lần (đóng được) nếu chưa bật. App không bật popup xin quyền khi vừa mở.

## Files to Create / Modify

- Create: `feature/coach/CoachCard.kt`, `feature/coach/CoachSettingsSection.kt`, `feature/coach/CalendarPermission.kt`,
  `feature/coach/HealthConnectPermission.kt`
- Modify: `feature/home/HomeScreen.kt` (nhánh `AI_TIP` vẽ `CoachCard`), `HomeViewModel.kt`, `HomeRepository.kt`,
  `HomeLayout.kt` (nhãn)
- Modify: `app/src/test/.../TodayMetricsTest.kt`
- Modify: `feature/profile/SettingsScreen.kt`, `ProfileViewModel.kt`
- Modify: `res/values/strings.xml`

## Verification

- `.\gradlew :app:testDebugUnitTest :app:assembleDebug lintDebug`
- Thủ công:
  - Bố cục đã lưu, trong đó ô "Gợi ý AI" bị ẩn: sau cập nhật, thẻ Coach vẫn ẩn. Ô ở vị trí 2: thẻ Coach vẫn ở vị trí 2.
  - Bật app lock rồi mở khoá app: thẻ hiện đủ số liệu.
  - Từ chối quyền lịch: app không crash và không tự hỏi lại. Cấp quyền: chip "Học lúc …" xuất hiện.
  - Đổi giờ ngủ: thẻ và widget đổi khoảnh khắc ngay.
  - Log mạng khi mở Home không còn request `/v1/dashboard/ai-advice`.
