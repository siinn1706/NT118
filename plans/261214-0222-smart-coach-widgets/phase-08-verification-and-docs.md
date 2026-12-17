---
phase: 8
title: "Kiểm thử & tài liệu"
status: in-progress
priority: P1
effort: "0.5d"
dependencies: [4, 5, 6, 7]
---

# Phase 8: Kiểm thử & tài liệu

## Goal

Chạy đủ cổng kiểm tra, kiểm kịch bản thật trên máy demo, cập nhật tài liệu người dùng thấy.

## Tasks & Steps

1. Android: `ak host gate -- .\gradlew assembleDebug testDebugUnitTest lintDebug`.
2. Backend: `pytest` cho backend và ai-worker.
3. Kịch bản thủ công (Pixel 8 Pro, backend qua cloudflared):
   - 06:45, lịch có "Học Mạng máy tính" 07:30, chưa ăn sáng → `PRE_EVENT_FUEL`; kiểm log backend không có tiêu đề.
   - 14:00, lần uống cuối 11:30 → `HYDRATION_GAP` + một thông báo.
   - 18:10 chưa ghi bữa tối → `MEAL_DINNER` gợi ý món theo kcal còn lại.
   - 22:20 (bedtime 23:00) → `BEDTIME_WINDDOWN`.
   - Tắt mạng, bấm +250 ml trên widget → gợi ý đổi trong ≤ 2 giây; mọi bề mặt hiện câu LOCAL. [RT#1]
   - Đổi giờ máy (18:00 → 22:20) → widget và thẻ đổi khoảnh khắc ngay. [RT#2]
   - Bật app lock → widget ẩn số liệu; thông báo trên màn hình khoá chỉ là câu chung; thẻ Home vẫn đủ số liệu sau khi
     mở khoá app. [RT#7][RT#9]
   - Đăng xuất → thông báo coach biến mất, không có thông báo/alarm nào sau đó; đăng nhập tài khoản khác không thấy gợi
     ý cũ. [RT#8]
   - Ô "Gợi ý AI" đã ẩn trong bố cục cũ vẫn ẩn; mở Home không còn gọi `/v1/dashboard/ai-advice`. [RT#14]
   - Có ≥ 3 đêm ngủ trong Health Connect → Settings hiện "Theo điện thoại"; thu hồi quyền → chuyển sang "Theo tài
     khoản" với giờ đã lưu trên server.
   - Sự kiện "Họp nhóm" sau 60 phút, chưa ăn → `PRE_EVENT_FUEL`.
   - Ghi bữa tối bằng ảnh lúc 17:15 (mealType = dinner) → không có nhắc bữa tối. [RT#6]
4. Docs: thêm mục Smart Coach vào `README.md` (danh sách widget, quyền lịch, cách tắt thông báo) và bước demo vào
   `docs/demo-script.md`; ghi endpoint mới trong tài liệu API của `server/` nếu repo có.

## Verification

- Tất cả lệnh trên xanh; checklist Success Criteria trong `plan.md` được tick với bằng chứng.
