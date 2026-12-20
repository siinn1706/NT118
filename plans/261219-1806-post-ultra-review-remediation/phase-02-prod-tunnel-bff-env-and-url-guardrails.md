---
phase: 2
title: "Production Tunnel, BFF Rate-Limit, Env & Emergency URL Guardrails"
status: pending
priority: P1
effort: "1d"
dependencies: [1]
---

# Phase 2: Production Tunnel, BFF Rate-Limit, Env & Emergency URL Guardrails

## Goal

Khóa toàn bộ lỗ hổng cấu hình production tunnel: khôi phục rate limit IP trên Web BFF (`U8`), sửa bộ kiểm tra `render-env.mjs --target prod` và kết nối `ai-worker` (`U9`), cưỡng chế `APP_URL` HTTPS xuyên từ server tới chính sách NFC Android (`U10`), sửa endpoint `ws_smoke_ticket` (`U20`), và đồng bộ `bff-api.yaml` / dọn stub `services/queue-worker` (`U28`).

## Findings Addressed

- **`U8` (High)**: `server/frontend/src/lib/bff-rate-limit.ts:91-101, 134-149`, `server/infra/env/.env.master.example:101`, `server/infra/scripts/render-env.mjs:62, 462-538`, `server/infra/docker/docker-compose.prod.yml:239-277`, `server/backend/app/api/v1/endpoints/auth.py:1554-1595` — `TRUST_PROXY=0` làm rate limit IP trên BFF fail-open 100% lưu lượng prod; `check-password-breach/range/{prefix}` thiếu rate limiter trên Core.
- **`U9` (High)**: `server/infra/scripts/render-env.mjs:290-307, 462-545`, `.env.master.example:21-45, 108-112, 152`, `docker-compose.prod.yml:168-212`, `server/frontend/src/app/.well-known/assetlinks.json/route.ts:3`, `docs/backend-tunnel.md:27-68` — 7 khóa lỗi cứng khi chạy `--target prod` (gồm 4 khóa Expo cũ), gói App Links mặc định `com.nt208.healthos`, và `AI_PROXY_BASE_URL=http://localhost:20128/v1` không gọi được từ container `ai-worker`.
- **`U10` (High)**: `server/backend/app/core/config.py:149, 250-377`, `render-env.mjs:462-538`, `render-env.test.mjs:33-68`, `docker-compose.prod.yml:93-116`, `services/emergency_sos.py:234-246`, `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt:64-97` — thiếu xác thực `APP_URL` ở prod và `NfcPayloadPolicy` chấp nhận HTTP/loopback/LAN/userinfo ở bản release.
- **`U20` (Medium)**: `server/backend/app/api/v1/endpoints/ws_smoke_ticket.py:14-25`, `api/v1/router.py:43, 82`, `server/infra/docker/ws-corebe-smoke/ws-corebe-smoke.py:44` — trùng `/v1` (`404`), UUID 0 không tồn tại (`4401`) và so sánh secret bằng `!=`.
- **`U28` (Low)**: `server/contracts/openapi/bff-api.yaml`, `server/services/queue-worker/`, `render-env.mjs:170-189` — lệch tài liệu BFF OpenAPI và target `queue-worker` chết còn tồn tại trong `render-env.mjs`.

## Pre-Execution Scout Pass (--deep)

- [x] Chạy `git grep -n "ANDROID_APP_LINK_PACKAGE_NAME\|TRUST_PROXY\|APP_URL\|queue-worker" server/ docs/` để kiểm tra mọi điểm tham chiếu trước khi sửa `render-env.mjs` và `docker-compose.prod.yml`.
- [x] Đọc lại `server/infra/scripts/render-env.test.mjs` và `server/backend/tests/startup/test_production_config_validation.py` để nắm đủ bộ fixture prod hiện hành.
- [x] Xác nhận danh sách route BFF `/file` vừa thêm từ Phase 1 để đồng bộ vào `server/contracts/openapi/bff-api.yaml`.

## Thiết kế & Quyết định kỹ thuật

1. **Khôi phục BFF Rate Limiting (`U8`) `[RT#9]`**:
   - Đặt `TRUST_PROXY: "1"` tường minh trong `docker-compose.prod.yml` tại `services.frontend.environment` (an toàn vì `frontend` chỉ bind `127.0.0.1:3000:3000` sau `cloudflared`).
   - Trong `render-env.mjs:validateEnv`, khi `requireProd` bật (`prod` / `staging`), yêu cầu `TRUST_PROXY === "1"`.
   - Trong `server/backend/app/core/rate_limit.py`, định nghĩa mới `rate_limit_pwned_check` (60 req/phút/IP) và gắn `Depends(rate_limit_pwned_check)` cho `GET /v1/auth/check-password-breach/range/{prefix}` trong `auth.py:1554`; đồng thời trong `server/frontend/src/app/api/v1/auth/check-password-breach/range/[prefix]/route.ts:39-53` **bắt buộc chuyển tiếp `headers: visitorIpHeaders(req.headers)` và trả đúng mã `429` thay vì biến thành `502 UPSTREAM_ERROR`** (`[RT#9]`), tránh làm tất cả người dùng Web dùng chung 1 bucket IP container `frontend`.
2. **Kiểm tra `APP_URL` xuyên tầng & Chính sách URL NFC (`U10`) `[RT#3, RT#9]`**:
   - Trong `render-env.mjs`, thêm `"APP_URL"` vào `TARGETS["compose-prod"]` (`lines 210-243`) để `infra/docker/.env.prod` luôn có biến này, đồng thời đưa `"APP_URL"` vào `prodRequired`, `assertNoLocalhost`, và `assertHttps`; cập nhật `loadProductionEnv()` trong `render-env.test.mjs:33-75` cung cấp đủ `APP_URL: "https://healthos.io.vn"`, `TRUST_PROXY: "1"`, và `AI_PROXY_BASE_URL: "http://host.docker.internal:20128/v1"` (`[RT#3]`).
   - Trong `server/backend/app/core/config.py:_validate_protected_runtime_basics(self, runtime_env)` (dùng tham số `runtime_env in PROTECTED_RUNTIME_ENVS` / `runtime_env == "production"`, **không** gọi `self.is_production` không tồn tại `[RT#3]`), xác thực `self.app_url` bắt buộc `https://` và không thuộc `localhost`/`127.0.0.1`/`::1`; cập nhật fixture `_production_required_kwargs` trong `server/backend/tests/api/v1/test_auth_bff_token_exchange.py:83-100, 432-456` và `test_production_config_validation.py` cung cấp `app_url="https://healthos.io.vn"`.
   - Trong `docker-compose.prod.yml`, truyền đồng bộ `APP_URL: ${APP_URL:?APP_URL is required}` cho cả 4 dịch vụ dùng image `../../backend` (`migrate`, `core-be`, `queue-worker`, `queue-beat`) `[RT#3]`.
   - Trong `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt`: mở rộng `NfcPayloadPolicy.validateShareUrl(shareUrl, expiresAtMs, nowMs, requirePublicHttps = !BuildConfig.DEBUG)` (`[RT#9]`):
     - Từ chối vô điều kiện mọi `parsed.rawUserInfo != null` (chặn `https://healthos.io.vn@evil.com/e/x`), mọi host loopback/emulator (`localhost`, `127.0.0.0/8`, `10.0.2.2`, `::1`, `0.0.0.0`, IPv4-mapped IPv6 `[::ffff:127.0.0.1]`), và đường dẫn không bắt đầu bằng `/e/` (khớp `services/emergency_sos.py:239`).
     - Khi `requirePublicHttps == true` (bản release), bắt buộc `scheme == "https"`, host phải có dấu chấm (từ chối single-label nội bộ như `minio`), và từ chối RFC1918 (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`, `fe80::/10`), IPv6 ULA (`fc00::/7`) và CGNAT (`100.64/10`).
3. **Sửa rào cản `render-env.mjs --target prod` & `ai-worker` (`U9`) `[RT#3]`**:
   - Chỉ yêu cầu `EXPO_PUBLIC_API_URL`, `EXPO_PUBLIC_WS_URL`, `EXPO_PUBLIC_WEB_APP_URL`, `EXPO_PUBLIC_MOBILE_OAUTH_REDIRECT_URI` **và chỉ gọi `assertMobileOAuthRedirectAllowlist(effectiveEnv)` (`render-env.mjs:521, 654-663`)** khi `targetNames.includes("mobile")` (cập nhật test `render-env.test.mjs:288-297` truyền `["mobile"]` `[RT#3]`).
   - Đổi giá trị mặc định `ANDROID_APP_LINK_PACKAGE_NAME` từ `"com.nt208.healthos"` sang `"vn.uit.healthos"` tại `.env.master.example`, `render-env.mjs`, `server/frontend/src/app/.well-known/assetlinks.json/route.ts:3`, và cập nhật khẳng định tương ứng tại `server/frontend/src/app/.well-known/assetlinks.json/route.test.ts:27` (`[RT#3]`).
   - Với `GOOGLE_CLIENT_SECRET` / `GITHUB_CLIENT_SECRET` và `ANDROID_APP_LINK_SHA256_CERT_FINGERPRINTS`: chỉ bắt buộc secret OAuth khi tương ứng `GOOGLE_CLIENT_ID` / `GITHUB_CLIENT_ID` được cấu hình (không rỗng), và tài liệu hóa rõ ràng toàn bộ biến prod trong `docs/backend-tunnel.md`.
   - Trong `docker-compose.prod.yml` tại `services.ai-worker`, thêm `extra_hosts: ["host.docker.internal:host-gateway"]`; trong `render-env.mjs` với `--target prod`, từ chối `AI_PROXY_BASE_URL` chứa `localhost`/`127.0.0.1` với thông báo gợi ý dùng `http://host.docker.internal:20128/v1` (nếu proxy chạy trên máy host) hoặc URL HTTPS nhà cung cấp.
4. **Sửa `ws_smoke_ticket` (`U20`) `[RT#4]`**:
   - Đổi `@router.get("/api/v1/ws/smoke-ticket")` trong `ws_smoke_ticket.py:16` thành `@router.get("/ws/smoke-ticket")` (khi gắn dưới `/v1` sẽ thành `/v1/ws/smoke-ticket`) và cập nhật `ws-corebe-smoke.py:44` sang `/v1/ws/smoke-ticket`.
   - Đổi `x_smoke_secret != settings.ws_smoke_secret` sang `not hmac.compare_digest(x_smoke_secret, settings.ws_smoke_secret)`, kiểm tra độ dài tối thiểu `>= 32` ký tự khi kích hoạt, và bổ sung `"WS_SMOKE_SECRET"` vào `TARGETS.backend` và `TARGETS["compose-prod"]` trong `render-env.mjs` (`[RT#4]`).
   - **Tuyệt đối không dùng AI bot (`ai-bot@healthos.local`)** làm subject smoke vì AI bot là thành viên của mọi hội thoại AI riêng tư (`services/ai_bot.py:32-89`) (`[RT#4]`). Thay vào đó, thêm cấu hình tùy chọn `ws_smoke_user_id: str = ""` (`WS_SMOKE_USER_ID`) trong `config.py` trỏ tới một tài khoản tổng hợp cô lập (0 hội thoại, 0 bạn bè) hoặc từ chối `403` nếu chưa cấu hình, để `authenticate_first_frame` (`auth_first_frame.py:45`) thông qua an toàn.
   - Sửa `ws-corebe-smoke.py:44-72`: gửi khung `{"type": "client:hello"}` trước khi chờ `server:hello` trên `/ws`, và trên `/v1/chat/ws/{uuid4}` kiểm chứng nhận đúng phản hồi `event == "error"` (`CHAT_FORBIDDEN`) + mã đóng `4003` (chứng minh xác thực thành công và phân quyền phòng chat hoạt động đúng) (`[RT#4]`), rồi đồng bộ `core-api.yaml`.
5. **Đồng bộ `bff-api.yaml` & gỡ stub `queue-worker` (`U28`) `[RT#3]`**:
   - Bổ sung vào `server/contracts/openapi/bff-api.yaml` các route BFF hiện hành (`/users/{id}/avatar`, `/meals/{meal_id}/image`, `/public/emergency/{token}`, và 4 route `/file` từ Phase 1).
   - Khi gỡ target `queue-worker` chết khỏi `render-env.mjs` (và `render-env.test.mjs`), đồng thời cập nhật toàn bộ consumer còn lại: `server/infra/scripts/validate_docker_ready.ps1:99,106`, `server/infra/docker/docker-compose.dev.yml:285-311`, `sync-env.ps1:4`, `sync-env.sh:5`, `check-env.ps1:3`, và `check-env.sh:4` (`[RT#3]`). <!-- Updated: Validation Session 1 - reconcile all queue-worker, APP_URL, and ws_smoke_ticket consumers -->

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `server/infra/docker/docker-compose.prod.yml` | Modify | ~15 LoC | Kiểm tra `docker compose config` (nếu có Docker) & review YAML |
| `server/infra/scripts/render-env.mjs` | Modify | ~60 LoC | Cập nhật & thêm test trong `render-env.test.mjs` |
| `server/infra/scripts/render-env.test.mjs` | Modify | ~70 LoC | Chạy `node --test server/infra/scripts/render-env.test.mjs` |
| `server/infra/env/.env.master.example` | Modify | ~10 LoC | Chạy `node --test server/infra/scripts/check-env-examples.test.mjs` |
| `server/backend/app/core/config.py` & `core/rate_limit.py` | Modify | ~35 LoC | Cập nhật `test_production_config_validation.py` & `test_auth_bff_token_exchange.py` `[RT#3, RT#9]` |
| `server/backend/app/api/v1/endpoints/auth.py` & `server/frontend/src/app/api/v1/auth/check-password-breach/range/[prefix]/route.ts` | Modify | ~20 LoC | Gắn `rate_limit_pwned_check` + forward `visitorIpHeaders` & trả đúng `429` `[RT#9]` |
| `server/backend/app/api/v1/endpoints/ws_smoke_ticket.py` & `ws-corebe-smoke.py` | Modify | ~40 LoC | Dùng `WS_SMOKE_USER_ID` cô lập, `compare_digest`, gửi `client:hello` & kỳ vọng `4003` `[RT#4]` |
| `server/frontend/src/app/.well-known/assetlinks.json/route.ts` & `route.test.ts` | Modify | ~6 LoC | Cập nhật package mặc định `vn.uit.healthos` và Vitest `[RT#3]` |
| `server/infra/scripts/validate_docker_ready.ps1`, `docker-compose.dev.yml`, `sync-env.*`, `check-env.*` | Modify | ~25 LoC | Đồng bộ gỡ target `queue-worker` chết không làm fail preflight `[RT#3]` |
| `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt` | Modify | ~35 LoC | Mở rộng `NfcPayloadPolicyTest.kt` |
| `server/contracts/openapi/core-api.yaml` & `bff-api.yaml` | Modify | ~140 LoC | `test_openapi_no_drift.py` + `test_bff_route_mapping.py` |
| `docs/backend-tunnel.md` | Modify | ~35 LoC | Ghi đủ biến `APP_URL`, `TRUST_PROXY=1`, `AI_PROXY_BASE_URL` |

## Tasks & Steps

- [x] Bật `TRUST_PROXY: "1"` trên `frontend`, thêm `APP_URL` cho cả 4 dịch vụ `migrate`/`core-be`/`queue-worker`/`queue-beat` (`[RT#3]`) và `extra_hosts: ["host.docker.internal:host-gateway"]` cho `ai-worker` trong `docker-compose.prod.yml`.
- [x] Cập nhật `render-env.mjs` + `.env.master.example` + `assetlinks.json/route.ts` & `route.test.ts` + `validate_docker_ready.ps1`/`docker-compose.dev.yml`/`sync-env.*`/`check-env.*`: thêm `APP_URL` & `WS_SMOKE_SECRET` vào `compose-prod`, cưỡng chế `APP_URL` & `TRUST_PROXY=1`, chặn `localhost` ở `AI_PROXY_BASE_URL`, giới hạn `EXPO_PUBLIC_*` & `assertMobileOAuthRedirectAllowlist` vào `--target mobile`, đổi package sang `vn.uit.healthos`, gỡ `queue-worker` đồng bộ (`[RT#3, RT#4]`).
- [x] Bổ sung kiểm tra `self.app_url` (HTTPS, non-localhost) trong `_validate_protected_runtime_basics(runtime_env)` của `config.py` (cập nhật `test_auth_bff_token_exchange.py` & `test_production_config_validation.py`), tạo `rate_limit_pwned_check` trong `rate_limit.py`, và forward `visitorIpHeaders` + `429` trên BFF HIBP route (`[RT#3, RT#9]`).
- [x] Cập nhật `NfcPayloadPolicy.validateShareUrl` trong `NfcTagWriter.kt` chặn `rawUserInfo`, loopback, IPv6 riêng, CGNAT, single-label, non-`/e/` và bắt buộc public HTTPS khi `!BuildConfig.DEBUG`, bổ sung test vào `NfcPayloadPolicyTest.kt` (`[RT#9]`).
- [x] Sửa `ws_smoke_ticket.py` (`/ws/smoke-ticket`, `hmac.compare_digest`, secret >= 32 ký tự, `WS_SMOKE_USER_ID` cô lập không phải AI bot) + `ws-corebe-smoke.py` (`client:hello` & `4003 CHAT_FORBIDDEN`), đồng bộ `core-api.yaml` và `bff-api.yaml` (`[RT#4]`).
- [x] Cập nhật `render-env.test.mjs` (`loadProductionEnv()` thêm `APP_URL`, `TRUST_PROXY=1`, `AI_PROXY_BASE_URL`), `check-env-examples.test.mjs` và `docs/backend-tunnel.md`.

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | `APP_URL=http://localhost:3000` ở prod | `validateEnv(..., { requireProdValidation: true })` và `Settings(app_env="production", app_url="http://localhost:3000")` | Cả `render-env.mjs` và Pydantic `Settings` đều báo lỗi rõ ràng | `render-env.test.mjs`, `test_production_config_validation.py` |
| Critical | Ghi thẻ NFC với URL localhost / HTTP ở release | `NfcPayloadPolicy.validateShareUrl("http://localhost:3000/e/abc", ..., requirePublicHttps=true)` và `"http://healthos.io.vn/e/abc"` | Trả `NfcValidationResult.Invalid(INVALID_URL)` | `app/src/test/.../NfcPayloadPolicyTest.kt` |
| High | `TRUST_PROXY=0` ở prod & HIBP flood | `render-env.mjs --target prod` với `TRUST_PROXY=0`; gọi lặp `/v1/auth/check-password-breach/range/ABCDE` | `render-env` báo lỗi yêu cầu `TRUST_PROXY=1`; Core trả `429` sau ngưỡng | `render-env.test.mjs`, `test_phase01_hardening.py` |
| High | `render-env.mjs --target prod` không có khóa Expo | Chạy với file `.env.master` bản native Android (trống `EXPO_PUBLIC_*`, đặt `AI_PROXY_BASE_URL=http://host.docker.internal:20128/v1`) | Render thoát `0`, `ANDROID_APP_LINK_PACKAGE_NAME=vn.uit.healthos`, từ chối `localhost` ở `AI_PROXY_BASE_URL` | `render-env.test.mjs` |
| Medium | `GET /v1/ws/smoke-ticket` `[RT#4]` | Gọi sai secret, secret < 32 ký tự, chưa đặt `WS_SMOKE_USER_ID`, vs đúng secret + `WS_SMOKE_USER_ID` cô lập | Trả `403` khi sai secret / secret yếu / thiếu `WS_SMOKE_USER_ID`; trả `200` với `sub == WS_SMOKE_USER_ID` cô lập (không phải AI bot); `ws-corebe-smoke.py` gửi `client:hello` và nhận `4003 CHAT_FORBIDDEN` | `server/backend/tests/ws/test_ws_smoke_ticket.py` |

## Dependency Map (--deep)

- **Upstream**: Phase 1 (cung cấp danh sách route BFF `/file` mới để cập nhật `bff-api.yaml`).
- **Downstream**:
  - Phase 4 dùng `NfcPayloadPolicy.validateShareUrl` mới (kết hợp xử lý lỗi non-NDEF và dialog lock trong `U22`).
  - Phase 7 xác minh `core-api.yaml` và tài liệu tunnel trong `C4`.

## Verification

- `node --test server/infra/scripts/render-env.test.mjs server/infra/scripts/check-env-examples.test.mjs` → 100% xanh.
- `pytest server/backend/tests/startup/test_production_config_validation.py server/backend/tests/api/v1/test_auth_bff_token_exchange.py server/backend/tests/contracts/test_openapi_no_drift.py server/backend/tests/ws/test_ws_smoke_ticket.py` → 100% xanh.
- `npx vitest run src/app/.well-known/assetlinks.json/route.test.ts` (từ `server/frontend`) → 100% xanh.
- `.\gradlew.bat :app:testDebugUnitTest --tests "vn.uit.healthos.feature.safety.card.NfcPayloadPolicyTest"` → 100% xanh.

## Risk & Rollback

- **Rủi ro**: Nếu môi trường phát triển cục bộ của thành viên nhóm đang dùng `NfcPayloadPolicyTest` với `http://localhost` thì test cũ sẽ fail nếu không tách cờ `requirePublicHttps`.
- **Giảm thiểu**: Giữ mặc định hàm `validateShareUrl(..., requirePublicHttps: Boolean = !BuildConfig.DEBUG)` và viết test tách biệt rõ nhánh debug vs release, đồng thời luôn từ chối `localhost`/`127.0.0.1`/`10.0.2.2` vì thẻ NFC vật lý không thể truy cập loopback.
- **Rollback**: Revert thay đổi `render-env.mjs` và `docker-compose.prod.yml` theo commit độc lập của Phase 2.
