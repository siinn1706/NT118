---
phase: 2
title: "Backend: endpoint coach nudge"
status: completed
priority: P1
effort: "1.5d"
dependencies: []
---

# Phase 2: Backend: endpoint coach nudge

## Goal

`POST /v1/coach/nudge` nhận khoảnh khắc và facts đã làm sạch từ máy, rồi trả một câu gợi ý ngắn do LLM viết. Endpoint
có rate limit, cache, throttle fail-closed, lọc nội dung nguy hiểm và rule fallback. Phần gọi AI **dùng lại**
`/api/ai/health-advice` của ai-worker thay vì dựng pipeline thứ hai. [RT#12]

## Contract

Pydantic, mọi model `extra="forbid"` [RT#13]:

```python
class CoachFacts(BaseModel, extra="forbid"):
    kcal_left: conint(ge=-5000, le=10000) | None = None
    water_ml: conint(ge=0, le=10000) | None = None
    water_target_ml: conint(ge=0, le=10000) | None = None
    minutes_since_water: conint(ge=0, le=1440) | None = None
    steps: conint(ge=0, le=100000) | None = None
    step_goal: conint(ge=0, le=100000) | None = None
    apparent_temp_c: confloat(ge=-30, le=60) | None = None
    outdoor_warning: Literal["NONE", "HIGH_AQI", "HIGH_UV", "HIGH_AQI_AND_UV"] = "NONE"
    event_kind: Literal["CLASS", "EXAM", "WORKOUT", "MEETING", "OTHER"] | None = None
    event_starts_in_min: conint(ge=0, le=180) | None = None
    event_duration_min: conint(ge=0, le=720) | None = None
    meals_logged: conlist(Literal["BREAKFAST", "LUNCH", "DINNER"], max_length=3) = []
    indoor_only: bool = False

class CoachNudgeRequest(BaseModel, extra="forbid"):
    moment: CoachMomentEnum
    locale: Literal["vi", "en"] = "vi"
    local_datetime: AwareDatetime        # ISO 8601 có offset, vd. 2026-12-14T06:40:00+07:00
    valid_until: AwareDatetime           # do selector trên máy tính
    facts: CoachFacts
```

Response (`DataEnvelope`): `moment`, `title` (≤ 40 ký tự), `body` (≤ 140 ký tự), `action` ∈ `log_water, log_meal,
open_chat, walk, sleep_hygiene, none`, `source` ∈ `ai, rule`, `expires_at` (= `valid_until` của request),
`disclaimer`.

Vì sao có timezone: server không lưu múi giờ người dùng. `local_datetime` có offset là căn cứ để tính "bữa hôm nay" theo
ngày địa phương và tính TTL. [RT#13]

## Thiết kế

- **Rate limit của route [RT#10]:** `Depends(user_rate_limiter(30, 3600, "coach_nudge"))` theo quy ước fail-closed
  sẵn có (`core/rate_limit.py:242`). Vượt thì trả 429; client đã có câu LOCAL nên không ảnh hưởng hiển thị.
- **Ngân sách LLM [RT#10]:** throttle riêng 6 lần/giờ và trần 12 lần/ngày cho mỗi người. Khi Redis lỗi thì **fail
  closed**, tức trả rule fallback; không dùng lại `_throttle_allows_live_ai` (hàm đó fail-open). Thực tế client chỉ
  xin AI khi khoảnh khắc đổi (phase 3), khoảng 8–12 lần mỗi ngày.
- **Ngữ cảnh phía server [RT#11]:** chỉ thêm `_sanitize_profile(...)` (tuổi, giới, chiều cao, cân nặng, BMI) và số
  kcal đã ăn trong ngày địa phương, server tự tính từ meal theo `local_datetime`. **Không** dùng
  `ai_chat_context.build_user_context` và không đưa dị ứng, bệnh, thuốc hay bất kỳ chuỗi tự do nào vào prompt.
- **Cache:** Redis theo `(user, locale, moment, hash(facts đã làm tròn))`, TTL = `min(45 phút, valid_until - now)`.
  Prompt yêu cầu **không ghi số chính xác hay thay đổi theo phút** (dùng "sắp vào lớp", "vài cốc nước"), vì câu chữ có
  thể được dùng lại cho facts gần giống. [RT#13]
- **Gọi AI [RT#12]:** dùng lại `_call_ai_worker_health_advice` với `dominant_signal = <moment>`, `surface =
  "coach"`, `evidence` dựng từ `CoachFacts`. Trong ai-worker, `generate_health_advice` thêm nhánh cho
  `surface == "coach"`: chỉ dẫn viết ngắn và hợp khoảnh khắc, giới hạn độ dài, deadline cho từng request (2,5 s, truyền
  xuống `complete_json`), và **không** thử lại khi không hỗ trợ `response_format`. Kết quả rule do AI lỗi được cache
  10 phút, để không gọi lại liên tục.
- **Hậu kiểm [RT#13]:** chuẩn hoá NFKD và bỏ dấu trước khi so `_UNSAFE_TEXT_MARKERS`; loại câu có URL, email hoặc số
  điện thoại; vượt 40/140 ký tự thì loại (không cắt); `action` phải hợp lệ. Hỏng bước nào thì trả rule fallback.
- **Rule fallback:** bảng câu theo `moment × locale`, có chèn facts (vd. "Còn {kcal_left} kcal cho hôm nay, bữa tối
  nhẹ với cá hoặc đậu phụ và rau là vừa đẹp.").

## Lịch ngủ theo tài khoản

Phase này cũng thêm `sleep_schedule` vào `/v1/preferences/me`. Đây là nguồn thứ 2 của `SleepScheduleResolver`, dùng
khi điện thoại không có dữ liệu ngủ.

- **Model:** cột mới `sleep_schedule JSONB NULL` trên `user_preferences`, qua một alembic migration mới. **Sao lưu DB
  trước khi chạy migration.**
- **Schema đọc:** `SleepSchedule(bedtime: "HH:MM", wake_time: "HH:MM")`, có kiểm định dạng giờ.
- **Schema ghi:** cập nhật một phần, giống `AppearanceUpdate`.

## Files to Create / Modify

- Create: `server/backend/alembic/versions/<next>_add_sleep_schedule_to_user_preferences.py`
- Modify: `server/backend/app/models/core.py` (`UserPreference.sleep_schedule`), `server/backend/app/schemas/preferences.py`,
  service/endpoint preferences hiện có; test preferences hiện có thêm ca đọc/ghi/sai định dạng

- Create: `server/backend/app/api/v1/endpoints/coach.py`; đăng ký trong `server/backend/app/api/v1/router.py` như
  `dashboard`
- Create: `server/backend/app/schemas/coach.py`
- Create: `server/backend/app/services/coach_nudge.py` (import trực tiếp `_sanitize_profile`,
  `_call_ai_worker_health_advice`, `_coerce_ai_advice` từ `dashboard_ai_advice.py`; bộ lọc chuẩn hoá mới đặt ở đây)
- Modify: `server/services/ai-worker/app/services/llm_proxy_service.py` (nhánh `surface="coach"`, deadline theo
  request, bỏ lần thử lại)
- Modify: `server/contracts/openapi` (thêm endpoint)
- Create tests: `server/backend/tests/api/v1/test_coach_nudge_endpoint.py`,
  `server/backend/tests/services/test_coach_nudge.py`; thêm ca `surface="coach"` vào test ai-worker hiện có

## Tasks & Steps

1. Schema và endpoint trả rule fallback; chạy được khi chưa có LLM.
2. Rate limit, throttle fail-closed, trần ngày, cache theo `valid_until`.
3. Nhánh `coach` trong ai-worker, deadline 2,5 s; backend gọi qua helper sẵn có.
4. Test:
   - gửi `facts.event_title` hoặc `facts.title` hoặc trường lạ ở ngoài → 422;
   - `local_datetime` không có offset → 422;
   - AI timeout → `source=rule`;
   - câu không dấu "ngung thuoc", URL hoặc số điện thoại → rule;
   - cache hit thì không gọi worker;
   - Redis lỗi → rule (fail closed);
   - quá 30 lần/giờ → 429;
   - locale vi/en.

## Verification

- `cd server/backend; pytest tests/api/v1/test_coach_nudge_endpoint.py tests/services/test_coach_nudge.py`
- `cd server/services/ai-worker; pytest -k "health_advice or coach"`
- Đo p95 độ trễ của model đang cấu hình với 20 request `surface=coach` trước khi tin vào tiêu chí "≤ 1 phút → AI".

## Risks

- Model miễn phí chậm (4–8 s): deadline 2,5 s sẽ khiến phần lớn câu là rule. Lúc đó đổi sang model nhanh hơn trong cấu
  hình ai-worker; không cần đổi code.
