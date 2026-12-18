# Red Team Review — HealthOS Hardening & 5 Signature Upgrades (2026-12-17)

- **Plan:** `plans/261217-1106-healthos-hardening-and-upgrades/` (`plan.md` + `phase-01`..`phase-10`)
- **Tier:** Full (10 phases → 4 hostile reviewers chạy song song, fresh context, không xem lịch sử chat):
  1. Security Adversary (`Fact Checker`)
  2. Failure Mode Analyst (`Flow Tracer`)
  3. Assumption Destroyer (`Scope Auditor`)
  4. Scope & Complexity Critic (`Contract Verifier`)
- **Tổng hợp sau loại trùng & lọc bằng chứng `file:line`:** **15 phát hiện** (8 Critical, 6 High, 1 Medium) — **15 Accept, 0 Reject** (các phát hiện trùng lặp giữa các reviewer đã được hợp nhất kèm đầy đủ dẫn chứng).

## Red Team Findings

### Finding 1: Arbitrary MinIO Object Read qua `PATCH /v1/users/me` + Thiếu Web BFF / 5 Backend Avatar Serializers / Lộ ranh giới `isApiImageUrl` — CRITICAL
- **Reviewer:** Security Adversary + Contract Verifier + Assumption Destroyer
- **Location:** Phase 1 (item 1) & Phase 2 (item 2)
- **Flaw:** `UserProfileUpdate.validate_avatar_url` (`server/backend/app/schemas/auth.py:297-310`) chấp nhận mọi URL `http(s)://`, và `users.py:228-243` lưu thẳng vào `profile.avatar_url`. Nếu proxy `GET /v1/users/{user_id}/avatar` đọc theo `storage_url_to_bucket_key()` (`storage.py:97-107`) mà không khóa cứng bucket `meals` + prefix `profile-avatars/{user_id}/`, attacker có thể tự gán URL `http://minio:9000/medical-docs/reports/<victim_id>/<req_id>.pdf` để đọc lậu PHI. Ngoài ra 5 serializer (`auth.py:213,1598,1655`, `friends.py:105,341`, `leaderboard.py:108`, `chat.py:172-173,281,1615`, `admin.py:75`) chưa được cập nhật; Web Frontend (`TopNavV2.tsx:233`, `ProfileHeader.tsx:69`, `AdminIdentityMenu.tsx:45`) chưa có Next.js BFF proxy; URL tĩnh `/v1/users/{id}/avatar` bị cache cũ 24h; và nới rộng `ATTACHMENT_PATH` trong `ApiImageLoader.kt:23` làm hở ranh giới kiểm URL không tin cậy tại `MessageBubble.kt:109`, trong khi bỏ sót `HomeScreen.kt:307` (`ProfileAvatar`) và ghi nhầm `FriendsScreen`/`LeaderboardScreen` (đang dùng `InitialAvatar` ở `SocialComponents.kt:33`).
- **Failure scenario:** Attacker đọc lậu báo cáo PDF y tế hoặc ảnh bữa ăn của user khác qua endpoint avatar; ảnh avatar trên Web bị 404; ảnh bạn bè/leaderboard vẫn trả `http://minio:9000/...`; đối tác chat gửi URL `/v1/meals/<id>/image` khiến `MessageBubble` tải ảnh bữa ăn của nạn nhân bằng Bearer token của nạn nhân.
- **Disposition:** Accept
- **Rationale:** Xác thực 100% ở `schemas/auth.py:297-310`, `users.py:228-243`, `storage.py:97-107`, `ApiImageLoader.kt:23-33`, `MessageBubble.kt:109`, `HomeScreen.kt:307`. Cần khóa bucket/prefix regex, chặn URL nội bộ trong `UserProfileUpdate`, dùng helper `serialize_avatar_url` kèm `?v=<key_hash>` trên cả 6 serializer, thêm BFF proxy Next.js, và tách riêng `isChatAttachmentUrl()` khỏi `isTrustedApiImageUrl()` trên Android.

### Finding 2: Tunnel Demo chạy `docker-compose.dev.yml` cứng `DEBUG="true"` & `BFF_SHARED_SECRET` mặc định (Chiếm tài khoản không cần mật khẩu) + `_metrics_guard` tin cầu Docker — CRITICAL
- **Reviewer:** Security Adversary
- **Location:** Phase 1 (item 3 — `docker-compose.prod.yml` & `docs/backend-tunnel.md`)
- **Flaw:** `docs/backend-tunnel.md:19,90` vẫn chạy `docker-compose.dev.yml`, trong đó `docker-compose.dev.yml:108,120-121` ghi đè cứng `APP_ENV: development`, `DEBUG: "true"` và `BFF_SHARED_SECRET: ${BFF_SHARED_SECRET:-dev-bff-secret-change-in-production}`. Khi `APP_ENV=development`, `auth.py:591-597,735-766` bỏ kiểm tra chữ ký BFF và phát JWT trực tiếp chỉ bằng secret công khai mặc định. Đồng thời `_metrics_guard` (`main.py:168-176`) kiểm `request.client.host` (thấy IP cầu Docker `172.*`) nên mở toang `/metrics` ra Internet qua Cloudflare Tunnel.
- **Failure scenario:** Ai biết domain tunnel demo đều có thể gọi `POST /v1/auth/token` với `X-BFF-Secret: dev-bff-secret-change-in-production` để lấy JWT của bất kỳ tài khoản nào (bỏ qua mật khẩu + MFA), và truy cập `/docs`, `/metrics`.
- **Disposition:** Accept
- **Rationale:** Xác thực trực tiếp tại `docker-compose.dev.yml:108,120-121`, `auth.py:573-597,735-766`, `main.py:168-176`. Cần chuyển `docs/backend-tunnel.md` sang `docker-compose.prod.yml` và đổi `_metrics_guard` dùng `client_ip(request)`.

### Finding 3: Bắt buộc `user_id` trên `services/idempotency.py` làm gãy 7 điểm gọi trong `endpoints/devices.py` (toàn bộ đồng bộ sức khỏe mobile) & test — CRITICAL
- **Reviewer:** Failure Mode Analyst + Contract Verifier + Security Adversary + Assumption Destroyer
- **Location:** Phase 1 (item 3 & Files to Create / Modify)
- **Flaw:** Phase 1 đổi `idempotency.py:57-58,80-128` bắt buộc truyền `user_id: uuid.UUID` nhưng bỏ sót `server/backend/app/api/v1/endpoints/devices.py:290,313,323,335,379,419,427`, `meals.py:280`, `tests/services/test_idempotency.py:40-106`, và `tests/api/v1/test_devices_ingest.py:257-258`.
- **Failure scenario:** Mọi request `POST /v1/devices/{id}/ingest` (bước chân, nước, PPG, Health Connect Phase 6) lập tức lỗi `TypeError` (HTTP 500) và bộ test backend fail.
- **Disposition:** Accept
- **Rationale:** Xác thực 100% tại `devices.py:290-427`. Phải bổ sung `devices.py`, `meals.py:280` và cả 2 file test vào Phase 1.

### Finding 4: Vòng lặp DI Hilt compile-time (`HydrationRepository ↔ CoachRepository`) & vẽ đúp Glance Widget — CRITICAL
- **Reviewer:** Failure Mode Analyst + Contract Verifier + Security Adversary + Assumption Destroyer
- **Location:** Phase 4 (item 1 — `HydrationRepository.addWater()` & `CoachRepository`)
- **Flaw:** `CoachRepository` (`CoachRepository.kt:39-42`) → `CoachContextRepository` (`:70-72`) → `HydrationRepository` (và qua `TodaySnapshotRepository.kt:91`). Inject `CoachRepository` vào `HydrationRepository` gây `[Dagger/DependencyCycle]` lúc biên dịch; đồng thời `WidgetAppStateWatcher` (`WidgetUpdater.kt:179-184`) cũng đang lắng nghe `coachRepository.observeNudge()` nên `CoachRepository` gọi thêm `widgetUpdater.update` sẽ vẽ đúp 4 widget mỗi lần cập nhật.
- **Failure scenario:** `:app:kspDebugKotlin` gãy biên dịch ngay ở Phase 4.
- **Disposition:** Accept
- **Rationale:** Xác thực 100% từ chuỗi constructor injection. Phải giữ `HydrationRepository` chỉ gọi `CoachTrigger.poke()`, chuyển lệnh gọi trực tiếp `entryPoint.coachRepository().recomputeLocal()` vào `AddWaterAction.onAction()` (`WidgetActions.kt:16-22`) cho widget cold-process, và gỡ collector coach trùng lặp trong `WidgetAppStateWatcher`.

### Finding 5: Tách `feature/dev/*` khỏi `src/main` làm gãy `:app:generateBaselineProfile` (`nonMinifiedRelease`/`benchmarkRelease`) & Xóa `AuthApi.me` làm gãy `AuthRepository` — CRITICAL
- **Reviewer:** Failure Mode Analyst + Contract Verifier + Assumption Destroyer + Security Adversary
- **Location:** Phase 2 (item 1) & Phase 10 (item 2)
- **Flaw:** (a) Plugin `androidx.baselineprofile` (`app/build.gradle.kts:10,113-124`) sinh các build type `nonMinifiedRelease` và `benchmarkRelease` vốn không kế thừa thư mục `src/release/java`, nên đặt `DevGraphStub.kt` chỉ ở `release`/`benchmark` khiến `AppNavHost.kt:67,358` lỗi biên dịch khi chạy `:app:generateBaselineProfile`. (b) `AuthApi.me` / `AuthMeDto` vẫn đang được gọi tại `AuthRepository.kt:39,177-183` (`refreshSessionInfo()`) và `AuthViewModelTest.kt:233`.
- **Failure scenario:** `:app:compileDebugKotlin`, `:app:compileDebugUnitTestKotlin` và `:app:generateBaselineProfile` đều fail biên dịch.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Gắn `src/release/java` cho mọi variant không phải `debug` trong `androidComponents` tại `app/build.gradle.kts` (hoặc dùng Hilt `@Multibinds Set<DevGraphContributor>`), và xóa luôn `refreshSessionInfo()` ở `AuthRepository.kt` + `AuthViewModelTest.kt:233`.

### Finding 6: Vượt qua App Lock khi Warm-Start trên `pendingWidgetRoute`, phá `HomeRoute` singleton, & nhân đôi Task `MainActivity` khi Share Target / Shortcuts — CRITICAL
- **Reviewer:** Contract Verifier + Failure Mode Analyst + Security Adversary + Assumption Destroyer
- **Location:** Phase 8 (item 3) & Phase 9 (items 1–2)
- **Flaw:** (a) Khi `navHostComposed == true` (`MainActivity.kt:173-201`), `AppNavHost` vẫn gắn sau `AppLockOverlay` và nhận `pendingRoute` ngay khi bị khóa → mở thẳng `BreathingSheet`/`PpgRoute`/`SafetyRoute` trước khi mở khóa sinh trắc học. (b) `HomeRoute` (`Destinations.kt:21`) là `data object` singleton, và `AppNavHost.kt:242-248` áp `saveState/restoreState` sai cho màn đẩy `PpgRoute`/`SafetyRoute`. (c) `MainActivity` dùng `launchMode="standard"` (`AndroidManifest.xml:49-60`) nên `ACTION_SEND`/static shortcuts sinh `MainActivity` thứ hai trong task app khác; xoay màn hình làm mất `pendingWidgetRoute`/ảnh tạm; `MedPlanFormDestination` đang `private` (`MedsGraph.kt:18,78`); `ChatViewModel.attachPhoto()` (`ChatViewModel.kt:205`) rơi ảnh khi `conversationId == null` lúc cold start; `Os.readlink` gãy trên `pipe:`/`memfd:` của Google Photos/Zalo Android 14–16.
- **Failure scenario:** Đang khóa ứng dụng mà bấm widget/shortcut vẫn mở chức năng phía sau màn khóa; chia sẻ ảnh từ Photos tạo 2 cửa sổ app, từ chối nhầm ảnh từ pipe/memfd, crash `getBackStackEntry(MedsRoute)`, hoặc rớt ảnh khi gửi sang Bác sĩ AI lúc cold start.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Khóa `pendingRoute = if (gate == LockGate.Open) pendingRoute else null` tại `MainActivity.kt:198`; giữ `HomeRoute` là `data object` (tách `pendingBreathing` hoặc `BreathingRoute`); đặt `singleTask` (hoặc trampoline `ShareTargetActivity` `noHistory="true"`), lưu pending intent/share trong `ViewModel`/`SavedStateHandle`; điều hướng qua `MedsRoute`/`MealsRoute` trước màn con; xếp hàng ảnh chờ `conversationId != null` trong `ChatViewModel`; chặn Confused Deputy bằng `uri.scheme == SCHEME_CONTENT` + cấm authority cùng UID (`resolveContentProvider`) + `Os.fstat(fd).st_uid != Process.myUid()`.

### Finding 7: Health Connect Auto-Sync rò rỉ dữ liệu Account A → Account B, tràn rate-limit 6 req/phút, trùng/tràn cột `external_id` 128 ký tự & lệch hiển thị `HomeViewModel` — CRITICAL
- **Reviewer:** Security Adversary + Failure Mode Analyst + Contract Verifier + Assumption Destroyer
- **Location:** Phase 6 (items 2–3)
- **Flaw:** (a) Quyền Health Connect gắn với APK trên toàn máy, nên auto-sync ở `MainActivity.onStart()` sau khi đổi sang Account B sẽ đẩy bước chân & nhịp tim 24h của Account A lên backend của Account B. (b) Gửi từng `HeartRateRecord` qua `OUTBOX_TYPE_METRIC_INGEST` (1 record/HTTP request) đụng trần `6 req/min` (`devices.py:47-49`) làm nghẽn outbox; và `HeartRateRecord` chứa nhiều `samples` dùng chung `metadata.id` sẽ va chạm unique index hoặc vượt `String(128)` (`models/core.py:586`, `health_sync.py:133`). (c) `HomeViewModel.kt:221,334` đọc `DailyStepDao.observeRecent(7)` chứ không đọc `observeTodaySteps()`, trong khi `DeviceRegistration.kt:100-105` không gọi `PATCH /v1/devices/{id}/permissions` cho máy đã đăng ký.
- **Failure scenario:** Đổi tài khoản làm lộ PHI nhịp tim & bước chân của người trước lên tài khoản người sau; người đeo đồng hồ làm kẹt toàn bộ hàng đợi outbox vì 429; Home không hiển thị bước từ Health Connect hoặc cộng đúp với cảm biến.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Bắt buộc opt-in theo `ownerUserId` + mốc `linkedAtMs`; gửi batch `HealthIngestBatch` (tối đa 500 mẫu/request) kèm `ChangesToken`/`lastSyncedHrInstant` và ID rút gọn băm 16-hex `hc-hr-<sha16>`; giữ `DailyStepEntity` thuần cảm biến và gộp HC trong `StepCounterRepository.observeRecentDays()`/`observeTodaySteps()`/`enqueueTodaySync()`; bổ sung `PATCH /v1/devices/{id}/permissions` vào `DevicesApi`.

### Finding 8: Gãy cổng Contract & Test Backend: OpenAPI Drift (`core-api.yaml`), `reports.py:73` `INCRBY` vs Lua `+1`, Uncaught `PermissionError` ở 2 router Chat, 5 `_FakeRedis` thiếu `eval()`, Notification env & `schemas/auth.py` — CRITICAL
- **Reviewer:** Contract Verifier + Failure Mode Analyst + Security Adversary + Assumption Destroyer
- **Location:** Phase 1 (items 1–3 & Verification)
- **Flaw:** (a) Thêm 3 route mới mà không cập nhật `server/contracts/openapi/core-api.yaml` làm gãy `test_openapi_no_drift.py:38-57`. (b) Thay `reports.py:73` (`incrby(key, amount)`) bằng `_INCR_WITH_WINDOW_TTL_LUA` (`INCR` +1) làm lách hạn mức 60 tin nhắn/giờ bảo vệ SMTP/SMS chung với SOS/OTP (`take_window_quota` ở `core/rate_limit.py:150-177` đã hỗ trợ `cost=amount`). (c) Cả `endpoints/conversations.py:616-620` (bị thiếu trong file list) lẫn `chat_rest.py:169-172` không bắt `PermissionError` → trả HTTP 500 thay vì 403 (`chat_rest.py` có 11 endpoint ghi và `mark_read` ở `:310-332` chưa bắt `ValueError`/`PermissionError`). (d) 5 test `_FakeRedis` không có `eval()`. (e) `NOTIFICATION_INTERNAL_TOKEN` chưa được khai báo trong `render-env.mjs`, `docker-compose.{dev,prod}.yml`, và `services/notification/tests/test_dispatch.py`. (f) `RequestOtpBody`/`VerifyOtpBody`/`ResetPasswordBody` nằm ở `schemas/auth.py:110-201` (thiếu trong file list).
- **Failure scenario:** `pytest` backend và notification fail hàng loạt; hạn mức chống spam share báo cáo bị vượt qua; `reject` trả 500.
- **Disposition:** Accept
- **Rationale:** Xác thực 100% ở mọi đường dẫn nêu trên. Bổ sung trọn bộ vào Phase 1.

### Finding 9: `db.commit()` trước `analyze_meal_image.apply_async` không có bù trừ làm mồ côi bữa ăn `PROCESSING` & gãy `test_meals_endpoints.py` — HIGH
- **Reviewer:** Failure Mode Analyst + Contract Verifier
- **Location:** Phase 1 (item 3 — `meals.py:244,486`)
- **Flaw:** Commit `Meal` trước khi đẩy Celery mà không xóa/đánh dấu `FAILED` khi broker lỗi sẽ để lại bản ghi kẹt `PROCESSING` vĩnh viễn và xung đột với cờ `committed` / `idem_svc.release` (`meals.py:278`) gây `409 IDEMPOTENT_INFLIGHT` hoặc tạo đúp bữa ăn; đồng thời `test_meals_endpoints.py:364,421,451,473-500` monkeypatch `.delay` và assert `count == 0` khi enqueue lỗi.
- **Failure scenario:** Redis broker chập chờn làm món ăn kẹt `"processing"` mãi mãi và test backend fail.
- **Disposition:** Accept
- **Rationale:** Xác thực tại `meals.py:230-283,475-501` và `test_meals_endpoints.py:473-500`. Cần commit ở trạng thái `PENDING`, bọc `apply_async` bằng bù trừ xóa `Meal` + MinIO object trước khi release idempotency nếu enqueue lỗi, và cập nhật `test_meals_endpoints.py`.

### Finding 10: `PpgRepository` ghi thẳng vào `DashboardCacheDao` làm hỏng mốc `updatedAtMs` lọc ngày của toàn bộ Home & Widgets — HIGH
- **Reviewer:** Failure Mode Analyst
- **Location:** Phase 3 (item 2 — `PpgRepository.kt:20-36`)
- **Flaw:** `DashboardCacheEntity` (`DashboardCacheEntity.kt:11-23`) chỉ có 1 dòng duy nhất (`id = 1`) với 1 mốc `updatedAtMs` dùng chung để lọc ngày cho `steps`, `caloriesIn`, `hydrationMl` (`VitalScore.kt:108-119`, `DashboardKpis.kt:33-34`) và kiểm tra độ tươi `CacheFirstLoader` (`HomeViewModel.kt:120-124`).
- **Failure scenario:** Đo PPG lúc 07:00 sáng trước khi mở Home làm `updatedAtMs = today`, khiến dữ liệu hôm qua (9.000 bước, 2.100 kcal) bị coi là số liệu hôm nay và Home bỏ qua lệnh gọi API làm mới.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Phải lưu nhịp tim PPG cục bộ gần nhất `(bpm, measuredAtMs)` vào một mục DataStore riêng (xóa trong `UserDataCleanup`) và gộp vào `TodayMetrics.compute()` / `HomeViewModel` / `WidgetAppStateWatcher`, không sửa `DashboardCacheEntity.updatedAtMs`. Đồng thời chốt rõ chữ ký `saveHeartRate(bpm: Int, measuredAtMs: Long)` ở `PpgRepository` + `PpgViewModel.kt:133`.

### Finding 11: Thứ tự dọn báo thức thuốc sau khi xóa DB, `BootReceiver`/`SafetyBootReceiver` đánh thức lúc đã đăng xuất, mất báo thức sau đăng nhập lại & sót 6 điểm gọi `"Asia/Ho_Chi_Minh"` — HIGH
- **Reviewer:** Security Adversary + Contract Verifier + Assumption Destroyer
- **Location:** Phase 3 (items 1 & 3)
- **Flaw:** (a) `SessionCleaner.clearUserData()` (`SessionCleaner.kt:89-90`) xóa `dose_cache` *trước* khi chạy `UserDataCleanup`. (b) `meds.BootReceiver.kt:14-35`, `DoseAlarmReceiver.kt:75-89`, `SafetyBootReceiver.kt:19-38` không kiểm `TokenStore` nên reboot/đổi giờ lúc phiên hết hạn vẫn đánh thức báo thức thuốc & phát hiện ngã. (c) Hủy báo thức/RescheduleWorker khi hết phiên nhưng `SessionBootstrapState.READY` sau đăng nhập lại chưa kích hoạt lịch lại. (d) Thay `"Asia/Ho_Chi_Minh"` bỏ sót 6 file (`DoseAlarmScheduler.kt:14`, `MedsApi.kt:40,59,76,151,184`, `HomeViewModel.kt:34,176`, `NextDoseWidget.kt:33,74`, `SmartCoachWidget.kt:137,325`, `CoachNotifier.kt:85`) và nhiều chỗ giữ `ZoneId` bằng `val` tĩnh không đổi khi `TIMEZONE_CHANGED`.
- **Failure scenario:** Đăng xuất không hủy được alarm cũ; phiên hết hạn vẫn bung notification thuốc; đăng nhập lại không có báo thức thuốc; đổi múi giờ làm Home/Widget/Meds lệch giờ uống.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Đảo thứ tự dọn alarm trước `userDataDao.clearAll()`, thêm kiểm tra `TokenStore` vào cả 4 receiver, kích hoạt `RescheduleWorker` khi `TIMEZONE_CHANGED` và khi `SessionBootstrapState.READY`, và bỏ `DEFAULT_MED_TZID`/`MED_ZONE` sang getter động `ZoneId.systemDefault()` ở cả 6 file.

### Finding 12: `CoachNudgeReducer` hạ AI về `LOCAL` theo `pick.facts != existing.facts` thô làm tắt nâng cấp AI hoặc đốt cạn quota 6 lần/giờ — HIGH
- **Reviewer:** Failure Mode Analyst + Assumption Destroyer
- **Location:** Phase 4 (item 1 — `CoachNudgeReducer`)
- **Flaw:** `CoachFacts` chứa `minutesSinceWater` (`CoachMomentSelector.kt:191`), `eventStartsInMin` (`:200`), và `steps` (`:205,211`) thay đổi từng phút/bước. Nếu không đổi `selectedAtMs`, `CoachRepository.kt:122` thấy `asked == nudge.fingerprint` nên không bao giờ gọi lại AI; nếu đổi `selectedAtMs`, mỗi phút/bước lại reset AI và đốt hết `_LLM_HOURLY_MAX = 6` / `_LLM_DAILY_MAX = 12` (`coach_nudge.py:50-51`).
- **Failure scenario:** Sau vài phút dùng app, Smart Coach cạn sạch quota AI trong ngày và tụt về câu mẫu tĩnh.
- **Disposition:** Accept
- **Rationale:** Xác thực tại `CoachNudge.kt:49`, `CoachRepository.kt:120-122`, `CoachContext.kt:83-97`, `coach_nudge.py:50-51,154-171`. Chỉ so sánh hash nhóm thô (bucketed material facts: `waterMl / 250`, `kcalLeft / 100`, `steps / 1000`, `mealsLogged`, `indoorOnly`, `outdoorWarning`, `eventKind`, bỏ qua phút trôi) và chỉ cập nhật `selectedAtMs`/fingerprint khi bucket thay đổi.

### Finding 13: Đồng bộ nền nước uống `loggedAtMs = 0L` vô tác dụng trên backend (`current=None`), phá `serverWaterAhead` & có thể cộng đúp do race Outbox/UTC — HIGH
- **Reviewer:** Failure Mode Analyst + Contract Verifier + Assumption Destroyer
- **Location:** Phase 1 & Phase 4 (item 2 — Nước uống)
- **Flaw:** `server/backend/app/services/dashboard.py:199-206` đang trả cứng `goal-water.current = None` và `_today_window()` (`:37-41`) tính theo UTC. Đồng thời việc chèn dòng cộng dồn `loggedAtMs = 0L` trong `hydration_logs` làm `localHydrationMl == serverMl` (triệt tiêu cờ `serverWaterAhead` tại `TodaySnapshotRepository.kt:70-80`, `CoachMomentSelector.kt:82`) và cộng đúp nếu `HomeRepository.refresh()` chạy sau khi `StepSyncHandler.send()` commit server nhưng trước `OutboxProcessor.kt:105` xóa dòng outbox.
- **Failure scenario:** Người uống nước trên máy khác vẫn bị Smart Coach nhắc uống vì mất `serverWaterAhead`, hoặc bấm `+250 ml` bị nhân đôi thành `500 ml` vĩnh viễn trong ngày.
- **Disposition:** Accept
- **Rationale:** Xác thực 100%. Cần bổ sung tính `goal-water.current` theo khung ngày địa phương trên backend (Phase 1); phía Android (Phase 4) lưu mốc nền server vào một khóa DataStore có thể ghi đè `(date, serverBaselineMl)` thay vì chèn dòng `HydrationLogEntity` cộng dồn, chỉ đối soát khi không có item nước hôm nay đang chờ trong outbox, và bảo toàn tín hiệu `serverWaterAhead`.

### Finding 14: Đường dẫn PDF cố định trên `FileProvider` không thu hồi URI grant & thiếu `onSessionEnded()` làm rò rỉ PDF y tế chéo tài khoản — HIGH
- **Reviewer:** Security Adversary
- **Location:** Phase 7 (item 3B — PDF Report)
- **Flaw:** Ghi PDF vào tên tệp dự đoán được `cacheDir/reports/healthos-summary-<period>-<date>.pdf`, chia sẻ bằng `FLAG_GRANT_READ_URI_PERMISSION`, không gọi `revokeUriPermission()`, và không cài `UserDataCleanup.onSessionEnded()` (`SessionCleaner.kt:23-34,80-85`).
- **Failure scenario:** App ngoài nhận quyền đọc URI từ User A vẫn giữ grant OS; khi User B đăng nhập xuất PDF cùng ngày trùng đường dẫn, app ngoài đọc được hồ sơ y tế của User B. Khi phiên hết hạn (không phải đăng xuất chủ động), PDF PHI không bị xóa khỏi đĩa.
- **Disposition:** Accept
- **Rationale:** Xác thực tại `SessionCleaner.kt:23-34,80-85`. Phải sinh thư mục con UUID ngẫu nhiên `cacheDir/reports/<uuid>/...`, thu hồi quyền bằng `revokeUriPermission()` và cài `object : UserDataCleanup` cho cả `clear()` lẫn `onSessionEnded()`.

### Finding 15: Lệch chữ ký & kích thước của `ImageDownscaler` ở Phase 5 (`1280px ByteArray` vs `1600px Bitmap`) — MEDIUM
- **Reviewer:** Contract Verifier
- **Location:** Phase 5 (item 3 & Files to Create / Modify)
- **Flaw:** Phase 5 ghi dùng `ImageDownscaler` sẵn có (`max 1600px`) → `InputImage.fromBitmap(...)`, nhưng `ImageDownscaler.kt:39-43` khóa cứng `MAX_DIMENSION = 1280` và chỉ trả về `ByteArray?` (`downscaleToJpegBytes`), đồng thời không nằm trong danh sách file chỉnh sửa của Phase 5.
- **Failure scenario:** `MedLabelScanner` phải giải nén lại JPEG thành `Bitmap` (mất chi tiết chữ nhỏ trên vỉ thuốc) hoặc chỉnh sửa ngoài phạm vi liệt kê của Phase 5.
- **Disposition:** Accept
- **Rationale:** Xác thực tại `ImageDownscaler.kt:39-43`. Thêm `ImageDownscaler.kt` vào Phase 5 với hàm `decodeUprightBitmap(context, uri, maxDimension = 1600): Bitmap?`.
