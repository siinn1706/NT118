---
phase: 3
title: "Presence, lookup and friends privacy"
status: completed
priority: P1
effort: "4h"
dependencies: []
---

# Phase 3: Presence, lookup and friends privacy

> Status note: the server part is complete, and the app now follows the server's `off` default (`LeaderboardVisibility.Default` in `feature/profile/PreferenceSync.kt`, which the store fallback, `ProfileViewModel.kt` and the `LeaderboardApi.kt` DTO all read). Friend search needs no app change: queries under 3 characters now return 200 with an empty list. A review follow-up also stopped the chat WebSocket from broadcasting a user's online status to conversation members who may not see it (`app/ws/presence.py`, `tests/ws/test_presence_broadcast.py`). Still open: a two-device check of presence between friends and strangers.

## Goal
Close the presence bypass and the user-enumeration paths, add a friend-request cooldown, and make leaderboard steps opt-in.

## Files to Create / Modify
- Modify: `server/backend/app/services/chat.py` (`_build_conversation_dto` presence, user lookup)
- Modify: `server/backend/app/api/v1/endpoints/conversations.py`, `server/backend/app/api/v1/chat_rest.py`, `server/backend/app/api/v1/endpoints/friends.py`
- Modify: `server/backend/app/services/friends.py`, `server/backend/app/services/leaderboard.py`
- Modify: `server/backend/app/core/rate_limit.py` (new dependencies)
- Create: `server/backend/alembic/versions/052_leaderboard_visibility_opt_in.py`
- Tests: `tests/api/v1/test_friends_endpoints.py`, `tests/services/test_chat_user_lookup.py`, new `tests/api/v1/test_conversation_presence.py`, leaderboard tests

## Tasks & Steps
1. Presence: `_build_conversation_dto` returns a member's `is_online` only when the viewer and that member are accepted friends, or every member of the conversation has accepted membership. Test: stranger opens a DM with B, polls `GET /conversations/{id}`, sees `is_online = null/false`.
2. Rate limit the exact-email lookup on both routes (`conversations.py` and `chat_rest.py`) per user, e.g. 30/min.
3. `/friends/search`: require at least 3 characters for prefix match and rate limit per user.
4. Friend request cooldown: after a decline, the sender cannot re-send to the same user for 7 days (409 with a clear code).
5. Leaderboard: migration 052 changes the server default of `leaderboard_visibility` to `off` for new rows (existing users keep their choice); service default follows. Update the preference API docs and the app's default if it hard-codes one.

## Commits
One per step (5), plus OpenAPI updates in the same commits.

## Verification
- `pytest tests/api/v1/test_friends_endpoints.py tests/services/test_chat_user_lookup.py tests/api/v1/test_conversation_presence.py tests/services/test_friends_realtime.py`
- `alembic upgrade head` against the dev database (back up first) or the migration unit test if present.
