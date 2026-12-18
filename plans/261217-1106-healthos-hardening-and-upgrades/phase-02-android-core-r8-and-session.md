---
phase: 2
title: "Android Core, R8 Release Safety, Session & App Lock"
status: completed
priority: P1
effort: "1.5d"
dependencies: [1]
---

# Phase 2: Android Core, R8 Release Safety, Session & App Lock

## Goal

Đảm bảo bản biên dịch R8 (`release`/`benchmark`) không bao giờ xóa DTO mạng hay đóng gói màn hình dev, khóa rò rỉ chéo tài khoản ở lớp mạng/phiên/khóa ứng dụng, và xử lý dứt điểm lỗi xác thực/onboarding.

## Thiết kế & Quyết định kỹ thuật

1. **Khóa an toàn R8 Full-Mode & Dọn mã chết:**
   - `app/proguard-rules.pro`: Bổ sung quy tắc giữ toàn bộ `@kotlinx.serialization.Serializable` trong `vn.uit.healthos.**` và `Companion.serializer(...)`:
     ```proguard
     -keep,allowobfuscation @kotlinx.serialization.Serializable class vn.uit.healthos.** {
         static ** Companion;
     }
     -if @kotlinx.serialization.Serializable class vn.uit.healthos.**
     -keepclassmembers class <1>$Companion {
         kotlinx.serialization.KSerializer serializer(...);
     }
     ```
   - Xóa các method/DTO không còn người gọi thực sự mà R8 đang strip: `DashboardApi.getAiAdvice` (`DashboardAiAdviceDto`), `DashboardApi.getAggregatedMetrics` (`MetricAggregatePointDto`) ở `feature/home/DashboardApi.kt:54-122`, và `AuthApi.me` (`AuthMeDto`) ở `feature/auth/AuthApi.kt:87-131` **cùng với `AuthRepository.refreshSessionInfo()` (`AuthRepository.kt:39,177-183`) và `FakeAuthRepository.refreshSessionInfo()` (`AuthViewModelTest.kt:233`)** `[RT#5]`.
   - Di chuyển `feature/dev/*` (`DesignGalleryScreen`, `DesignGalleryViewModel`, `MotionGallerySection`) sang `app/src/debug/java/vn/uit/healthos/feature/dev/` và đặt 1 file stub duy nhất `app/src/release/java/vn/uit/healthos/feature/dev/DevGraphStub.kt`, đồng thời đăng ký trong `app/build.gradle.kts` (`androidComponents { onVariants(selector().all()) { if (it.buildType != "debug") it.sources.java?.addStaticSourceDirectory("src/release/java") } }`) `[RT#5]` để **mọi variant non-debug** (`release`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease` của `:app:generateBaselineProfile`) đều biên dịch xanh mà không bao gồm `DesignGalleryScreen`.
2. **Tải ảnh bữa ăn & avatar xác thực qua `ApiImageLoader` (giữ chặt ranh giới ảnh chat `[RT#1]`):**
   - `core/network/ApiImageLoader.kt:23-33`: **Giữ nguyên** `isChatAttachmentUrl()` (chỉ khớp `^/v1/conversations/[^/]+/attachments/.+`) cho `MessageBubble.kt:109` để đối tác chat không thể chèn URL `/v1/meals/{id}/image` dụ client gửi Bearer token; tạo thêm hàm riêng `isTrustedApiImageUrl()` cho các đường dẫn tin cậy (`^/v1/(meals/[^/]+/image|users/[^/]+/avatar)$`, `encodedPath` đã tự bỏ query `?v=...`).
   - Cập nhật `MealsScreen.kt:263-268`, `MeScreen.kt:375`, `HomeScreen.kt:307` (`ProfileAvatar`), và `feature/friends/SocialComponents.kt:33` (`InitialAvatar` nhận thêm `avatarUrl` tùy chọn cho `FriendsScreen`/`LeaderboardScreen`) dùng `resolveApiImageUrl(url, BuildConfig.HEALTHOS_BASE_URL)` + `ApiImageLoader` kèm fallback icon/chữ cái đầu khi ảnh lỗi mạng `[RT#1]`.
3. **Chống replay chéo tài khoản, tự phục hồi Tink & thoát bẫy App Lock:**
   - `core/network/AuthInterceptor.kt` & `TokenAuthenticator.kt:25-34`: Gắn `SessionUserTag(tokens.userId)` lên mọi `Request` mang Bearer token. Trong `TokenAuthenticator.authenticate()`, trả `null` ngay nếu `requestTag.userId != current.userId` (ngăn request đang bay của User A được ký lại bằng token của User B); thay `response.priorResponse != null` bằng hàm đếm số lần retry auth `authResponseCount(response) >= 2` để không gãy khi gặp redirect 307/308.
   - `core/data/DataModule.kt:40-49`: Bọc `AndroidKeysetManager.Builder()...build()` trong `runCatching`; nếu gặp `GeneralSecurityException` hoặc `IOException`, xóa SharedPreferences `"healthos_keyset_prefs"`, xóa bí danh `"healthos_master_key"` trong `AndroidKeyStore`, xóa file session DataStore và khởi tạo lại keyset mới một lần duy nhất để rơi an toàn về màn đăng nhập thay vì crash loop ở `HealthOsApp.onCreate()`.
   - `core/data/session/AppLockManager.kt:106`, `SessionCleaner.kt:56-91`, `MainActivity.kt:166,368`, `SettingsScreen.kt:203-205`, `ProfileGraph.kt:86-90`:
     - Xóa `appLockEnabled = false` khi đăng xuất từ `AppLockOverlay` (đặc biệt khi `!canAuthenticate`) và khi đổi sang tài khoản khác (`owner != null && owner != userId`).
     - Trên `SettingsScreen`, đặt `checked = prefs.appLockEnabled` và `enabled = canUseBiometrics || prefs.appLockEnabled` để người dùng luôn tắt được khóa nếu thiết bị vừa gỡ PIN; cập nhật `canUseBiometrics` trong `LifecycleResumeEffect` tại `ProfileGraph.kt`.
     - Khi đổi tài khoản (`SessionCleaner.onSignedIn`), đặt lại mặc định giao diện (`themeMode`, `accentPreset`, `backgroundStyle`, `dynamicColor`, `reducedTransparency`, `stepGoal`), và gọi `profileRepository.syncPreferencesFromServer()` ngay khi `AppNavHost.kt:194-196` đạt `SessionBootstrapState.READY`.
   - Khởi chạy một collector cấp ứng dụng trong `HealthOsApp.onCreate()` lắng nghe `SessionEvents.expired` để luôn gọi `sessionCleaner.onSessionExpired()` ngay cả khi app đang ở nền hoặc phía sau `AppLockOverlay` (khi `AppNavHost` chưa compose). Hủy và kiểm tra `tokenStore.current() == null` đầu `StepSyncWorker` & `RescheduleWorker`.
4. **Sửa lỗi Auth & Onboarding:**
   - `feature/auth/AuthRepository.kt:53-72,138-167` & `core/network/ApiResult.kt:46-48`: Đưa `jsonObject` / `decodeFromJsonElement` vào trong `apiCall(json)` và bắt thêm `IllegalArgumentException`/`IllegalStateException`.
   - `feature/auth/AuthViewModel.kt` & `AuthGraph.kt`: Ánh xạ key `field_errors` từ backend (`password`, `new_password`, `email`, `code`) sang key màn hình hiện tại; thêm `if (_state.value.loading) return` ở mọi hàm submit; thêm `launchSingleTop = true` khi điều hướng `OtpDestination`/`MfaDestination`; thêm `startForgotPassword()` xóa `resetOtpVerified`/`resetToken` khi vào lại luồng Quên mật khẩu.
   - `feature/onboarding/OnboardingViewModel.kt` & `NutritionTargetRestorer.kt`: Chuẩn hóa dấu phẩy `,` thành `.` (tối đa 1 dấu thập phân) cho chiều cao/cân nặng; kẹp `targetWeightKg` điền sẵn trong `[30.0, 200.0]` và kiểm tra tính nhất quán với `GoalDirection`; khôi phục `"step"` trong `applyDraft()`; khóa ô nhập khi `state.loading == true`; lưu `goalDirection` tường minh và kiểm tra lỗi `saveHealthGoal`.

## Files to Create / Modify

- Modify: `app/proguard-rules.pro`, `app/build.gradle.kts` (`androidComponents` gắn `src/release/java` cho mọi variant non-debug `[RT#5]`)
- Modify: `app/src/main/java/vn/uit/healthos/core/network/ApiImageLoader.kt`, `AuthInterceptor.kt`, `TokenAuthenticator.kt`, `ApiResult.kt`
- Modify: `app/src/main/java/vn/uit/healthos/core/data/DataModule.kt`
- Modify: `app/src/main/java/vn/uit/healthos/core/data/session/AppLockManager.kt`, `SessionCleaner.kt`
- Modify: `app/src/main/java/vn/uit/healthos/HealthOsApp.kt`, `MainActivity.kt`, `navigation/AppNavHost.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/auth/AuthApi.kt`, `AuthRepository.kt`, `AuthViewModel.kt`, `AuthGraph.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/onboarding/OnboardingViewModel.kt`, `OnboardingScreen.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/profile/ProfileGraph.kt`, `SettingsScreen.kt`, `MeScreen.kt`, `NutritionTargetRestorer.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/home/DashboardApi.kt`, `HomeScreen.kt`, `feature/meals/MealsScreen.kt`, `feature/friends/SocialComponents.kt`
- Modify: `app/src/main/java/vn/uit/healthos/feature/steps/StepCounterRepository.kt`, `feature/meds/RescheduleWorker.kt`
- Move: `app/src/main/java/vn/uit/healthos/feature/dev/*` → `app/src/debug/java/vn/uit/healthos/feature/dev/*`
- Create: `app/src/release/java/vn/uit/healthos/feature/dev/DevGraphStub.kt` (dùng chung cho `release`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease` `[RT#5]`)
- Create / Update unit tests: `TokenAuthenticatorTest`, `ApiImageUrlTest`, `AuthViewModelTest`, `OnboardingStepsTest`, `AppLockTest`

## Tasks & Steps

- [x] Thêm rule R8 cho `@Serializable` + `$Companion.serializer(...)` vào `proguard-rules.pro` và xóa 3 endpoint/DTO chết cùng `AuthRepository.refreshSessionInfo()` + `AuthViewModelTest.kt:233` `[RT#5]`.
- [x] Tách `feature/dev/*` sang source set `debug`, tạo `src/release/java/.../DevGraphStub.kt` và gắn cho mọi variant non-debug trong `app/build.gradle.kts` (`release`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease`) `[RT#5]`.
- [x] Tách `isChatAttachmentUrl()` (giữ hẹp cho `MessageBubble`) khỏi `isTrustedApiImageUrl()` cho bữa ăn/avatar và cập nhật `MealsScreen`, `MeScreen`, `HomeScreen` (`ProfileAvatar`), `SocialComponents` (`InitialAvatar`) `[RT#1]`.
- [x] Gắn `SessionUserTag` ở `AuthInterceptor`/`TokenAuthenticator`; thêm cơ chế tự phục hồi keyset trong `DataModule.provideAead()`.
- [x] Sửa bẫy vòng lặp App Lock, `LifecycleResumeEffect` cho `canUseBiometrics`, reset preferences khi đổi tài khoản, collector nền cho `SessionEvents.expired`, và hủy worker định kỳ khi đăng xuất.
- [x] Đưa JSON parsing của `login`/`resetPassword` vào `apiCall`; sửa ánh xạ `field_errors`, double-submit, `startForgotPassword()`, và toàn bộ lỗi nhập liệu/draft ở `OnboardingViewModel`.
- [x] Viết/cập nhật unit tests và kiểm tra R8 `mapping.txt`.

## Verification

- `.\gradlew assembleDebug testDebugUnitTest lintDebug` → 100% xanh, 0 lỗi lint.
- `.\gradlew :app:assembleBenchmark` → kiểm tra `app/build/outputs/mapping/benchmark/mapping.txt`:
  - **Có mặt:** `vn.uit.healthos.feature.steps.HealthIngestResultDto ->` và `$$serializer` / `$Companion`.
  - **Vắng mặt:** `vn.uit.healthos.feature.dev.DesignGalleryScreen`.
