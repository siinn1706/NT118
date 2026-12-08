---
phase: 11
title: "Docs, plan status and PR"
status: in-progress
priority: P2
effort: "1h"
dependencies: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
---

# Phase 11: Docs, plan status and PR

> Status note: steps 1 and 2 are done (owning plans, demo script, README release note, env examples). Steps 3 and 4 (full check, push and PR) remain.

## Goal
Record what changed where people will look, then open the PR.

## Files to Modify
- `plans/261123-0407-healthos-mobile-android/plan.md` (open decisions resolved; missing-test notes removed)
- `plans/261123-0407-healthos-mobile-android/phase-05-ai-doctor-chat.md`, `phase-06-medications-alarms.md`, `phase-07-safety-net.md`
- `plans/261125-1527-liquid-glass-motion/plan.md` (SDF neck, heart-rate bounds)
- `docs/demo-script.md` (hold-to-talk, image in chat, card lock-screen switch)
- This plan's phase statuses.

## Tasks & Steps
1. Update the owning plan rows and phase notes.
2. Update the demo script.
3. Full check: `./gradlew assembleDebug testDebugUnitTest lintDebug` and backend `pytest` for touched modules.
4. Push and open the PR against `feat/liquid-glass-ui` with a summary per phase and the on-device checks left.

## Verification
- `ak plan validate plans/261208-1516-review-findings-and-remaining-work`
