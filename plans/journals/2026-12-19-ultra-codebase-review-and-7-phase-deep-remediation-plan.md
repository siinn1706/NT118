---
title: Ultra codebase review and 7-phase deep remediation plan
date: 2026-12-19
summary: Validated 28 ultra review findings (15 single-candidate) plus 4 Pixel 8 polish items and authored Red-Team-hardened 7-phase deep plan
---

# Ultra codebase review and 7-phase deep remediation plan

## What happened

- Completed `/ak-code-review codebase --ultra` across the HealthOS monorepo (`feat/healthos-hardening-and-mobile-upgrades`, HEAD `ddd894f`, preserving all 21 pre-existing uncommitted icon/theme files).
- Stage 1 spec compliance passed against `plans/261217-1106-healthos-hardening-and-upgrades/plan.md` with zero dangling `ic_launcher_foreground` references.
- Stage 2 ran 5 parallel read-only `code-reviewer` candidates (same-tier best-of-5) producing 59 raw findings, verified on disk by a read-only `kongming-verifier` subagent into a deduplicated union of 28 verified findings (`2 Critical, 10 High, 12 Medium, 4 Low`; receipt `ultra: union=28/59 single_candidate_only=15`; 5 contradicted sub-claims pruned), plus 4 extra physical Pixel 8 polish items (`C1..C4`). Saved to `plans/reports/261220-0105-code-review-codebase-ultra.md`.
- Authored a 7-phase `/ak-plan --deep` remediation plan (`plans/261219-1806-post-ultra-review-remediation/plan.md` + `phase-01..07-*.md`, 60 tasks total) covering all `U1..U28` and `C1..C4`.
- Ran a 4-persona adversarial Red-Team pass (Security Adversary / Fact Checker, Failure Mode Analyst / Flow Tracer, Assumption Destroyer / Scope Auditor, Scope & Complexity Critic / Contract Verifier) that caught 15 concrete spec/code/contract discrepancies (`8 Critical, 6 High, 1 Medium`; saved to `plans/reports/261220-0120-red-team-post-ultra-review-remediation.md`). All 15 accepted findings (`[RT#1]..[RT#15]`) were applied inline across `plan.md` and `phase-01..07`, followed by a Whole-Plan Consistency Sweep (`0` unresolved contradictions) and `ak plan validate` (`valid: true`).

## Decision

Pre-authorized autonomous recommended decisions locked in `Validation Log`:
1. Android `HealthReportPdfExporter.kt` sends `includeSensitive = true`, while WeasyPrint gates `EmergencyProfile` and `MedicationPlan` in `clinical_header` behind `params.include_sensitive` and uses a deny-all `url_fetcher` (`[RT#1]`).
2. 30-day soft-delete account restoration uses single-use JWT `"typ": "restore_ticket"` issued after MFA, checks `purge_at`, blacklists `jti`, avoids `reset-password` DB rollback after `GETDEL`, and blocks both `rotate_refresh_token` branches with `RefreshTokenError` (`[RT#5]`).
3. SOS `DISPATCHING` allows Back/minimize to `MainActivity`, keeps `ActiveSosDispatchBanner` in `Column` when unlocked and renders a read-only non-PII banner over `AppLockOverlay` when locked, and isolates `SosCountdownActivity`/`EmergencyCardActivity` via `taskAffinity=""` + `FLAG_ACTIVITY_NEW_TASK` (`[RT#11]`).
4. Camera PPG adapts to Pixel 8 visor and bright flash via 3-branch BT.601 thresholds (`1a`/`1b`/`2`), `<= 9` frame / `<= 350 ms` hysteresis with `maxFrameGapMs=750L`, `Camera2CameraControl`-bundled AF/macro lock, circular `PreviewView`, and `measurementStartMs` reset on `NO_FINGER` (`[RT#8]`).
5. Production tunnel enforces `TRUST_PROXY=1` and HTTPS `APP_URL` across `compose-prod` and all 4 backend services, isolates `ws_smoke_ticket` to `WS_SMOKE_USER_ID` (never `ai-bot`) with `>= 32`-char secret, and removes dead `services/queue-worker` across all scripts/compose consumers (`[RT#3, RT#4, RT#9]`).

## Next steps

- User reviews `plans/261219-1806-post-ultra-review-remediation/plan.md` and executes `/ak-cook plans/261219-1806-post-ultra-review-remediation/plan.md` when ready.
- Follow-up outside this plan's scope: wire Web/Android client UI screens to consume the new `403 ACCOUNT_PENDING_DELETION` + `restore_ticket` flow once Phase 3 lands.

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
