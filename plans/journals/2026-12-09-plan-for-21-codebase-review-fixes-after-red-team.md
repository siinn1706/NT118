---
title: Plan for 21 codebase review fixes after red team
date: 2026-12-09
summary: "Seven-phase parallel plan for all 21 review findings; red team corrected SOS, attachment and client-IP fixes"
---

# Plan for 21 codebase review fixes after red team

## What happened
The plan in `plans/261209-0236-codebase-review-fixes/` covers all 21 findings from the 2026-12-09 ultra codebase review. It has seven parallel phases: app SOS, app auth/meds, backend auth/IP, backend SOS/chat, web, app images, and verification/PR.

A red-team gate with four reviewers raised 38 findings, which deduplicated to 15. Several of the first-draft fixes would not have met their own success criteria:
- Sign-out during an SOS still wiped the cached contacts, so zero SMS went out.
- Recording QUEUED before `sendMultipartTextMessage` opened a window where an SMS could be lost.
- Storing `delivery="sent"` broke `SosAlertResult` validation, so SOS replays returned 500.
- A relative attachment URL failed the `^https?://` pattern on `AttachmentDTO`.
- Trusting `172.16.0.0/12` let LAN clients forge `CF-Connecting-IP`, because Core was published on `0.0.0.0:8000`.

## Decision
- Ports 8000 and 3000 are published on loopback only; phones reach the stack through the tunnel.
- Unfriending is enforced by a friendship check on direct chats; the acceptance flags are left alone.
- #4 is fixed in the app only; contract C5 was dropped.
- #5 is fixed on the server only.
- Stale-dispatch window is 10 min; refresh-token grace window is 30 s, and a replay inside it issues a sibling token.
- Out of scope, recorded as follow-ups: OAuth sign-in skips TOTP, and web `LoginForm` cannot complete MFA.

## Next steps
- The owner reviews the plan, then runs `/ak-cook` on it.
- Freeze is 2026-12-10. If time runs short, Phase 1 lands first.

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
