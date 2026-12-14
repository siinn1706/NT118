---
phase: 1
title: "Tín hiệu ngữ cảnh & bộ chọn khoảnh khắc"
status: completed
priority: P1
effort: "3d"
dependencies: [2]
---

# Phase 1: Tín hiệu ngữ cảnh & bộ chọn khoảnh khắc

## Goal

Gom mọi tín hiệu cần cho gợi ý thành một `CoachContext` thuần dữ liệu, và một `CoachMomentSelector` thuần (không
Android) chọn khoảnh khắc ưu tiên nhất tại một thời điểm.

## Thiết kế

`CoachContext` đọc toàn bộ từ local, không gọi mạng. Nó **không** đi qua `WidgetPrivacy`: việc chặn hiển thị là của
từng bề mặt (widget, thông báo), không phải của nguồn dữ liệu. [RT#9]

| Trường | Nguồn |
|---|---|
| `now: ZonedDateTime` | đồng hồ |
| `steps`, `stepGoal`, `kcalIn`, `kcalTarget`, `waterMl`, `waterTargetMl` | `TodayMetrics.compute(...)` gọi trực tiếp với cùng input mà `TodaySnapshotRepository.observeToday()` dùng, nhưng **không qua** `WidgetPrivacy.gate` — tách một hàm `observeTodayRaw()` không gate trong repository đó, và `observeToday()` gọi lại nó rồi gate [RT#9] |
| `lastWaterAtMs: Long?` | query mới `HydrationDao.lastLoggedAt()` = `SELECT MAX(loggedAtMs) FROM hydration_logs` (không lọc theo ngày, để giờ thức qua nửa đêm vẫn đúng) [RT#4][RT#15] |
| `serverWaterAhead: Boolean` | `kpis.hydrationMl > localHydrationMl` (nước ghi ở web/máy khác, không biết giờ) → selector **không** chọn `HYDRATION_GAP` [RT#6] |
| `mealsLoggedToday: Set<MealSlot>` | meal đã sync + `PendingMealEntity`; slot lấy từ `mealType` (`breakfast/lunch/dinner`), chỉ suy theo giờ ghi khi `mealType` null hoặc `snack` [RT#6] |
| `mealsKnown: Boolean` | `false` khi cache bữa ăn rỗng hoặc cũ hơn hôm nay → selector không chọn `MEAL_*`/`PRE_EVENT_FUEL` (tránh nhắc ăn khi đã ăn); phase 3 làm mới cache [RT#6] |
| `apparentTempC: Double?`, `outdoorWarning` | bản lưu bền trong DataStore `healthos_widgets` (xem dưới), chấp nhận nếu ≤ 3 giờ tuổi [RT#5] |
| `nextEvent: CalendarEventSignal?` | `CalendarSignalSource` (mới) |
| `sleepWindow: SleepWindow` | `SleepScheduleResolver` (xem dưới): lịch ngủ trên điện thoại trước, rồi theo tài khoản, rồi mặc định 23:00 / 06:30 |
| `nextDoseAtMs: Long?` | `NextDoseSelector` sẵn có |

**Lưu thời tiết bền [RT#5]:** `ClimateRepository` hiện chỉ cache trong bộ nhớ (`@Volatile var cached`, TTL 1 giờ,
`ClimateRepository.kt:40-41,102`), nên worker chạy trong process mới không có số liệu. Sau mỗi lần
`getConditions()` thành công, ghi `apparentTempC`, `outdoorWarning`, `fetchedAtMs` vào store `healthos_widgets` cạnh
`KEY_HYDRATION_TARGET` (store này đã được xoá khi đăng xuất qua `WidgetDataModule`).

**Nguồn giờ ngủ/dậy (quyết định 2026-12-14):** `SleepScheduleResolver` thử lần lượt, lấy nguồn đầu tiên có dữ liệu:

1. **Điện thoại.**
   - Giờ đi ngủ và giờ thức là trung vị `startTime` / `endTime` của `SleepSessionRecord` trong Health Connect, 14
     ngày gần nhất, cần ít nhất 3 phiên. Quyền `android.permission.health.READ_SLEEP`.
   - Giờ thức của ngày mai được ưu tiên lấy từ `AlarmManager.getNextAlarmClock()` nếu báo thức đó rơi vào khoảng
     04:00–10:00. API này là public và không cần quyền.
   - Lịch "Giờ đi ngủ" của Digital Wellbeing **không có API công khai**, nên không đọc được.
   - Việc đọc Health Connect chạy khi app ở foreground, tối đa 1 lần/ngày, và lưu kết quả đã suy ra vào DataStore. Như
     vậy worker và receiver không cần quyền đọc nền `READ_HEALTH_DATA_IN_BACKGROUND`.
2. **Tài khoản.** Trường `sleep_schedule` của `/v1/preferences/me` (phase 2), đồng bộ theo mẫu
   `PreferenceSyncPolicy` sẵn có.
3. **Mặc định:** 23:00 / 06:30.

Kết quả là `SleepWindow(bedtime, wakeTime, source: PHONE | ACCOUNT | DEFAULT)`. Dòng `source` được hiển thị ở
Settings (phase 6).

**Coach day [RT#4]:** "hôm nay" của coach chạy từ `wakeTime` đến `wakeTime` hôm sau (bedtime 00:30 vẫn thuộc ngày
trước). Hàm thuần `coachDay(now, sleepWindow): LocalDate` dùng cho nhật ký thông báo (phase 7) và cho cửa sổ selector.

`CalendarEventSignal(kind: EventKind, startsInMin: Int, durationMin: Int)` — **không có trường chuỗi**. `EventKind` =
`CLASS, EXAM, WORKOUT, MEETING, OTHER` (MEETING được thêm vì người dùng muốn nhắc ăn trước cả buổi họp). Phân loại trên máy bằng từ khoá vi/en, bỏ dấu
(vd. "hoc", "lop", "class", "lecture" → CLASS; "thi", "exam", "kiem tra" → EXAM; "gym", "chay", "da bong", "yoga" →
WORKOUT; "hop", "meeting", "meet", "sync", "phong van" → MEETING). Chỉ xét sự kiện không phải all-day, chưa bị từ chối, bắt đầu trong 3 giờ tới, ở các lịch `VISIBLE = 1`.

**Chống lộ tiêu đề [RT#13]:** projection của query chỉ gồm `BEGIN, END, ALL_DAY, SELF_ATTENDEE_STATUS, TITLE`; tiêu
đề chỉ sống trong hàm phân loại bên trong `CalendarSignalSource`, không được trả ra, log hay đưa vào `facts`.

`CoachMoment` (enum, thứ tự = ưu tiên khi trùng):

1. `BEDTIME_WINDDOWN` — trong 45 phút trước `bedtime`.
2. `PRE_EVENT_FUEL` — sự kiện CLASS/EXAM/WORKOUT/MEETING bắt đầu sau 30–90 phút, `mealsKnown` và chưa ghi bữa của slot hiện
   tại.
3. `HEAT_HYDRATION` — `apparentTempC ≥ 32` và `waterMl < tỉ lệ mục tiêu theo giờ thức`.
4. `HYDRATION_GAP` — giờ thức, `!serverWaterAhead`, `waterMl < tỉ lệ mục tiêu`, và `now - max(lastWaterAt, wakeAt)
   ≥ 120 phút` (không bao giờ âm). [RT#4][RT#6]
5. `MEAL_BREAKFAST` / `MEAL_LUNCH` / `MEAL_DINNER` — trong cửa sổ bữa (06:30–09:00 / 11:00–13:00 / 17:30–19:30, cửa sổ
   sáng dời theo `wakeTime`), `mealsKnown` và chưa ghi bữa đó.
6. `MOVE_NUDGE` — 15:00–19:00 và `steps < 50% stepGoal`; nếu `outdoorWarning != NONE` thì đặt `indoorOnly = true`.
7. `MORNING_BRIEF` — 60 phút đầu sau `wakeTime`.
8. `DAY_RECAP` — 20:00 đến trước `BEDTIME_WINDDOWN`.
9. `STEADY` — mặc định.

`CoachMomentSelector.select(ctx): CoachMomentPick(moment, validUntil, facts: CoachFacts)`.
`CoachFacts` là **data class có kiểu**, khớp 1-1 với model `CoachFacts` phía server (phase 2), không phải map tự do
[RT#13]. `validUntil` = lúc khoảnh khắc chắc chắn đổi (hết cửa sổ, tới bedtime...).

## Files to Create / Modify

Đường dẫn Kotlin tương đối với `app/src/main/java/vn/uit/healthos/`.

- Create: `feature/coach/CoachContext.kt` (data classes, `CoachFacts`, `EventKind`, `MealSlot`, `SleepWindow`,
  `coachDay`)
- Create: `feature/coach/CoachMomentSelector.kt` (thuần Kotlin)
- Create: `feature/coach/CalendarSignalSource.kt` (`CalendarContract.Instances`, kiểm quyền, trả `null` khi chưa cấp)
- Create: `feature/coach/EventKindClassifier.kt` (thuần, chuẩn hoá bỏ dấu)
- Create: `feature/coach/CoachContextRepository.kt` (gom nguồn, `suspend fun current()`)
- Create: `feature/coach/SleepScheduleResolver.kt` (Health Connect + `getNextAlarmClock` + tài khoản + mặc định; hàm
  chọn nguồn và tính trung vị là hàm thuần)
- Modify: `feature/hydration/HydrationRepository.kt` (`lastLoggedAt()` trong DAO; **không** thêm index hay migration
  [RT#15])
- Modify: `feature/widget/TodaySnapshotRepository.kt` (`observeTodayRaw()` không gate; lưu/đọc thời tiết bền)
- Modify: `feature/climate/ClimateRepository.kt` (sau khi fetch thành công thì ghi bản lưu bền)
- Modify: `core/data/session/AppPreferencesRepository.kt` (`usePhoneSleepSchedule`, `coachNotificationsEnabled`,
  `calendarSignalsEnabled`; mọi trường mới có giá trị mặc định; giờ ngủ/dậy không lưu ở đây mà do
  `SleepScheduleResolver` trả về)
- Modify: `AndroidManifest.xml` (`READ_CALENDAR`, `android.permission.health.READ_SLEEP`, activity/alias cho
  `ACTION_SHOW_PERMISSIONS_RATIONALE` và `VIEW_PERMISSION_USAGE` mà Health Connect yêu cầu)
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts` (`androidx.health.connect:connect-client`, bản ổn định
  mới nhất — tra Context7 lúc làm)
- Modify: `feature/profile/ProfileApi.kt`, `PreferenceSync.kt` (trường `sleep_schedule`)
- Create tests: `CoachMomentSelectorTest`, `EventKindClassifierTest`, `CoachDayTest`, `SleepScheduleResolverTest`
  (đủ/thiếu 3 phiên, phiên qua nửa đêm, báo thức ngoài 04–10h, Health Connect không có trên máy)

## Tasks & Steps

1. Thêm prefs, DAO query, `observeTodayRaw()` và bản lưu thời tiết bền.
2. Viết `EventKindClassifier` + test bảng từ khoá (có dấu/không dấu, hoa/thường, tiếng Anh).
3. Viết `CalendarSignalSource` với projection tối thiểu; chỉ chạy khi có quyền **và** `calendarSignalsEnabled`.
4. Viết `CoachMomentSelector` + test bảng: mỗi khoảnh khắc ít nhất một ca trúng, một ca trượt; ca trùng kiểm thứ tự ưu
   tiên; bedtime 00:30 với `now` = 23:59 và 00:01; `serverWaterAhead`; `mealsKnown = false`; bữa ghi lúc 13:20 có
   `mealType = lunch`; không có thời tiết/lịch.
5. `SleepScheduleResolver`: kiểm `HealthConnectClient.getSdkStatus` trước, không có thì bỏ qua nguồn điện thoại.
6. `CoachContextRepository.current()` gom nguồn; nguồn nào lỗi thì trường đó null, không throw.

## Verification

- `.\gradlew :app:testDebugUnitTest --tests "*Coach*" --tests "*EventKind*"`
- Test khẳng định `CalendarEventSignal` và `CoachFacts` không có trường `String` nào ngoài enum.

## Risks

- Giờ ăn khác nhau theo người: cửa sổ bữa là hằng số trong selector, dời theo `wakeTime`.
- Phân loại từ khoá sai chỉ làm gợi ý kém cụ thể (rơi về `OTHER`), không gây hại.
