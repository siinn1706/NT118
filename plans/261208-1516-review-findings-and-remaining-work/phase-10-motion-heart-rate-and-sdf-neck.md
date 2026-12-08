---
phase: 10
title: "Motion: heart-rate shared bounds and SDF neck"
status: completed
priority: P3
effort: "3h"
dependencies: [1]
---

# Phase 10: Motion: heart-rate shared bounds and SDF neck

## Goal
Finish the two liquid-glass items left as owner decisions in `plans/261125-1527-liquid-glass-motion/plan.md` (lines 190, 206).

## Files to Create / Modify
- `app/src/main/java/vn/uit/healthos/feature/home/HomeScreen.kt` (heart-rate tile)
- `app/src/main/java/vn/uit/healthos/feature/ppg/PpgGraph.kt` (destination)
- `app/src/main/java/vn/uit/healthos/core/designsystem/motion/SdfUnionShader.kt`, `GlassMorphController.kt`, `OriginMorph.kt`, `GlassMorphPopover.kt`
- Tests: `SharedBoundsOriginTest.kt`, `LiveUnionShapeTest.kt`

## Tasks & Steps
1. Heart-rate tile: wrap it in `SharedBoundsSource` with its own key, register the PPG destination as a `SharedBoundsScreen`, same as the steps tile. Test the key mapping.
2. SDF neck: during the morph, union the trigger rect and the platter rect with a smooth-min radius that shrinks to 0 as progress → 1 (API 33+ shader path); the API < 33 fallback keeps the current crossfade. Pure function for the neck radius over progress, unit-tested.
3. Respect reduced motion: no neck when animations are off.

## Commits
One per step (3).

## Verification
- `./gradlew testDebugUnitTest --tests '*SharedBounds*' --tests '*LiveUnionShape*'`
- On device (owner): video of the SOS platter and the + menu.
