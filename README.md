# HealthOS Mobile

Native Android client (Kotlin, Jetpack Compose, Material 3) for the HealthOS backend. NT118 course project.

## Requirements

- Android Studio with JDK 21 (the bundled JBR works) and Android SDK platform 37.
- A running HealthOS backend. Its source lives in [server/](server/) (Core API, workers, web app and Docker infra, imported from NT208_HealthOS); see [server/README.md](server/README.md) to start it and [docs/backend-tunnel.md](docs/backend-tunnel.md) to expose it to a phone.

## Run

1. Copy `local.properties.example` to `local.properties` and set `HEALTHOS_BASE_URL`.
2. Build and install:

```powershell
.\gradlew :app:installDebug
```

## Release

Keep the team keystore outside git, fill the four `RELEASE_*` entries in `local.properties` (see `local.properties.example`), then run:

```powershell
.\gradlew :app:assembleRelease
```

The signed APK is written under `app/build/outputs/apk/release/`. Without those entries the release APK is unsigned.

A release build fails unless `HEALTHOS_BASE_URL` is a valid `https://` URL (`verifyReleaseBaseUrl` in `app/build.gradle.kts`). Gradle takes it from `-PHEALTHOS_BASE_URL=...` when that property is given, otherwise from `local.properties`, then from the `HEALTHOS_BASE_URL` environment variable:

```powershell
.\gradlew :app:assembleRelease "-PHEALTHOS_BASE_URL=https://api.<your-domain>/"
```

## Checks

```powershell
.\gradlew assembleDebug testDebugUnitTest lintDebug
```

## Project layout

- `app/src/main/java/vn/uit/healthos/core/designsystem` — Vital Bloom theme (colours, Be Vietnam Pro type, shapes, motion) and shared components (`VitalOrb`, `BentoCard`, `MetricTile`, buttons, state views).
- `core/designsystem/glass` — Liquid Glass layer built on [Kyant backdrop](https://github.com/Kyant0/AndroidLiquidGlass): `GlassRoot` paints the ambient backdrop, `Modifier.liquidGlass` draws frosted, refracting surfaces (Chrome for navigation, Material for cards, Control for buttons). Blur needs Android 12+ and refraction Android 13+; older devices get an opaque fallback. Tab screens pad their scroll content with `LocalBottomChromeInset` so it can pass under the floating tab bar.
- `core/network` — Retrofit/OkHttp setup, bearer auth with single-flight token refresh, `ApiResult` error mapping, SSE client.
- `core/data` — encrypted session store (DataStore + Tink), Room database, offline outbox (`OutboxRepository` + `OutboxWorker`).
- `navigation` — routes, bottom bar and `AppNavHost`; each feature adds one `xxxGraph()` call.
- `feature/<name>` — one package per feature, owned by one developer.

- `server/` — the HealthOS backend this app talks to: FastAPI Core API (`backend`), AI, queue and notification workers (`services`), the Next.js web app that serves the emergency card page (`frontend`), API contracts and Docker infra. The NT208 Expo app is not included; this Android app replaces it.

Plans and phase files live in [plans/](plans/).

## Smart Coach

One short sentence, chosen on the phone from today's data and the clock (meal times, a water gap, heat, an upcoming class or exam, bedtime), shown in four places: the **Smart Coach** home-screen widget (2x2, 4x2, 4x3), a one-line hint in the Steps, Hydration and Vital Score widgets when they are tall, the **Smart Coach** card on Home (the old AI-tip tile), and push reminders. The phone picks the moment and writes a Vietnamese sentence at once, offline; the backend (`POST /v1/coach/nudge`) later replaces the wording with a model-written one.

- **Privacy.** Calendar event titles never leave the phone; only the event type (class, exam, workout, meeting) and its start time are read. Widgets and notifications follow the app-lock rules: with the app lock on they show nothing private, and a signed-out account gets nothing.
- **Calendar.** Optional. Settings → Smart Coach → *Dùng lịch để gợi ý* asks for the calendar permission when you turn it on; the Home card also offers it once.
- **Sleep schedule.** Bedtime and wake time come from the phone first (Health Connect sleep sessions of the last 14 days plus the next alarm clock), then the account (`sleep_schedule` in `/v1/preferences/me`), then 23:00 and 06:30. Settings shows which one is in use and lets you set the account times.
- **Reminders.** One master switch in Settings → Smart Coach. Four Android channels (water, meals, bedtime, before an event) can be switched off individually from *Tuỳ chỉnh từng loại*, which opens the system notification settings. At most 4 a day, 90 minutes apart, none while you sleep, none during the app, and each moment once per day.

## Adding an offline write

1. Implement `OutboxHandler` for a new type string, e.g. `meal.create`.
2. Bind it in the feature's Hilt module with `@Binds @IntoMap @StringKey("meal.create")`.
3. Call `OutboxRepository.enqueue("meal.create", payload, Payload.serializer())`.

The worker sends items oldest first once the device is online, keeps retryable failures, and drops items the server rejects.
