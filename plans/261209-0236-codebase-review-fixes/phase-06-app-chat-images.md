---
phase: 6
title: "App chat images"
status: in-progress
priority: P2
effort: "2h"
dependencies: [4]
---

# Phase 6: App chat images

## Goal
Images in AI doctor and friend chats still show after the conversation reloads from the server, loaded through Core with the user's token, and the token never goes to any other host.

Finding: #8 (app side) from [the review report](../reports/261209-0830-code-review-codebase-ultra.md). Contract C6 in [plan.md](./plan.md).

## File ownership
Paths under `app/src/main/java/vn/uit/healthos/` and `app/src/test/java/vn/uit/healthos/`.
- Create: `core/network/ApiImageLoader.kt` (Hilt-provided Coil `ImageLoader` for API images)
- Modify: `core/network/NetworkModule.kt` (provide it), `feature/chat/MessageBubble.kt`, `feature/chat/ChatViewModel.kt` (`toUi` URL mapping only), a new `UserDataCleanup` binding for the loader's caches (in `NetworkModule` or a small module next to `ApiImageLoader`)
- Tests: create `core/network/ApiImageUrlTest.kt`

## Tasks & Steps
1. `ApiImageLoader`: a Coil 3 `ImageLoader` built with `OkHttpNetworkFetcherFactory` over the existing authenticated `OkHttpClient` (so 401 goes through `TokenAuthenticator`), plus an interceptor that fails any request whose host is not the `HEALTHOS_BASE_URL` host. It has its own memory and disk cache, cleared through a `UserDataCleanup` binding, so `SessionCleaner` clears it both on sign-out and when a different user signs in after an expired session. The allowed host comes from `BuildConfig.HEALTHOS_BASE_URL`.
2. <!-- Red Team: double slash --> `resolveApiImageUrl(url, baseUrl)`: a relative path starting with `/v1/` is resolved with `baseUrl.toHttpUrl().resolve(path)` (the base URL ends with `/`, so plain concatenation gives `//v1/`); absolute `https` URLs and local `content://`/`file://` preview URIs pass through unchanged. Unit-test it in `ApiImageUrlTest.kt` with the real base value `http://10.0.2.2:8000/`.
3. `ChatViewModel.toUi` maps attachment URLs with `resolveApiImageUrl`. `MessageBubble` uses `ApiImageLoader` for API URLs and the default loader for local preview URIs.
4. Keep the local `previewUri` path for messages still sending, as today.

## Verification
- `.\gradlew :app:testDebugUnitTest --tests "vn.uit.healthos.core.network.ApiImageUrlTest"` passes; `.\gradlew :app:lintDebug` passes.
- Against the Phase 4 backend on the emulator: send a photo to the AI doctor, leave and reopen the chat; the image still shows. Sign out and sign in as another user; the image is not shown from cache.

## Success criteria
- [ ] Reloaded chat images display on device against the tunnelled backend.
- [x] The image loader never sends the bearer token to a host other than the API host.
- [x] Signing out, or a different user signing in, clears cached chat images.

## Risk assessment
- `SessionCleaner` is not edited; the cleanup is a new binding it already iterates.
- The authenticated client adds the bearer to every request it sends, so the host check in the loader is what keeps the token on the API host; the unit test must cover a foreign host being refused.
