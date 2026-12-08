---
title: "Review findings and remaining work"
description: "Fix the security and correctness findings from the PR #2 review, close the agent-doable gaps from the 2026-12-08 completion audit, and build the four owner-approved open items."
status: in-progress
priority: P1
effort: "3d"
tags: [security, privacy, backend, android, tests, motion]
created: 2026-12-08
---

# Review findings and remaining work

## Overview

Three inputs feed this plan:

1. The security review posted on PR #2 (two comments, 2026-12-08): 5 medium and 6 low backend findings in commits after the NT208 import, and 4 medium and 3 low findings in the Android app.
2. The PR #2 diff review: SOS double-fire through TalkBack, lost 100 g outbox meals, tone throttle bypass, partial log redaction, MinIO fork pinned by tag.
3. [Completion audit](../reports/completion-audit-261208-2005-nt118-remaining-work.md), "Agent làm được" section. Most plan-status rows were already fixed in `d163854`; what is left is three missing unit tests and the four open owner decisions.

Owner decisions taken on 2026-12-08 (siinn1706): build all four open items (hold-to-talk mic, vision model for chat images, heart-rate shared bounds, SDF neck), and switch three defaults to opt-in (leaderboard steps, emergency card on the lock screen, QR minting with an incomplete profile now warns first).

Branch `fix/review-findings-and-remaining-work`, stacked on `feat/liquid-glass-ui` (PR #2). Each logical change is its own conventional commit with its test.

## Phases

| # | Phase | Area | Status |
|---|-------|------|--------|
| 1 | [PR #2 review fixes](./phase-01-pr2-review-fixes.md) | app + backend | Completed |
| 2 | [SOS email abuse limits](./phase-02-sos-email-abuse-limits.md) | backend | Completed |
| 3 | [Presence, lookup and friends privacy](./phase-03-presence-lookup-friends-privacy.md) | backend | Completed (two-device presence check pending) |
| 4 | [Cross-user authorization tests](./phase-04-cross-user-authz-tests.md) | backend tests | Completed |
| 5 | [Infra image pinning](./phase-05-infra-image-pinning.md) | infra | Completed (Docker runtime check pending) |
| 6 | [App data at rest and lock-screen privacy](./phase-06-app-data-privacy.md) | app | Completed (on-device checks pending) |
| 7 | [Safety opt-ins](./phase-07-safety-opt-ins.md) | app | Completed (on-device checks pending) |
| 8 | [Missing unit tests from the audit](./phase-08-missing-unit-tests.md) | app tests | Completed (landed upstream in `0abffe0` and `db91bdf`) |
| 9 | [AI doctor: hold-to-talk and image attachments](./phase-09-ai-doctor-voice-and-images.md) | app + backend | Completed (on-device checks pending) |
| 10 | [Motion: heart-rate shared bounds and SDF neck](./phase-10-motion-heart-rate-and-sdf-neck.md) | app | Completed (device video pending) |
| 11 | [Docs, plan status and PR](./phase-11-docs-and-pr.md) | docs | In progress (full check, push and PR remain) |

Phases 2-5 (backend) and 6-8 (app) and 9-10 (app features) touch disjoint files and can run in parallel. Phase 9's backend half owns `ai_chat_*` services only; Phase 3 owns `services/chat.py`. Phase 11 runs last.

## Success criteria

- [ ] Every finding in both PR #2 comments is fixed or recorded here as out of scope with a reason.
- [ ] `./gradlew assembleDebug testDebugUnitTest lintDebug` passes on the branch.
- [ ] `pytest` for every touched backend module passes, and `tests/api/v1/test_authz_cross_user.py` runs instead of skipping.
- [ ] New behaviour has a unit or API test in the same commit.
- [ ] PR opened by siinn1706 against `feat/liquid-glass-ui`; siinn1706 owns the work and the follow-up on-device checks.

## Follow-ups and owner checks

On the device (owner):
- App data and lock screen: device-to-device transfer leaves app data behind; dose notifications show only the generic text on the lock screen and under app lock.
- Safety: the emergency card tile and widget on a locked phone, with "Hiện thẻ trên màn hình khoá" on (card shows) and off (unlock first); the incomplete-profile QR dialog; a live SOS with SMTP configured, and the "Chưa khả dụng" email status without it.
- Chat presence: the WebSocket presence fix needs a two-device check (friends see each other online; a stranger in a chat that is not fully accepted does not).
- AI doctor: hold-to-talk on a real recognizer (quick tap, silence, drag-away cancel, TalkBack toggle); a photo answered by the vision model with `AI_PROXY_API_KEY` set; the text-only reply with `AI_VISION_ENABLED=false`.
- Motion: video of the SDF neck on the SOS platter and the + menu, and of the PPG screen growing from the Home heart-rate tile.

Infra and backend:
- Docker runtime check of the digest-pinned `pgsty/minio` image: `curl` and `mc` present, and `minio` / `minio-init` start (the Docker daemon was off when the pin landed).
- `AI_VISION_ENABLED`, `SOS_DAILY_ALERT_CAP` and `SOS_GLOBAL_HOURLY_ALERT_CAP` are not copied from `.env.master` by `infra/scripts/render-env.mjs`, so they must be added to `backend/.env` by hand after each render (marked "not rendered" in `server/infra/env/backend.env.example`).
- Cross-user authorization: 58 matrix rows still have no seeder (admin, chat REST, OAuth links, exports, visit briefs); see the phase 4 note.
- Backend test suite: 32 failed, 8 errors, same set as before this branch (to be confirmed by the verification run).
- Emergency-contact email confirmation (double opt-in) stays out of scope, see below.

Release note: users with no preferences row are now hidden on the steps leaderboard by default. New accounts start at `off`; existing preference rows keep their choice.

## Out of scope

- Emergency-contact email confirmation (double opt-in). Phase 2 caps volume instead; confirmation needs a public confirm page and app UI and is too large for the 12-10 freeze. Recorded as follow-up.
- Friend blocking. Phase 3 adds a re-send cooldown only.
- On-device checks (tunnel, live SOS, PPG oximeter, TalkBack pass): need hardware, accounts or people; left to the team.
