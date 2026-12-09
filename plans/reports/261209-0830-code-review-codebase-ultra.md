# Code review toàn bộ codebase (ultra), 09/12/2026

Phạm vi: `main` tại `60ce0f6`, gồm app Android, backend FastAPI, frontend Next.js (trang thẻ khẩn cấp công khai), workers và infra. Chỉ review, không sửa code.

Cách chạy: Stage 1 đối chiếu spec chạy một lần. Stage 2 có 5 reviewer độc lập (Opus) chạy song song trên cùng một bộ thông tin đầu vào. Sau đó một verifier kiểm lại từng phát hiện với source hiện tại và trả về phần hợp đã loại trùng. Verifier dự kiến chạy trên Fable nhưng model này hết credits, nên verifier cũng chạy Opus (best-of-5 cùng tier). Controller đã tự đối chiếu lại #1, #2 và #3 với source.

## Kết luận

Stage 1 đạt: mọi quyết định owner ngày 08/12 đều đã có trong code (leaderboard mặc định `off`, thẻ trên màn hình khoá là opt-in, mic nhấn giữ, đính kèm ảnh có cờ `AI_VISION_ENABLED`, shared bounds cho thẻ nhịp tim, cổ SDF).

Stage 2 giữ lại 21 phát hiện: 3 high, 8 medium và 10 low. 17 phát hiện CONFIRMED (đã kiểm cả code lẫn kịch bản lỗi). 4 phát hiện PLAUSIBLE (code đúng như mô tả, nhưng kịch bản còn phụ thuộc deployment hoặc quyết định của owner). Nên sửa #1, #2 và #3 trước buổi demo 12/12. #1 và #3 nằm trên đường SOS.

Đường dẫn Android tính từ `app/src/main/java/vn/uit/healthos/`, đường dẫn backend tính từ `server/backend/app/`.

| # | Phát hiện | Mức | Verdict | Vị trí chính |
|---|---|---|---|---|
| 1 | SOS kẹt ở pha DISPATCHING không bao giờ hết hạn, nuốt mất SOS sau | high | CONFIRMED | `feature/safety/SosEvent.kt:106`, `:176` |
| 2 | Chiếm tài khoản qua đặt lại mật khẩu: dấu "OTP đã xác minh" chỉ gắn với email | high | CONFIRMED | `api/v1/endpoints/auth.py:1178`, `:1346-1404` |
| 3 | Email SOS chờ sau backoff của outbox (tối đa 5 giờ) | high | CONFIRMED | `core/data/outbox/OutboxRepository.kt:56-62` |
| 4 | Vị trí cũ (`lastLocation`) được gửi như vị trí hiện tại | medium | CONFIRMED | `feature/safety/LocationProvider.kt:69-81` |
| 5 | Gửi email SOS không có timeout SMTP, không retry, app vẫn thấy "queued" | medium | CONFIRMED | `adapters/email_client.py:41-48`, `services/emergency_sos.py:294-301` |
| 6 | Đăng nhập bằng OTP email và reset mật khẩu bỏ qua TOTP | medium | CONFIRMED | `api/v1/endpoints/auth.py:1204-1223`, `:1401` |
| 7 | Mọi lượt xem thẻ khẩn cấp công khai dùng chung một bucket rate limit (30/5 phút) | medium | CONFIRMED | `server/frontend/src/lib/emergency-card-data.ts:88-98` |
| 8 | URL ảnh chat AI trỏ tới host MinIO nội bộ, không presign | medium | CONFIRMED | `adapters/storage.py:94`, `api/v1/endpoints/conversations.py:256-264` |
| 9 | Stream SSE của AI không có giới hạn rate hay concurrency theo user | medium | CONFIRMED | `api/v1/endpoints/conversations.py:546-563` |
| 10 | Sau tunnel và Docker, mọi user chung một bucket rate limit theo IP | medium | PLAUSIBLE | `core/rate_limit.py:134` |
| 11 | Báo thức thuốc không chính xác trên Android 12/12L | medium | CONFIRMED | `AndroidManifest.xml:18`, `feature/meds/DoseAlarmScheduler.kt:41-46` |
| 12 | Refresh token đang chạy khi đăng xuất ghi lại phiên | low | CONFIRMED | `core/network/TokenAuthenticator.kt:31-50` |
| 13 | Đăng xuất giữa lúc gửi SOS làm rơi SMS và email còn lại | low | CONFIRMED | `feature/safety/SosController.kt:92-98` |
| 14 | Mất response refresh thì bị coi là reuse, cả family bị thu hồi | low | PLAUSIBLE | `services/refresh_tokens.py:149-159` |
| 15 | Đóng một trong nhiều socket là bị báo offline | low | CONFIRMED | `main.py:347-353`, `api/v1/chat_ws.py:194-201` |
| 16 | Rate limit thẻ công khai tin X-Forwarded-For do client gửi | low | CONFIRMED | `api/v1/endpoints/emergency_public.py:118-123` |
| 17 | Nhánh SOS "SMTP unavailable" ghi audit mỗi lần gọi, không giới hạn | low | CONFIRMED | `api/v1/endpoints/emergency_sos.py:78-83` |
| 18 | Bộ phát hiện ngã bị reset khi có bất kỳ lần ghi preferences an toàn nào | low | CONFIRMED | `feature/safety/FallDetectionService.kt:93-105` |
| 19 | Huỷ kết bạn vẫn giữ chat trực tiếp, presence và DM vẫn chạy | low | PLAUSIBLE | `services/friends.py:502-513` |
| 20 | Báo lại (snooze) offline được gửi dưới dạng số phút tương đối | low | PLAUSIBLE | `feature/meds/DoseOutboxHandler.kt:68` |
| 21 | Báo lỗi SMS đến trước `recordLaunch` bị bỏ qua | low | PLAUSIBLE | `feature/safety/SosEvent.kt:48` |

## Chi tiết

### 1. SOS kẹt ở pha DISPATCHING nuốt mất SOS sau (high)
Lỗi: `dropStaleCountdown` chỉ đóng sự kiện ở pha COUNTDOWN đã cũ. Một sự kiện ở pha DISPATCHING thì giữ trạng thái active mãi, và `arm()` trả lại bất kỳ sự kiện nào còn active thay vì tạo sự kiện mới.

Kịch bản: máy khởi động lại hoặc bị force-stop trong khoảng 13 giây đang gửi SOS. `SafetyBootReceiver` chỉ khởi động lại fall detection, nên nếu tính năng đó đang tắt thì không có gì resume sự kiện cũ. Vài ngày sau người dùng bấm SOS:
- `arm(MANUAL)` trả về sự kiện cũ.
- Các dòng SMS đã ở QUEUED nên bị lọc bỏ (`SosDispatcher.kt:89`).
- `emailQueued` đã là `true` nên không queue email mới (`SosDispatcher.kt:46`).
- Sự kiện được đánh dấu DONE. Không có SMS hay email nào được gửi, mà màn hình vẫn báo đã xong.

Nếu fall detection đang bật thì `restore()` sẽ gửi lại SMS và email cũ nhiều giờ sau, kèm giờ và vị trí cũ.

Test `SosEventsTest.kt:117` đang khoá hành vi này: `assertSame(inFlight, SosEvents.dropStaleCountdown(inFlight, longAgo))`.

Hướng sửa: đóng sự kiện DISPATCHING quá một ngưỡng (ví dụ vài phút sau `deadlineMs`), và cho `arm()` tạo sự kiện mới khi sự kiện đang lưu không phải một countdown còn mới. Thay assert trên bằng một test cho trường hợp đang gửi mà đã cũ.

### 2. Chiếm tài khoản qua đặt lại mật khẩu (high)
Lỗi: sau khi xác minh OTP reset, server lưu khoá `auth:otp:reset_verified:{email}` trong 5 phút (`auth.py:1178-1179`). `POST /v1/auth/reset-password` chỉ nhận `{email, new_password}`, không có `Depends(rate_limit_*)` (`auth.py:1346-1351`), lấy khoá ra bằng getdel và trả về token đầy đủ (`auth.py:1391`, `:1401`).

Kịch bản: kẻ tấn công gọi `/reset-password` liên tục với email của nạn nhân. Ngay khi nạn nhân nhập OTP xong và đang gõ mật khẩu mới, request kế tiếp của kẻ tấn công lấy được khoá, đặt mật khẩu và nhận access token cùng refresh token. Lệnh gửi của nạn nhân sau đó báo `OTP_REQUIRED`.

Hướng sửa: `verify-otp` trả về một reset ticket ngẫu nhiên dùng một lần, và `/reset-password` bắt buộc phải có ticket đó. Thêm rate limit theo IP hoặc theo email.

### 3. Email SOS chờ sau backoff của outbox (high)
Lỗi: mọi lần enqueue, kể cả `sos.email`, đều gọi `enqueueUniqueWork(..., APPEND_OR_REPLACE, ...)` với exponential backoff 30 giây (`OutboxRepository.kt:59-61`). Khi một lần chạy trả về `Result.retry()` (`OutboxWorker.kt:34`), work đầu chuỗi vẫn ở ENQUEUED trong lúc backoff. Request mới vì vậy bị nối vào làm con BLOCKED, chờ backoff hết (tối đa 5 giờ). Đường SOS không dùng `OutboxFlusher`: chỉ `LeaderboardRepository` dùng nó.

Kịch bản: tunnel hoặc backend sập khoảng một giờ trong khi có item bước chân hoặc chỉ số đang chờ. Worker đã backoff 30 đến 60 phút. Người dùng bấm SOS khi đã có mạng: SMS đi ngay, nhưng `POST /v1/emergency/sos` phải chờ hết backoff.

Độ tin cậy medium-high: kết luận suy ra từ ngữ nghĩa của WorkManager, chưa chạy thử trên máy.

Hướng sửa: gửi email SOS ngay từ dispatcher, qua `OutboxFlusher.flush(OUTBOX_TYPE_SOS_EMAIL)` hoặc một unique work expedited riêng, và chỉ dùng dòng outbox làm phương án dự phòng.

### 4. Vị trí cũ được gửi như vị trí hiện tại (medium)
`LocationProvider.kt:72-74` lấy `client.lastLocation` mà không kiểm tra tuổi của fix. `SosLocation` không có trường thời gian, nên SMS (`SmsSender.kt:55`) và email in nó ra như vị trí hiện tại. Hướng sửa: bỏ fix cũ hơn N phút (dựa vào `elapsedRealtimeNanos`), hoặc ghi rõ "vị trí lúc HH:mm".

### 5. Email SOS không có timeout và không retry (medium)
Endpoint trả `delivery="queued"` và giữ claim 24 giờ trước khi gửi bất cứ thứ gì. `deliver` chạy dưới dạng background task, gửi lần lượt từng người bằng `smtplib.SMTP(host, port)` không có timeout. Lỗi chỉ được ghi log (`emergency_sos.py:299-301`). Hệ quả: SMTP lỗi thoáng qua thì không ai nhận được email, trong khi app vẫn báo "queued". Hướng sửa: truyền `timeout=`, retry có giới hạn (hoặc chuyển sang notification queue), và lưu kết quả thật.

### 6. OTP email bỏ qua TOTP (medium)
Đăng nhập bằng mật khẩu có kiểm tra `mfa_enabled` (`auth.py:295`). Nhánh `purpose == "login"` của verify-otp (`auth.py:1204-1221`) và `/reset-password` (`auth.py:1401`) thì gọi thẳng `_issue_auth_token`. Ai vào được hộp thư của user có bật TOTP là lấy được phiên. Hướng sửa: dùng cùng nhánh MFA challenge trước khi cấp token.

### 7. Thẻ khẩn cấp công khai dùng chung một bucket rate limit (medium)
Trang `/e/{token}` render ở server và fetch `${APP_URL}/api/v1/public/emergency/{token}` mà không chuyển IP của người quét (`emergency-card-data.ts:91-98`). BFF chuyển tiếp X-Forwarded-For mà nó nhận được, tức IP của Next server. Core giới hạn 30 request mỗi 5 phút cho mỗi IP (`emergency_public.py:44-45`). Hệ quả: sau 30 lượt xem của bất kỳ thẻ nào, mọi người quét đều thấy "rate limited". Hướng sửa: đọc IP gốc (`CF-Connecting-IP`/XFF) trong page để chuyển tiếp, và Core chỉ tin XFF khi request đến từ BFF.

### 8. Ảnh chat AI trỏ tới host MinIO nội bộ (medium)
`storage.py:94` trả về `f"{settings.storage_endpoint}/{bucket}/{key}"`, trong Docker là `http://minio:9000/...` với bucket private. Message trả URL nguyên dạng (`services/chat.py:97`), và app đưa thẳng vào Coil (`MessageBubble.kt:95-96`). Sau khi hội thoại tải lại từ server, mọi ảnh đều trống. Hướng sửa: presign khi serialise message, giống `meals.py`.

### 9. Stream SSE AI không giới hạn theo user (medium)
`ai_chat_user_rate_per_minute` và `ai_chat_max_concurrent_per_user` chỉ được áp dụng ở đường WebSocket (`ws/chat_router.py:536-537`, `services/ai_chat_orchestrator.py:465`). `stream_message` mà app dùng không có giới hạn nào, trong khi mỗi request có thể nạp 3 ảnh cho vision model. Hướng sửa: áp dụng cùng limiter và semaphore.

### 10. Rate limit theo IP gộp làm một sau tunnel (medium, PLAUSIBLE)
`rate_limit.py:134` dùng `request.client.host` làm khoá. Uvicorn chạy không có `--forwarded-allow-ips` (`docker-compose.dev.yml:136`, `Dockerfile:35,39`). Đi qua cloudflared, rồi `localhost:8000`, rồi cổng Docker, container chỉ thấy một IP gateway, nên 10 lần đăng nhập sai mỗi phút sẽ khoá mọi người. Phát hiện này phụ thuộc cách dựng tunnel, mà tunnel chưa được tạo.

### 11. Báo thức thuốc không chính xác trên Android 12/12L (medium)
App chỉ khai báo `USE_EXACT_ALARM`, quyền này có từ API 33. Trên API 31-32, `setAlarmClock` ném `SecurityException` và code âm thầm chuyển sang `setAndAllowWhileIdle`, vốn không chính xác. Pixel 8 Pro dùng để demo không bị ảnh hưởng. Hướng sửa: thêm `SCHEDULE_EXACT_ALARM` với `maxSdkVersion="32"` và kiểm tra `canScheduleExactAlarms()`.

### 12-21 (low)
- **12.** `TokenAuthenticator` lưu token mới mà không kiểm tra phiên còn là phiên hiện tại. Đăng xuất (`AuthRepository.kt:169-174`) không lấy chung lock, nên một refresh đang chạy sẽ khôi phục lại phiên vừa xoá. Hướng sửa: dùng chung lock hoặc một generation counter.
- **13.** `clearUserData()` chỉ huỷ sự kiện đang countdown rồi luôn `store.clear()` (`SosController.kt:93-94`). Đăng xuất trong lúc chờ vị trí khiến không SMS hay email nào được gửi.
- **14.** Server xoay vòng refresh token và coi mọi lần dùng lại là bị đánh cắp, không có khoảng ân hạn. Nếu mất response refresh, app dùng lại token cũ, cả family bị thu hồi và người dùng bị đăng xuất (PLAUSIBLE, vì đây là đánh đổi thiết kế).
- **15.** `manager.disconnect` trả về user id cho mọi socket bị gỡ, và caller luôn broadcast `is_online=False`. Hướng sửa: chỉ broadcast khi socket cuối cùng đóng.
- **16.** `emergency_public.py:118` lấy phần tử đầu của X-Forwarded-For, mà client tự đặt được. Cùng hướng sửa với #7.
- **17.** Khi SMTP chưa cấu hình, nhánh trả về "unavailable" ghi một dòng audit mỗi lần gọi, trước cả claim và rate slot. Demo hiện chạy đúng nhánh này vì SMTP còn trống.
- **18.** `FallDetectionService` collect toàn bộ `state` mà không có `distinctUntilChanged`, nên mỗi lần ghi DataStore đều gọi `updateConfig` rồi `reset()`, bỏ mất cú ngã đang được xác nhận. Hướng sửa: `state.map { it.testModeEnabled }.distinctUntilChanged()`.
- **19.** Huỷ kết bạn chỉ xoá dòng `friendships`, nên chat trực tiếp đã chấp nhận vẫn giữ presence và DM (PLAUSIBLE, chờ owner quyết).
- **20.** Snooze offline được gửi dưới dạng `minutes=10`, và server tính `now + minutes` lúc nhận, nên giờ báo lại bị lệch (PLAUSIBLE). Hướng sửa: gửi `until` tuyệt đối.
- **21.** Báo lỗi SMS đến trước `recordLaunch` bị bỏ qua vì `partCount` vẫn là 0, nên dòng đó hiện "Đang gửi" mãi (PLAUSIBLE, cửa sổ thời gian rất hẹp).

## Đã loại
- Bữa ăn đang chờ còn "pending" mãi sau khi outbox bỏ cuộc: `MealsRepository.kt:59-69` đã xoá các dòng pending khi không còn item `meal.create` nào.
- Dose đang snooze mất báo thức sau reboot: server đặt `occ.scheduled_at = snooze_to` (`reminders.py:304`), nên `scheduledAtMs` đã là giờ snooze.

## Phần chưa review
Không reviewer nào đọc kỹ các phần sau: xử lý tín hiệu PPG, onboarding, UI meals, design system và motion, phần lớn `server/frontend/src` ngoài trang thẻ công khai, notification và queue worker, `server/contracts`, các endpoint NT208 như admin, appointments, reports và wearables, cùng toàn bộ test suite. Không chạy build hay test nào.

## Câu hỏi còn mở
- Hành vi WorkManager ở #3 được suy ra từ ngữ nghĩa thư viện, nên thử trên máy: cho một lần chạy trả `retry()`, rồi enqueue và xem work con có bị BLOCKED không.
- #10 phụ thuộc cách tunnel đi vào Core (cổng Docker đã publish hay host network).
- Owner muốn SOS bị ngắt có được gửi lại muộn sau reboot không? (vế thứ hai của #1). Phần SOS mới bị nuốt thì là lỗi dù owner chọn thế nào.
- Owner có muốn người đã huỷ kết bạn vẫn giữ DM và presence không? (#19).
- Model mặc định `AI_PROXY_MODEL` có nhận ảnh không? Nếu không, mọi tin nhắn kèm ảnh đều rơi vào lỗi fallback.

ultra: union=21/38 single_candidate_only=10
