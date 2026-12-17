---
phase: 3
title: "Repository gợi ý & cache"
status: completed
priority: P1
effort: "2d"
dependencies: [1]
---

# Phase 3: Repository gợi ý & cache

## Goal

Một nguồn duy nhất `CoachRepository.observeNudge(): Flow<CoachNudge?>` (không gate) cho mọi bề mặt. Câu LOCAL được
tính lại ngay trên máy, không cần mạng, mỗi khi dữ liệu hoặc giờ đổi; câu AI chỉ là bản nâng cấp tải về sau.

## Thiết kế

**Hai tầng [RT#1]**

- `CoachRepository.recomputeLocal()` chạy đồng bộ, không cần mạng và không phụ thuộc WorkManager. Nó lấy
  `CoachContextRepository.current()`, chạy `CoachMomentSelector.select()`, dựng câu bằng `LocalNudgeCopy`, ghi vào
  store rồi hẹn lần chạy kế tiếp. Nếu khoảnh khắc mới **khác** khoảnh khắc đang lưu, nó xếp hàng việc nâng cấp AI.
- `CoachAiWorker` (WorkManager, cần mạng) gọi `POST /v1/coach/nudge` và thay câu LOCAL bằng câu AI. Có hai điểm thêm:
  - Nếu cache bữa ăn rỗng hoặc cũ hơn hôm nay, worker gọi `MealsRepository.refreshWeek()` trước, rồi chạy lại
    `recomputeLocal()`. [RT#6]
  - Worker chỉ xin AI khi **khoảnh khắc đổi**, không xin khi facts đổi. Mỗi `(moment, validUntil)` được xin tối đa một
    lần. [RT#10]

**Tuần tự hoá [RT#3]**

- Mọi lần gọi `recomputeLocal()` đi qua một `Mutex` trong `CoachRepository`.
- `CoachAiWorker` dùng một unique work name với `ExistingWorkPolicy.REPLACE`: yêu cầu mới thay yêu cầu cũ.
- Mỗi nudge mang `fingerprint = (moment, selectedAtMs)`. Khi câu AI về, worker chỉ ghi nếu fingerprint trong store
  vẫn trùng với lúc gửi request; nếu trạng thái đã đổi trong lúc chờ thì bỏ câu AI.

**Kích hoạt không tạo vòng phụ thuộc Hilt [RT#14]**

- `CoachTrigger` là singleton không phụ thuộc gì, chỉ giữ một `MutableSharedFlow<Unit>`.
- `HydrationRepository.addWater`, các đường lưu bữa ăn (kể cả upload ảnh thành công [RT#6]) và việc đổi prefs giờ ngủ
  gọi `coachTrigger.poke()`.
- `CoachRepository` collect flow này (debounce 300 ms) và chạy `recomputeLocal()`. Nó được khởi động trong
  `HealthOsApp.onCreate`, giống `WidgetAppStateWatcher.start()`.
- Không repository dữ liệu nào inject `CoachRepository`.

**Hẹn giờ chịu được Doze [RT#2]**

- Sau mỗi lần `recomputeLocal()`, `CoachTickScheduler` đặt **một** alarm (`PendingIntent` duy nhất, thay alarm cũ) tại
  `validUntil`. Alarm này gọi `CoachTickReceiver`, và receiver chạy `recomputeLocal()`.
- Khoảnh khắc kế tiếp là `PRE_EVENT_FUEL` hoặc `BEDTIME_WINDDOWN` thì dùng `setExactAndAllowWhileIdle`, vì app đã có
  `USE_EXACT_ALARM` (`AndroidManifest.xml:18`) và luồng `DoseAlarmScheduler`. Các khoảnh khắc khác dùng
  `setAndAllowWhileIdle`.
- `CoachTickReceiver` cũng nhận `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED`, `ACTION_DATE_CHANGED` và
  `BOOT_COMPLETED`, nên đổi giờ máy thì gợi ý đổi ngay.
- `WidgetRefreshWorker` giữ nguyên, không thêm bước mạng nào vào đó. [RT#14]

**Dữ liệu và vòng đời [RT#8]**

- `CoachNudge(moment, title, body, action, source: LOCAL|RULE|AI, validUntilMs, facts: CoachFacts, fingerprint,
  ownerUserId)`.
- `LocalNudgeCopy` lấy chuỗi từ `res/values/strings.xml`, **chỉ tiếng Việt**. Client gửi `locale = "vi"` cố định,
  giống `DashboardApi`. [RT#15]
- Store: DataStore `healthos_coach`, chứa nudge hiện tại; phase 7 thêm nhật ký thông báo vào cùng store này.
- `recomputeLocal()` và `CoachAiWorker` dừng sớm khi chưa đăng nhập. Khi ghi, chúng bỏ qua nếu `ownerUserId` khác
  `userId` hiện tại, để một lần ghi trễ không làm sống lại dữ liệu của tài khoản cũ.
- `CoachCleanup : UserDataCleanup` làm ba việc: huỷ unique work của `CoachAiWorker`, huỷ alarm tick, xoá store
  `healthos_coach`. Phase 7 bổ sung việc huỷ thông báo.
- Bề mặt nào cũng tự gate: widget dùng `WidgetPrivacy.gate` (phase 4), thông báo dùng `CoachNotificationPolicy`
  (phase 7). Thẻ Home thì không gate, vì nó nằm trong app đã mở khoá. [RT#9]

## Files to Create / Modify

Đường dẫn Kotlin tương đối với `app/src/main/java/vn/uit/healthos/`.

- Create: `feature/coach/CoachApi.kt` (Retrofit và DTO khớp contract phase 2: `local_datetime` có offset,
  `valid_until`, `CoachFacts` có kiểu)
- Create: `feature/coach/CoachRepository.kt`, `feature/coach/LocalNudgeCopy.kt`, `feature/coach/CoachAiWorker.kt`,
  `feature/coach/CoachTrigger.kt`, `feature/coach/CoachTickScheduler.kt`, `feature/coach/CoachTickReceiver.kt`,
  `feature/coach/CoachCleanup.kt` (đăng ký `@IntoSet` trong module Hilt của coach)
- Modify: `HealthOsApp.kt` (khởi động collector)
- Modify: `feature/hydration/HydrationRepository.kt`, `feature/meals/MealsRepository.kt` (gọi `coachTrigger.poke()`)
- Modify: `AndroidManifest.xml` (khai báo `CoachTickReceiver` với `exported="false"`, cộng các intent filter hệ thống ở
  trên)
- Modify: `res/values/strings.xml` (chuỗi fallback)
- **Không** sửa `WidgetUpdater.kt` ở phase này; phase 4 nối widget vào. [RT#14]
- Create tests: `CoachRepositoryTest` (MockWebServer + Turbine), `LocalNudgeCopyTest`, `CoachTickSchedulerTest`
  (hàm thuần chọn exact hay inexact và tính thời điểm)

## Tasks & Steps

1. DTO và API. Test parse với JSON mẫu của phase 2. Test serialize một request được dựng từ sự kiện tên
   "SECRET-TITLE-123" và khẳng định chuỗi đó không có trong body. [RT#13]
2. Viết `LocalNudgeCopy` cho cả 11 giá trị của `CoachMoment`. Test chạy trên `CoachMoment.entries`: moment nào cũng có chuỗi, và mọi
   placeholder đều được điền.
3. Viết `CoachRepository` gồm mutex, fingerprint, owner guard, collector của `CoachTrigger`; thêm `CoachCleanup`.
4. Viết `CoachAiWorker`: làm mới bữa ăn khi cache cũ, chỉ xin AI khi moment đổi, dùng REPLACE.
5. Viết `CoachTickScheduler` và `CoachTickReceiver`.

## Verification

- `.\gradlew :app:testDebugUnitTest --tests "*Coach*"`
- Thủ công:
  - Bật chế độ máy bay lúc đang có `HYDRATION_GAP`, bấm +250 ml: câu LOCAL đổi trong ≤ 2 giây.
  - Bật mạng lại: trong ≤ 1 phút câu đổi sang `source=AI`, nếu đo p95 ở phase 2 cho phép.
  - Đổi giờ máy sang 22:20: gợi ý chuyển sang `BEDTIME_WINDDOWN` ngay.

## Extension trace

Biến thể kế tiếp có thật là một khoảnh khắc mới, vd. `MED_WITH_FOOD` (uống thuốc cần ăn no).

- Phần giữ nguyên: hợp đồng `CoachMoment` + `CoachFacts` + response.
- Phần phải đổi: thêm enum ở client và trong schema server, một luật trong selector, một chuỗi fallback, một dòng
  trong bảng rule server.
- Bằng chứng: test "mọi `CoachMoment` có chuỗi local và có rule ở server" chạy trên `entries`, nên thiếu một chỗ là
  test đỏ. Không cần registry hay plugin.
