---
phase: 5
title: "Infra image pinning"
status: completed
priority: P2
effort: "30m"
dependencies: []
---

# Phase 5: Infra image pinning

> Status note: `completed` covers the compose files only (digest pinned, both files parse). Still open: step 3's runtime check (`docker run --rm --entrypoint sh <image> -c 'command -v curl mc'`) and a `minio` / `minio-init` start need the Docker daemon, which was off on the build host; `curl` and `mc` were confirmed only by inspecting the image manifest and layers.

## Goal
Pin the `pgsty/minio` fork by digest so a re-pushed tag cannot change what runs next to the MinIO root credentials and the `medical-docs` bucket.

## Files to Modify
- `server/infra/docker/docker-compose.dev.yml` (lines 43, 59)
- `server/infra/docker/docker-compose.prod.yml` (lines 32, 48)

## Tasks & Steps
1. `docker buildx imagetools inspect pgsty/minio:RELEASE.2026-08-04T00-00-00Z` to read the multi-arch index digest.
2. Use `image: pgsty/minio:RELEASE.2026-08-04T00-00-00Z@sha256:<index digest>` in all four places; add a comment saying why the fork is used.
3. Check the image has `curl` (healthcheck) and `mc` or `/bin/sh` (`minio-init`) with `docker run --rm --entrypoint sh <image> -c 'command -v curl mc'`.

## Verification
- `docker compose -f server/infra/docker/docker-compose.dev.yml config` parses.
