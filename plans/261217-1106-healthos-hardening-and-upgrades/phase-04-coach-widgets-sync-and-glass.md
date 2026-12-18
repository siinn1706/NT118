---
phase: 4
title: "Smart Coach, Glance Widgets, Data Sync & Liquid Glass Polish"
status: completed
priority: P1
effort: "2d"
dependencies: [2, 3]
---

# Phase 4: Smart Coach, Glance Widgets, Data Sync & Liquid Glass Polish

## Goal

Đóng toàn bộ lỗi hiển thị Glance Widget, lạnh tiến trình Smart Coach, lệch số liệu Nước/Bước chân/Bữa ăn/Thuốc/Chat DM, độ tương phản WCAG AA trên `VitalOrb`, và điểm nghẽn GPU/recomposition của Liquid Glass.

## Thiết kế & Quyết định kỹ thuật

1. **Smart Coach & Glance Widgets:**
   - **Giới hạn 10 phần tử con của Glance `Column`:** Bọc thân `MetricBar` trong `VitalScoreWidget.kt:154-162` và khối `laterToday` trong `NextDoseWidget.kt:112-123` vào `Column` con (giảm số con trực tiếp từ 11 xuống 4–5, hết lỗi cắt thanh tiến trình Calories và rớt liều thứ 4).
   - **Cập nhật Widget tức thì khi Cold Process (không tạo vòng lặp DI Hilt `[RT#4]`):** Inject `WidgetUpdater` vào `CoachRepository` để `await widgetUpdater.update(WidgetKind.COACH_DEPENDENT)` trực tiếp cuối `recompute()` và `upgradeWithAi()`, đồng thời **gỡ collector `coachRepository.observeNudge()` trùng lặp ở `WidgetAppStateWatcher` (`WidgetUpdater.kt:179-184`)** để không vẽ đúp 4 widget. **Không inject `CoachRepository` vào `HydrationRepository`** (tránh vòng lặp DI `HydrationRepository -> CoachRepository -> CoachContextRepository -> HydrationRepository`); giữ `HydrationRepository` dùng `coachTrigger.poke()` khi ở trong app, còn cho thao tác cold-process trên widget thì gọi trực tiếp `entryPoint.coachRepository().recomputeLocal()` ngay sau `hydrationRepository().addWater(...)` trong `AddWaterAction.onAction()` (`WidgetActions.kt:16-22`) và trong `RefreshCoachAction.onAction()` (`WidgetActions.kt:25-31`).
   - **An toàn khi chỉnh lùi đồng hồ máy (Demo Step 8):** Đổi `NudgePolicy.kt:82` thành `!bedtime && (nowMs - log.lastSentAtMs) in 0 until MIN_GAP_MS -> NudgeDecision.TOO_SOON`, và khi nhận `ACTION_TIME_CHANGED` đặt lại `lastSentAtMs` nếu đang ở tương lai so với `nowMs`.
   - **Đồng bộ số liệu trong `CoachNudgeReducer` & `CalendarEventPicker` `[RT#12]`:** Xóa cảnh báo compiler ở `CoachNudgeReducer.kt:29`; chỉ làm mới lại câu `LOCAL` và cập nhật `selectedAtMs`/`fingerprint` (cho phép gọi lại AI) khi **hash nhóm thô (bucketed material facts)** thay đổi — gồm `waterMl / 250`, `kcalLeft / 100`, `steps / 1000`, `mealsLogged`, `indoorOnly`, `outdoorWarning`, `eventKind`, **tuyệt đối loại trừ các trường trôi theo phút** (`minutesSinceWater`, `eventStartsInMin`) để không bao giờ đốt cạn quota `_LLM_HOURLY_MAX = 6` / `_LLM_DAILY_MAX = 12` (cập nhật `CoachNudgeReducerTest.kt` khớp chính sách mới). Trong `CalendarSignalSource.kt:27-37`, phân loại sự kiện trước rồi lọc `kind != EventKind.OTHER && startsInMin >= PRE_EVENT_MIN_START` trước khi lấy `.minByOrNull { it.beginMs }` (và đưa `event.beginMs` vào `nextBoundary`).
   - **Phủ kín các điểm hở Widget & Quyền riêng tư:** Chuyển `SosWidget.kt:46-63` sang `collectAsState` bên trong `provideContent`; thêm `SmartCoachWidgetReceiver` vào `PinnableWidgets` tại `SettingsScreen.kt:297-305`; bọc `SleepPermissionRationaleActivity.kt` bằng `GlassRoot` + `DetailScaffold` + `verticalScroll` + theme từ `AppPreferencesRepository`; bọc `launcher.launch(...)` trong `HealthConnectPermission.kt:18` bằng `runCatching`; trong `SleepScheduleResolver.kt:130-147` chỉ lưu `KEY_ESTIMATED_DAY` khi `estimate != null` và gọi `refreshPhoneEstimate(force = true)` khi bật `setUsePhoneSleep(true)`. Che số bước trên notification của `StepSensorService` (`VISIBILITY_PRIVATE` + bản công khai chung) và xóa/che notification `CoachNotifier` ngay khi bật `appLockEnabled`.
2. **Đồng bộ dữ liệu xuyên module (không cần migration Room):**
   - **Nước uống (`HydrationRepository.kt`, `HomeRepository.kt`, `TodaySnapshotRepository.kt`) `[RT#13]`:** Không chèn dòng cộng dồn `loggedAtMs = 0L` vào `hydration_logs` (tránh phá cờ `serverWaterAhead` và tránh cộng đúp khi race với `OutboxProcessor`). Thay vào đó lưu 1 cặp **có thể ghi đè** `(serverHydrationDate, serverBaselineMl)` trong DataStore `healthos_widgets` (xóa khi đăng xuất): khi `HomeRepository.refresh()` nhận `kpis.hydrationMl` hôm nay từ backend (đã tính theo ngày địa phương ở Phase 1) và **không có item `hydration-<today>` nào đang chờ/đang chạy trong `outbox`**, cập nhật `serverBaselineMl = maxOf(0, serverMl - localTotal)`; tổng nước hiển thị = `serverBaselineMl + localTotal`, và `serverWaterAhead` giữ đúng nghĩa `serverBaselineMl > 0 && lastLocalDrinkToday == null` (vừa hết đóng băng `+250 ml`, vừa không double-count, vừa không cần migration Room!).
   - **Bước chân (`DailyStepEntity.kt` & `StepCounterRepository.kt`):** Lưu thêm mốc boot (`bootEpochMs` qua `SharedPreferences`/`DataStore` hoặc re-anchor khi đăng xuất), re-anchor `lastSensorValue` sau khi đăng xuất (kể cả khi cùng user đăng nhập lại), và chỉ cộng tiếp delta qua nửa đêm nếu `latestOverall.date == today.minusDays(1)`, cùng boot epoch và trong cửa sổ ngắn (`<= 15` phút).
   - **Bữa ăn (`MealsViewModel.kt`, `MealsRepository.kt`, `MealLocalDays.kt`, `MealOutboxHandler.kt`, `SnapScreen.kt`):**
     - Giữ bản gốc `1.0x` trên `AnalysisDraftUi` để `selectPortionOption` nhân đúng `proteinG`/`carbsG`/`fatG` và gram/calo từng món theo `opt.multiplier`; `removeDraftItem` trừ đúng macro của món bị xóa và bỏ chọn chip khẩu phần; xóa hết danh sách món không hồi sinh `rawNutrition?.ingredients`; ở `ManualEntryScreen`, thêm ô chỉnh gram hoặc nhân tỷ lệ macro/gram khi người dùng sửa `manualCaloriesText`.
     - Dùng `localDayTicker(zone).flatMapLatest` trong `observeTodayPendingMeals()`; cộng bữa ăn offline vào `weeklyCalories` và `TodayMetrics.caloriesIn`; kích hoạt làm mới `DASHBOARD_DEPENDENT` + `SMART_COACH` sau ghi/xóa bữa ăn; trong `MealOutboxHandler` bỏ xóa `pending_meals` khi HTTP `401/403` và cài `onDropped` xóa dòng mồ côi khi hết `maxAttempts`; thêm xác nhận/Undo + `OUTBOX_TYPE_MEAL_DELETE` cho `deleteMeal` và khóa double-tap `capturing` trên `SnapScreen`.
   - **Thuốc, Thời tiết, Chat DM & Bảng xếp hạng:** Cập nhật cả `WidgetKind.SMART_COACH` mỗi khi thao tác liều thuốc; mở rộng cửa sổ `HomeViewModel.observeNextDose()` khớp với `NextDoseWidget`; gọi `coachTrigger.poke()` khi thời tiết/bước chân đổi ngưỡng và xóa `ClimateRepository.cached` khi đăng xuất; thu nhận `RealtimeEvent.MessageAck` trong singleton `RoomDirectChatRepository`, loại bỏ khoảng trống cache khi `loadLatest(trimCache = true)`, chỉ gán `lastMarkedRead` khi thành công và không tăng badge chưa đọc cho hội thoại đang mở; tách `syncTodaySteps()` + `visibility()` ra khỏi `loadJob` bị hủy khi đổi tab trong `LeaderboardViewModel` và căn cân đối `Podium` 2 người.
3. **Độ tương phản `VitalOrb`, Hiệu năng Liquid Glass & Accessibility:**
   - `VitalOrb.kt`, `HomeScreen.kt:625-629`, `PpgScreen.kt:127-257`, `ThemeContrastTest.kt`: Thêm `VitalOrbDefaults.contentColorFor(score, isDark)` chọn mực tối (`#04201C`) trên tâm orb sáng ở Light Mode (`good`/`watch`) và mực sáng phù hợp ở vùng tối, bảo đảm tương phản >= 4.5:1 trên mọi dải điểm và khóa bằng unit test `ThemeContrastTest`.
   - `SdfUnionShader.kt:119-134,321-360`, `GlassMorphPopover.kt:222-240`, `LiquidGlass.kt:417-420`, `InteractiveHighlight.kt:85-96,164`: Đọc `light?.angle` bên trong lambda `effects = { ... }` (0 recompose ở 30 Hz nghiêng máy); chỉ compose `sdfMorphNeck` trong pha chuyển động (`Detaching`/`Travelling`/`Arriving`) trong khung giới hạn `trigger ∪ platter`; tính bóng đổ giải tích ngay trong shader SDF (hoặc cache `BlurMaskFilter` + `drawRoundRect` không dùng `Path.combine` mỗi frame); tái sử dụng `Paint()` và `ShaderBrush` theo instance.
   - `LeaderboardScreen.kt:74-128,349-358`: Bọc `LazyColumn` trong `layerBackdrop` + `ScrollEdgeEffect(ScrollEdge.Bottom)` cho `PinnedMeRow`.
   - Tôn trọng `LocalReducedMotion` ở `GlassSpinner`, `SkeletonList`, `VitalOrb`; tôn trọng `GlassRendering.Solid` ở `BottomBar.selectionLens`; thêm `.minimumInteractiveComponentSize()` trên `GlassToolbarItem` và vùng chạm 48dp cho nút trên widget; dịch `meal.status` ra `strings_meals.xml`, gộp semantics cho biểu đồ calo/tuân thủ thuốc, và dùng `GlassSpinner` trong `LoadingState`.

## Files to Create / Modify

- Modify: `feature/widget/VitalScoreWidget.kt`, `NextDoseWidget.kt`, `SosWidget.kt`, `WidgetActions.kt`, `WidgetUi.kt`, `WidgetUpdater.kt`, `TodaySnapshotRepository.kt`
- Modify: `feature/coach/CoachRepository.kt`, `CoachNudgeReducer.kt`, `NudgePolicy.kt`, `CalendarSignalSource.kt`, `CoachNotifier.kt`, `SleepPermissionRationaleActivity.kt`, `HealthConnectPermission.kt`, `SleepScheduleResolver.kt`, `CoachViewModel.kt`
- Modify: `feature/hydration/HydrationRepository.kt`, `feature/home/HomeRepository.kt`, `HomeViewModel.kt`, `HomeScreen.kt`, `VitalScore.kt`
- Modify: `feature/steps/DailyStepEntity.kt`, `StepCounterRepository.kt`, `StepSensorService.kt`, `StepServicePolicy.kt`
- Modify: `feature/climate/ClimateRepository.kt`, `feature/meds/MedsRepository.kt`, `DoseAlarmReceiver.kt`
- Modify: `feature/meals/MealsViewModel.kt`, `MealsRepository.kt`, `MealLocalDays.kt`, `MealOutboxHandler.kt`, `SnapScreen.kt`, `ManualEntryScreen.kt`, `MealsScreen.kt`
- Modify: `feature/friends/DirectChatRepository.kt`, `DirectChatViewModel.kt`, `FriendsViewModel.kt`
- Modify: `feature/leaderboard/LeaderboardViewModel.kt`, `LeaderboardScreen.kt`, `feature/profile/SettingsScreen.kt`
- Modify: `core/designsystem/component/VitalOrb.kt`, `GlassMorphPopover.kt`, `GlassToolbar.kt`, `GlassProgress.kt`, `StateViews.kt`, `core/ui/TabLoading.kt`
- Modify: `core/designsystem/glass/LiquidGlass.kt`, `InteractiveHighlight.kt`, `core/designsystem/motion/SdfUnionShader.kt`, `navigation/BottomBar.kt`
- Modify / Create unit tests: `ThemeContrastTest`, `NudgePolicyTest`, `CoachNudgeReducerTest`, `CalendarEventPickerTest`, `TodayMetricsTest`, `StepDeltaCalculatorTest`, `MealLocalDaysTest`, `DirectChatViewModelTest`, `LeaderboardViewModelTest`

## Tasks & Steps

- [x] Sửa tràn >10 con ở `VitalScoreWidget` & `NextDoseWidget`, cập nhật widget trực tiếp từ `CoachRepository` (gỡ collector coach trùng ở `WidgetAppStateWatcher`), gọi `coachRepository().recomputeLocal()` trong `AddWaterAction` & `RefreshCoachAction` (không inject `CoachRepository` vào `HydrationRepository` `[RT#4]`), thêm `SmartCoachWidgetReceiver` vào `SettingsScreen`.
- [x] Sửa `NudgePolicy` khi lùi đồng hồ, `CoachNudgeReducer` theo hash bucketed material facts (`[RT#12]`), `CalendarEventPicker` lọc loại/ngưỡng thời gian, `SosWidget` reactive, `SleepPermissionRationaleActivity` edge-to-edge, và che notification khi bật App Lock.
- [x] Sửa đồng bộ nước uống bằng `serverBaselineMl` có thể ghi đè trong DataStore khi không có outbox nước pending (giữ nguyên `serverWaterAhead` `[RT#13]`), mốc bước chân khi đăng xuất/qua ngày, toàn bộ logic macro/khẩu phần/offline ở `Meals`, và các lỗi `DirectChat`/`Leaderboard`/`Climate`/`HomeNextDose`.
- [x] Khắc phục tương phản `VitalOrb` Light Mode (khóa bằng `ThemeContrastTest`), loại bỏ recompose 30 Hz + cấp phát mỗi frame ở Liquid Glass/SDF, bổ sung `layerBackdrop` cho `PinnedMeRow` và hoàn thiện ReducedMotion/A11y/48dp touch targets.
- [x] Chạy toàn bộ unit tests và lint.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → 100% pass, hết cảnh báo compiler tại `CoachNudgeReducer.kt:29` và `TodaySnapshotRepository.kt:78`.
- Kiểm tra trực quan Light Mode: điểm `VitalOrb` trên Home và BPM trên PPG đọc rõ nét; mở `VitalScoreWidget` (3×2) hiển thị đủ cả 3 thanh Steps/Water/Calories; bấm `+250 ml` trên `SmartCoachWidget` đổi cả số nước lẫn câu gợi ý trong < 2 giây.
