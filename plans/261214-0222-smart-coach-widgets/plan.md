---
title: "Smart Coach: widget + gợi ý AI theo ngữ cảnh"
description: "Widget Smart Coach, thẻ Coach trên Home và thông báo nhắc nhở, với lời gợi ý AI thay đổi theo khung giờ, nước uống, thời tiết và lịch"
status: in-progress
priority: P1
effort: "~5-7d (1 người, có AI hỗ trợ)"
tags: [widget, glance, ai, calendar, notifications]
created: 2026-12-14
---

# Smart Coach: widget + gợi ý AI theo ngữ cảnh

## Overview

App đã có 7 widget Glance (`feature/widget/`: Vital Score, Steps, Hydration, Calories, Next Dose, SOS, Ask AI) và một
endpoint gợi ý AI cho dashboard (`GET /v1/dashboard/ai-advice`, cache 45 phút, rule fallback). Plan này thêm một lớp
**Coach**: máy tự nhận biết "khoảnh khắc" hiện tại (sắp đến bữa tối, sắp giờ ngủ, lâu chưa uống nước, trời nóng, sắp
đến buổi học...) bằng luật trên thiết bị, rồi xin backend một câu gợi ý ngắn do LLM viết cho đúng khoảnh khắc đó. Câu
gợi ý hiện ở widget Smart Coach mới, thẻ Coach trên Home, một dòng gợi ý trong widget cũ, và thông báo đẩy.

Nguyên tắc: **luật quyết định *khi nào* và *nói về gì*; AI chỉ viết *câu chữ***. Không mạng hoặc AI lỗi thì vẫn có
câu gợi ý từ chuỗi soạn sẵn, nên widget không bao giờ trống.

## Quyết định đã chốt (2026-12-14)

- Lịch: xin `READ_CALENDAR`; tiêu đề sự kiện **không rời máy**. Máy phân loại sự kiện (học/thi/tập/họp/khác) theo từ
  khoá, chỉ gửi loại, số phút còn lại và thời lượng.
- Bề mặt: widget Smart Coach mới + thẻ Coach trên Home + thông báo đẩy + dòng gợi ý trong Steps/Hydration/Vital Score.
- Giờ ngủ/dậy: ưu tiên lịch ngủ trên điện thoại (Health Connect + báo thức kế tiếp), không có thì lấy theo tài khoản
  (`sleep_schedule` trong `/v1/preferences/me`), cuối cùng mặc định 23:00 / 06:30. Cũng là giờ im lặng của thông báo.
- Sự kiện loại họp (MEETING) cũng được nhắc ăn trước khi đi.
- Một người làm toàn bộ; không có deadline cố định.

## Phases

| # | Phase | Status |
|---|-------|--------|
| 1 | [Tín hiệu ngữ cảnh & bộ chọn khoảnh khắc](./phase-01-context-signals.md) | Completed |
| 2 | [Backend: endpoint coach nudge](./phase-02-coach-nudge-backend.md) | Completed |
| 3 | [Repository gợi ý & cache](./phase-03-nudge-repository-and-cache.md) | Completed |
| 4 | [Widget Smart Coach](./phase-04-smart-coach-widget.md) | Completed |
| 5 | [Gợi ý trong widget cũ](./phase-05-existing-widget-hints.md) | Completed |
| 6 | [Thẻ Coach trên Home & Settings](./phase-06-home-card-and-settings.md) | Completed |
| 7 | [Thông báo nhắc nhở](./phase-07-push-nudges.md) | Completed |
| 8 | [Kiểm thử & tài liệu](./phase-08-verification-and-docs.md) | Automated gates and docs done; manual device scenarios pending |

## Dependencies

Một người làm, thứ tự: **2 → 1 → 3 → 4 → 5 → 6 → 7 → 8**.

- Phase 2 làm đầu tiên vì phase 1 cần trường `sleep_schedule` mà phase 2 thêm vào backend.
- Phase 4 và 5 cùng sửa `WidgetUpdater.kt`, nên làm liền nhau.
- Phase 7 cần công tắc trong Settings mà phase 6 thêm vào.

## Success Criteria

- [ ] Ở 18:00 chưa ghi bữa tối, widget/thẻ Coach gợi ý món ăn tối phù hợp calo còn lại; 22:30 gợi ý chuẩn bị ngủ.
- [ ] Sau ≥ 2 giờ (giờ thức) không ghi nước, hoặc cảm giác nhiệt ≥ 32 °C, có gợi ý uống nước kèm nút +250 ml chạy
      ngay trên widget; bấm xong gợi ý đổi trong ≤ 2 giây, kể cả khi offline.
- [ ] 30–90 phút trước sự kiện lịch loại "học/thi" mà chưa ăn, có gợi ý ăn nhẹ trước khi đi; tiêu đề sự kiện không có
      trong request nào (kiểm bằng test).
- [ ] Tắt mạng / backend chết: mọi bề mặt vẫn hiện gợi ý từ chuỗi soạn sẵn, không lỗi.
- [x] (đã kiểm bằng test `NudgePolicyTest`; chưa chạy tay) Thông báo: tối đa 4/coach day, cách nhau ≥ 90 phút, không gửi trong giờ ngủ, mỗi khoảnh khắc tối đa 1 lần/coach
      day; không trùng lặp khi nhiều trigger chạy cùng lúc.
- [ ] Widget tôn trọng `WidgetPrivacy`; thông báo dùng bản công khai chung chung khi bật app lock và không gửi khi
      chưa đăng nhập; đăng xuất huỷ mọi việc nền, alarm và thông báo của coach.
- [ ] Đổi giờ máy làm gợi ý đổi ngay; nhắc trước sự kiện và giờ ngủ đến đúng giờ cả khi máy ở Doze.
- [x] `.\gradlew assembleDebug testDebugUnitTest lintDebug` xanh; `pytest` ai-worker xanh (94), test backend của coach/preferences/contract xanh (43); phần còn lại của bộ backend cần DB thật nên chưa chạy.

## Non-goals

- Không đọc dữ liệu Health Connect/wearable; không ghi vào lịch; không tự động ghi bữa ăn.
- Không chẩn đoán hay khuyên đổi thuốc (bộ lọc `_UNSAFE_TEXT_MARKERS` sẵn có, chuẩn hoá bỏ dấu, cộng chặn URL/số điện thoại — phase 2).

## Red Team Review

### Session — 2026-12-14
**Findings:** 15 (15 accepted, 0 rejected)
**Severity breakdown:** 1 Critical, 10 High, 4 Medium
Report: [261214-0935-red-team-smart-coach-widgets.md](../reports/261214-0935-red-team-smart-coach-widgets.md).
Các chỗ sửa trong phase có nhãn `[RT#n]`.

| # | Finding | Severity | Disposition | Applied To |
|---|---------|----------|-------------|------------|
| 1 | Đổi khoảnh khắc phụ thuộc worker cần mạng → offline không cập nhật | Critical | Accept | Phase 3, 4 |
| 2 | Doze/đổi giờ máy làm trễ gợi ý và thông báo | High | Accept | Phase 3, 4, 7 |
| 3 | Trigger chạy đồng thời → thông báo trùng, câu AI cũ ghi đè | High | Accept | Phase 3, 7 |
| 4 | Bedtime qua nửa đêm phá giới hạn ngày và theo dõi nước | High | Accept | Phase 1, 7 |
| 5 | Cache thời tiết chỉ trong bộ nhớ | High | Accept | Phase 1 |
| 6 | Tín hiệu nước/bữa ăn thiếu dữ liệu server, bỏ qua `mealType` | High | Accept | Phase 1, 3 |
| 7 | Thông báo bỏ qua app lock | High | Accept | Phase 7 |
| 8 | Đăng xuất không dọn job, nhật ký, thông báo | High | Accept | Phase 3, 4, 7 |
| 9 | Nguồn dữ liệu bị gate làm thẻ Home trống khi bật app lock | High | Accept | Phase 1, 3, 4, 5, 6 |
| 10 | Throttle fail-open, thiếu rate limit, ước tính chi phí sai | High | Accept | Phase 2, 3 |
| 11 | Prompt nhận chuỗi y tế tự do; trường không tồn tại | High | Accept | Phase 2 |
| 12 | Route ai-worker trùng `/health-advice`; ngân sách độ trễ | High | Accept | Phase 2 |
| 13 | Contract lỏng: facts không kiểu, thiếu timezone, bộ lọc yếu, test lộ tiêu đề hẹp | Medium | Accept | Phase 1, 2, 3 |
| 14 | Hở contract với code hiện có (`AI_TIP`, `WidgetKind`, test, vòng Hilt) | Medium | Accept | Phase 3, 4, 5, 6 |
| 15 | Phạm vi thừa (index Room, MEETING/TRAVEL, toggle từng loại, bản en) | Medium | Accept | Phase 1, 3, 4, 6, 7 |


### Whole-Plan Consistency Sweep
- Files reread: plan.md, phase-01 … phase-08.
- Decision deltas checked: 12 (gate tách khỏi nguồn dữ liệu; `recomputeLocal` + `CoachAiWorker`; alarm thay WorkManager
  hẹn giờ; coach day; thời tiết lưu bền; `mealType`; `CoachNotificationPolicy`; `CoachCleanup`; dùng lại
  `/health-advice`; `local_datetime`/`valid_until`; `AI_TIP`; bốn kênh + công tắc tổng, chỉ tiếng Việt).
- Reconciled stale references: 3 (`local_time` trong test phase 2, "Để sau", ghi chú bộ lọc ở Non-goals).
- Unresolved contradictions: 0.
