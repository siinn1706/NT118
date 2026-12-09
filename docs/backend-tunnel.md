# Backend and tunnel for HealthOS Mobile

The app talks to the HealthOS Core API (FastAPI) running on a laptop, exposed to the phone through a named Cloudflare tunnel. The tunnel needs two public hostnames:

| Hostname (example) | Local target | Why |
|---|---|---|
| `api.<your-domain>` | `http://localhost:8000` (Core API) | Every app request, including the chat SSE stream |
| `app.<your-domain>` | `http://localhost:3000` (Next.js frontend) | The emergency card QR opens `<app>/e/{token}` |

A free `trycloudflare.com` quick tunnel changes its URL on every start, so use a named tunnel for anything you will rebuild the APK against.

Current state: the named tunnel `healthos-demo` has not been created yet (no `cloudflared` login or `config.yml` on the laptop), and the app still reaches a local backend over the USB route described under Fallbacks. Steps 2 to 4 below and the pre-demo checklist are all still to do, and they need the team's Cloudflare account and domain.

## 1. Start HealthOS

The backend lives in `server/` of this repository (see `server/README.md` for first-time setup). From `server/`:

```powershell
docker compose --env-file infra/docker/.env.dev -f infra/docker/docker-compose.dev.yml up -d
```

Set these values in `server/infra/env/.env.master` (never committed). It is the single source of truth: `backend/.env` and the other generated env files are overwritten by the renderer, so do not edit them by hand. After editing, re-render with `.\infra\scripts\sync-env.ps1 -Target all` (or `node infra/scripts/render-env.mjs --target all`) and restart the stack.

- `APP_URL=https://app.<your-domain>`, used to build the emergency share link. It currently points at localhost, so the emergency QR link will not open on another phone until this is changed.
- `TRUSTED_PROXY_CIDRS` is not one of these: the renderer does not copy it from `.env.master`, and the backend default (`127.0.0.1/32,::1/128,172.16.0.0/12,192.168.65.0/24`) already covers the dev Compose network, so leave it unset. It lists the peer CIDRs from which Core accepts `CF-Connecting-IP` and the right-most `X-Forwarded-For` entry. In dev Compose, `core-be` (`127.0.0.1:8000`) and `frontend` (`127.0.0.1:3000`) publish on loopback only so LAN clients cannot share the Docker gateway with `cloudflared` and spoof `CF-Connecting-IP`; the tunnel (`cloudflared`) must forward `CF-Connecting-IP` and the BFF always sets both `CF-Connecting-IP` and `X-Forwarded-For` so each visitor gets their own rate-limit bucket.
- `SMTP_HOST`, `SMTP_USER`, `SMTP_PASSWORD`, used by the SOS email. The endpoint `POST /v1/emergency/sos` already exists in the backend; `SMTP_USER` and `SMTP_PASSWORD` are still empty, so no SOS email is delivered until they are filled.
- `AI_PROXY_API_KEY`, used by the AI worker's language model proxy for the AI doctor chat. It is still empty, so the AI doctor cannot answer for real until it is filled. Meal photo analysis runs on a model inside the AI worker and does not use this key.

Warm the AI worker once before a demo by analysing one meal photo.

## 2. Create the named tunnel (once)

```powershell
cloudflared tunnel login
```

```powershell
cloudflared tunnel create healthos-demo
```

```powershell
cloudflared tunnel route dns healthos-demo api.<your-domain>
```

```powershell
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

## 3. Run the tunnel

```powershell
cloudflared tunnel run healthos-demo
```

Check both hostnames from the phone's browser: `https://api.<your-domain>/v1/health` returns `{"status":"ok"}`.

## 4. Point the app at it

Copy `local.properties.example` to `local.properties` (already git-ignored) and set:

```properties
HEALTHOS_BASE_URL=https://api.<your-domain>/
```

Rebuild and install. In a debug build, open **Tôi → Design gallery → Ping backend** to confirm the round trip.

> **Auth note:** Completing password reset via `POST /v1/auth/reset-password` requires the single-use `reset_token` returned by `POST /v1/auth/verify-otp` (`purpose=reset_password`). Accounts with TOTP enabled receive an `mfa_required` challenge and finish the reset via `POST /v1/auth/login/mfa`.

## Fallbacks

- Emulator without a tunnel: leave `HEALTHOS_BASE_URL` unset; the default `http://10.0.2.2:8000/` reaches the laptop's localhost. Debug builds allow cleartext HTTP for this.
- Phone on USB without a tunnel: forward the port with `adb reverse tcp:8000 tcp:8000` and set `HEALTHOS_BASE_URL=http://127.0.0.1:8000/` (debug builds only).
- Venue network blocks the tunnel: run the laptop on the phone's hotspot. (Core and the frontend bind `127.0.0.1` only, so direct Wi-Fi LAN connections to port `8000` are intentionally disabled; use `cloudflared` or USB `adb reverse` instead.)

## Pre-Demo Verification Checklist (15 min before presentation)

- [ ] **Start Docker stack:** from `server/`, `docker compose --env-file infra/docker/.env.dev -f infra/docker/docker-compose.dev.yml up -d` and verify Postgres, Redis, Core API, AI Worker, and Next.js frontend are healthy.
- [ ] **Warm the AI worker:** run one test meal photo through `POST /v1/meals/analyze-photo` so the vision model is already loaded in memory (< 15 s turnaround during demo).
- [ ] **Verify SMTP:** confirm `SMTP_HOST`, `SMTP_USER`, `SMTP_PASSWORD` are filled in `server/infra/env/.env.master` (never committed) and rendered into the generated env files, and that `POST /v1/emergency/sos` delivers an email to the test contact inbox.
- [ ] **Start named tunnel:** `cloudflared tunnel run healthos-demo`.
- [ ] **Health-check both hostnames from the Pixel 8:**
  - `https://api.<your-domain>/v1/health` returns `{"status":"ok"}`.
  - `https://app.<your-domain>/e/<active-token>` loads the public Emergency Health Card.
- [ ] **Fallback ready:** phone hotspot tested with laptop; pre-recorded clips of Meals Snap, AI Doctor streaming, Fall SOS, and Camera PPG ready on disk. None of these clips has been recorded yet.
