# Backend and tunnel for HealthOS Mobile

The app talks to the HealthOS Core API (FastAPI) running on a laptop, exposed to the phone through a named Cloudflare tunnel. The tunnel needs two public hostnames:

| Hostname (example) | Local target | Why |
|---|---|---|
| `api.<your-domain>` | `http://localhost:8000` (Core API) | Every app request, including the chat SSE stream, authenticated media proxy routes, and WebSocket |
| `app.<your-domain>` | `http://localhost:3000` (Next.js frontend) | The emergency card QR opens `<app>/e/{token}` and Web BFF media streams |

A free `trycloudflare.com` quick tunnel changes its URL on every start, so use a named tunnel for anything you will rebuild the APK against.

> **Production Compose mandatory for public tunnels:** Never expose `docker-compose.dev.yml` (`DEBUG=true`, `--reload`, relaxed dev defaults) through a public Cloudflare tunnel. Always run `docker-compose.prod.yml` (`APP_ENV=production`, `DEBUG=false`, `LOG_FORMAT=json`), which publishes `core-be` (`127.0.0.1:8000:8000`) and `frontend` (`127.0.0.1:3000:3000`) on loopback only so `cloudflared` on the host can reach them while LAN clients cannot spoof forwarding headers.

## 1. Configure `server/infra/env/.env.master` (mandatory production checklist)

`server/infra/env/.env.master` (never committed) is the single source of truth. Do **not** hand-edit `backend/.env`, `frontend/.env.local`, `services/*/.env`, or `infra/docker/.env.prod` — the renderer overwrites them.

Before starting the production stack, set every required key in `server/infra/env/.env.master`:

- **Runtime & logging**
  - `APP_ENV=production`, `NODE_ENV=production`, `NEXT_PUBLIC_APP_ENV=prod`, `DEBUG=false`, `DEV_BYPASS_ENABLED=false`
  - `LOG_FORMAT=json` (also enforced explicitly in `docker-compose.prod.yml` on `migrate`, `core-be`, `queue-worker`, and `queue-beat`)
- **Non-default infrastructure credentials**
  - `POSTGRES_PASSWORD=<strong-random-password>` (and matching `DATABASE_URL` with non-localhost host, e.g. `postgresql+asyncpg://healthos:<pass>@postgres:5432/healthos`)
  - `REDIS_PASSWORD=<strong-random-password>` (and matching `REDIS_URL=redis://:<pass>@redis:6379/0`)
  - Non-default MinIO credentials: `MINIO_ROOT_USER=<non-default>`, `MINIO_ROOT_PASSWORD=<strong-random>`, `STORAGE_ACCESS_KEY=<same>`, `STORAGE_SECRET_KEY=<same>` (never `minioadmin`)
- **Cryptographic & internal service secrets**
  - `SECRET_KEY=<random >= 32 chars>`
  - `BFF_SHARED_SECRET=<random >= 32 chars>`
  - `FERNET_KEY=<valid 32-byte urlsafe base64 Fernet key>` (`python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"`)
  - `METRICS_TOKEN=<random >= 16 chars>` (and `METRICS_ALLOW_LOCAL=false` — `/metrics` rejects local bypass in production)
  - `NOTIFICATION_INTERNAL_TOKEN=<random >= 16 chars>` (shared secret required on `X-Internal-Token` by the internal notification service)
- **Public URLs, WebSocket & strict CORS / CSRF origins**
  - `APP_URL=https://app.<your-domain>` (used for emergency QR and NFC links). Core refuses to start in production/staging unless it is a public `https://` URL without credentials and not localhost/loopback; `render-env.mjs --target prod` applies the same check.
  - `NEXTAUTH_URL=https://app.<your-domain>`
  - `NEXTAUTH_SECRET=<random >= 32 chars>`
  - `NEXT_PUBLIC_APP_URL=https://app.<your-domain>`
  - `NEXT_PUBLIC_WS_URL=wss://api.<your-domain>` (**use `NEXT_PUBLIC_WS_URL`** — do **not** rely on deprecated `NEXT_PUBLIC_CORE_WS_URL`, which sunsets `2026-09-01`)
  - `ALLOWED_ORIGINS=["https://app.<your-domain>"]` (strict exact HTTPS origins, no `*` and no `localhost`)
  - `BFF_TRUSTED_ORIGINS=https://app.<your-domain>` (strict comma-separated HTTPS origins)
  - `BFF_CSRF_GUARD_MODE=enforce`
  - `TRUST_PROXY=1` (behind `cloudflared` the frontend trusts `X-Forwarded-For` only when this is `1`; `docker-compose.prod.yml` sets it on `frontend` and `render-env.mjs --target prod` rejects any other value, while the example file ships `TRUST_PROXY=0` for dev)
  - `ANDROID_APP_LINK_PACKAGE_NAME=vn.uit.healthos` (the default) plus `ANDROID_APP_LINK_SHA256_CERT_FINGERPRINTS` of the key that signs the demo APK
- **Email (SOS & OTP) and AI proxy**
  - `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_FROM`, `SMTP_USE_TLS=true` (required for `POST /v1/emergency/sos` and email OTP)
  - `AI_PROXY_API_KEY` (required by `ai-worker` for AI doctor chat and Smart Coach LLM copy; meal photo detection uses baked-in YOLO + CalorieCLIP models)
  - `AI_PROXY_BASE_URL=http://host.docker.internal:20128/v1` when the LLM proxy runs on the Docker host (inside `ai-worker`, `localhost` is the container itself; compose maps `host.docker.internal` to the host gateway). A provider `https://` URL also works; `render-env.mjs --target prod` rejects a localhost value.
  - `AI_ALLOWED_IMAGE_HOSTS` may stay empty: compose defaults it to `minio:9000`, the only host `ai-worker` fetches meal photos from.
- **Optional WebSocket smoke probe**
  - `WS_SMOKE_SECRET=<random >= 32 chars>` and `WS_SMOKE_USER_ID=<UUID of an isolated synthetic user with no conversations or friends, never the AI bot>`. Together they enable `GET /v1/ws/smoke-ticket` (header `X-Smoke-Secret`), which mints a 30-second `ws_ticket` for `bash infra/docker/run-ws-corebe-smoke.sh`. Leave both empty to disable the endpoint (it then answers `403`).
- **Trusted proxy CIDRs**
  - Leave `TRUSTED_PROXY_CIDRS` unset unless your Docker bridge uses a custom subnet: the backend default (`127.0.0.1/32,::1/128,172.16.0.0/12,192.168.65.0/24`) already covers host loopback (`cloudflared`) and Docker Compose bridge networks. Both `core-be` (`127.0.0.1:8000`) and `frontend` (`127.0.0.1:3000`) bind loopback only so LAN clients cannot spoof `CF-Connecting-IP` or `X-Forwarded-For`.

Render and validate all production env files from `server/`:

```powershell
node infra/scripts/render-env.mjs --target prod
node infra/scripts/render-env.mjs --target prod --check
```

`--target prod` automatically enforces full production validation (rejecting empty or placeholder secrets, localhost URLs, wildcard CORS origins, or `DEV_BYPASS_ENABLED=true`) before writing the rendered `.env` files, and `--target prod --check` verifies that every generated file matches `infra/env/.env.master`. *(On Windows, `.\infra\scripts\sync-env.ps1 -Target prod` wraps `render-env.mjs --target prod`; note that secret auto-generation only runs for non-production targets — production secrets must be set explicitly in `.env.master`.)* Valid targets are `backend`, `frontend`, `ai-worker`, `notification`, `compose-dev`, `compose-prod`, `mobile` and the aliases `dev`, `prod`, `workers`, `all`. The old `queue-worker` render target no longer exists: the Celery `queue-worker` / `queue-beat` containers read the rendered backend env.

## 2. Start the production stack & seed Postgres

From `server/`:

```powershell
docker compose --env-file infra/docker/.env.prod -f infra/docker/docker-compose.prod.yml up -d --build
```

The `migrate` one-shot container runs `python -m alembic upgrade head` automatically before `core-be` starts, and `minio-init` provisions the `meals` and `medical-docs` buckets.

### Seed the production Postgres database

Because `docker-compose.prod.yml` uses its own `postgres_data` volume (separate from dev), seed the initial admin account and roles once after the stack is healthy:

```powershell
docker compose --env-file infra/docker/.env.prod -f infra/docker/docker-compose.prod.yml exec `
  -e SEED_ADMIN_EMAIL=admin@<your-domain> `
  -e SEED_ADMIN_PASSWORD='<strong-admin-password>' `
  core-be python seed_admin.py
```

Optional demo vitals/meals seed (only for a private demo laptop — `seed_health_data.py` intentionally refuses `APP_ENV=production` to protect real deployments):

```powershell
docker compose --env-file infra/docker/.env.prod -f infra/docker/docker-compose.prod.yml exec `
  -e APP_ENV=development `
  -e NODE_ENV=development `
  core-be python seed_health_data.py --email admin@<your-domain> --days 30
```

Warm the AI worker once before a demo by analysing one meal photo so the YOLO / CalorieCLIP models stay resident in memory.

## 3. Create the named tunnel (once)

```powershell
cloudflared tunnel login
cloudflared tunnel create healthos-demo
cloudflared tunnel route dns healthos-demo api.<your-domain>
cloudflared tunnel route dns healthos-demo app.<your-domain>
```

Create `%USERPROFILE%\.cloudflared\config.yml`:

```yaml
tunnel: healthos-demo
credentials-file: C:\Users\<you>\.cloudflared\<tunnel-id>.json
ingress:
  - hostname: api.<your-domain>
    service: http://localhost:8000
  - hostname: app.<your-domain>
    service: http://localhost:3000
  - service: http_status:404
```

## 4. Run the tunnel

```powershell
cloudflared tunnel run healthos-demo
```

On the demo machine, double-clicking `server\start_PROD.bat` does sections 2 and 4 in one step: it starts Docker Desktop if needed, the 9router LLM proxy, the already built production stack and the tunnel from `config.yml`, prints whether both public hostnames answer, and restarts the tunnel if it stops. Keep its window open. `server\start_PROD.bat -Build` rebuilds the images first (use it after pulling new code) and `-CheckOnly` only checks. Only the Core API and the web app are public; Postgres, Redis, MinIO, the workers and the LLM proxy have no public hostname.

Check both hostnames from the phone's browser: `https://api.<your-domain>/health` returns `{"status":"ok"}`.

## 5. Point the Android app at it

Copy `local.properties.example` to `local.properties` (already git-ignored) and set:

```properties
HEALTHOS_BASE_URL=https://api.<your-domain>/
```

Rebuild and install. In a debug build, open **Tôi → Design gallery → Ping backend** to confirm the round trip.

> **Realtime (WebSocket) note:** the app fetches a short-lived ticket from `GET /v1/auth/ws-ticket` and sends it as the first frame on `wss://api.<your-domain>/ws`. Every ticket carries a `jti` that Core checks against the Redis revocation list. If Redis is down or too slow, Core **fails closed**: it sends `AUTH_UNAVAILABLE` and closes with code `1013`, and the app retries after its longest back-off instead of connecting unauthenticated. A chat that never goes live while REST still works therefore points at Redis, not at the tunnel. Once connected, `client:hello` and heartbeat `pong` frames are answered without touching Postgres.

> **Auth note:** Completing password reset via `POST /v1/auth/reset-password` requires the single-use `reset_token` returned by `POST /v1/auth/verify-otp` (`purpose=reset_password`). Accounts with TOTP enabled receive an `mfa_required` challenge and finish the reset via `POST /v1/auth/login/mfa`.

## Fallbacks

- **Emulator without a tunnel (local dev only):** leave `HEALTHOS_BASE_URL` unset; the default `http://10.0.2.2:8000/` reaches the laptop's localhost. Debug builds allow cleartext HTTP for this.
- **Phone on USB without a tunnel (local dev only):** forward the port with `adb reverse tcp:8000 tcp:8000` and set `HEALTHOS_BASE_URL=http://127.0.0.1:8000/` (debug builds only).
- **Venue network blocks the tunnel:** run the laptop on the phone's hotspot. (Core and the frontend bind `127.0.0.1` only, so direct Wi-Fi LAN connections to port `8000` are intentionally disabled; use `cloudflared` or USB `adb reverse` instead.)

## Pre-Demo Verification Checklist (15 min before presentation)

- [ ] **Render & validate prod env:** from `server/`, both `node infra/scripts/render-env.mjs --target prod` (which automatically enforces production validation) and `node infra/scripts/render-env.mjs --target prod --check` (verifying generated files match `.env.master`) exit `0` with non-default secrets, `APP_ENV=production`, `DEBUG=false`, `LOG_FORMAT=json`, `NEXT_PUBLIC_WS_URL=wss://api.<your-domain>`, and strict `ALLOWED_ORIGINS` / `BFF_TRUSTED_ORIGINS`.
- [ ] **Start production Docker stack:** from `server/`, `docker compose --env-file infra/docker/.env.prod -f infra/docker/docker-compose.prod.yml up -d --build` and verify `postgres`, `redis`, `minio`, `core-be`, `queue-worker`, `queue-beat`, `ai-worker`, `notification`, and `frontend` are healthy.
- [ ] **Seed Postgres (first run):** confirm `seed_admin.py` created the demo/admin account and sample data is visible on the phone.
- [ ] **Verify realtime:** `redis` is healthy, then open **Bác sĩ AI** or a friend chat on the Pixel 8 and confirm live messages arrive (a `1013` / `AUTH_UNAVAILABLE` close means Core cannot reach Redis). If `WS_SMOKE_SECRET` / `WS_SMOKE_USER_ID` are set, `bash infra/docker/run-ws-corebe-smoke.sh` from `server/` must pass.
- [ ] **Verify `/metrics` is closed:** `curl -i https://api.<your-domain>/metrics` returns `404` without `X-Metrics-Token`.
- [ ] **Warm the AI worker:** run one test meal photo through `POST /v1/meals/analyze-photo` so the vision model is already loaded in memory (< 15 s turnaround during demo).
- [ ] **Verify SMTP:** confirm `SMTP_HOST`, `SMTP_USER`, `SMTP_PASSWORD` are set in `server/infra/env/.env.master`, re-rendered, and `POST /v1/emergency/sos` delivers an email to the test contact inbox.
- [ ] **Start named tunnel:** `cloudflared tunnel run healthos-demo`, or `server\start_PROD.bat` for the stack and the tunnel together.
- [ ] **Health-check both hostnames from the Pixel 8:**
  - `https://api.<your-domain>/health` returns `{"status":"ok"}`.
  - `https://app.<your-domain>/e/<active-token>` loads the public Emergency Health Card.
- [ ] **Fallback ready:** phone hotspot tested with laptop; pre-recorded clips of Meals Snap, AI Doctor streaming, Fall SOS, and Camera PPG ready on disk.
