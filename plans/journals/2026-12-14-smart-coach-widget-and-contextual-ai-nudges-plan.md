---
title: Smart Coach widget and contextual AI nudges plan
date: 2026-12-14
summary: "Planned a Smart Coach widget, Home card and push nudges driven by on-device moment rules with LLM-written copy"
---

# Smart Coach widget and contextual AI nudges plan

## What happened
Planned contextual AI suggestions on top of the 7 existing Glance widgets. Plan: plans/261214-0222-smart-coach-widgets (8 phases).

## Decision
- On-device rules pick the moment (bedtime, pre-event fuel, heat, hydration gap, meal windows, move, morning, recap); the LLM only writes the copy via a new POST /v1/coach/nudge with cache, throttle, unsafe-text filter and rule fallback.
- Calendar titles never leave the device; only event kind, minutes until start and duration are sent.
- Surfaces: new Smart Coach widget, Home Coach card, rate-limited push nudges, one-line hints in Steps/Hydration/Vital Score.
- Bedtime and wake time become Settings and double as notification quiet hours.

## Next steps
Implement with /ak-cook, starting with phases 1 and 2 in parallel.

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
