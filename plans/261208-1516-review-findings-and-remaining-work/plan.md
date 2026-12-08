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
| 1 | [PR #2 review fixes](./phase-01-pr2-review-fixes.md) | app + backend | Pending |
| 2 | [SOS email abuse limits](./phase-02-sos-email-abuse-limits.md) | backend | Pending |
| 3 | [Presence, lookup and friends privacy](./phase-03-presence-lookup-friends-privacy.md) | backend | Pending |
| 4 | [Cross-user authorization tests](./phase-04-cross-user-authz-tests.md) | backend tests | Pending |
| 5 | [Infra image pinning](./phase-05-infra-image-pinning.md) | infra | Pending |
| 6 | [App data at rest and lock-screen privacy](./phase-06-app-data-privacy.md) | app | Pending |
| 7 | [Safety opt-ins](./phase-07-safety-opt-ins.md) | app | Pending |
| 8 | [Missing unit tests from the audit](./phase-08-missing-unit-tests.md) | app tests | Pending |
| 9 | [AI doctor: hold-to-talk and image attachments](./phase-09-ai-doctor-voice-and-images.md) | app + backend | Pending |
| 10 | [Motion: heart-rate shared bounds and SDF neck](./phase-10-motion-heart-rate-and-sdf-neck.md) | app | Pending |
| 11 | [Docs, plan status and PR](./phase-11-docs-and-pr.md) | docs | Pending |

Phases 2-5 (backend) and 6-8 (app) and 9-10 (app features) touch disjoint files and can run in parallel. Phase 9's backend half owns `ai_chat_*` services only; Phase 3 owns `services/chat.py`. Phase 11 runs last.

## Success criteria

- [ ] Every finding in both PR #2 comments is fixed or recorded here as out of scope with a reason.
- [ ] `./gradlew assembleDebug testDebugUnitTest lintDebug` passes on the branch.
- [ ] `pytest` for every touched backend module passes, and `tests/api/v1/test_authz_cross_user.py` runs instead of skipping.
- [ ] New behaviour has a unit or API test in the same commit.
- [ ] PR opened by siinn1706 against `feat/liquid-glass-ui`; siinn1706 owns the work and the follow-up on-device checks.

## Out of scope

- Emergency-contact email confirmation (double opt-in). Phase 2 caps volume instead; confirmation needs a public confirm page and app UI and is too large for the 12-10 freeze. Recorded as follow-up.
- Friend blocking. Phase 3 adds a re-send cooldown only.
- On-device checks (tunnel, live SOS, PPG oximeter, TalkBack pass): need hardware, accounts or people; left to the team.
