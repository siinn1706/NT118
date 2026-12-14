# Red team: Smart Coach widgets plan (2026-12-14)

Plan: `plans/261214-0222-smart-coach-widgets/`. Four reviewers (Security Adversary, Failure Mode Analyst,
Assumption Destroyer, Scope & Complexity Critic) returned 37 raw findings. After de-duplication there are 15, all with
file:line evidence. The lead re-checked the load-bearing claims: the in-memory climate cache with a 1 h TTL
(`ClimateRepository.kt:40-41,102`), the `AI_TIP` tile (`HomeLayout.kt:25`), `DoseNotificationPolicy`
(`DoseAlarmReceiver.kt:37-42`), the fail-open throttle (`dashboard_ai_advice.py:538-548`), the absence of
`values-en`, the existing `/api/ai/health-advice` route (`generate.py:229`), `mealType` on meals, the exact-set asserts
in `WidgetFormatTest.kt:24-25`, and the fact that only the outbox work is cancelled on sign-out
(`OutboxRepository.kt:60`).

**Severity:** 1 Critical, 10 High, 4 Medium. **Disposition:** 15 accepted, 0 rejected.

| # | Finding | Sev | Reviewers | Disposition | Applied to |
|---|---|---|---|---|---|
| 1 | Every moment change goes through one network-gated worker, so offline fallback and the "≤ 2 s after +250 ml" update cannot happen | Critical | FM, AD | Accept: split into an unconstrained synchronous `recomputeLocal()` plus a network-constrained AI upgrade worker | 3, 4 |
| 2 | Doze and standby buckets delay WorkManager jobs; there is no time-change receiver, so pre-event and bedtime notifications arrive late and the clock-change demo fails | High | FM, AD | Accept: add `TIME_SET`/`TIMEZONE_CHANGED`/`DATE_CHANGED` receivers; use the existing exact-alarm path for `PRE_EVENT_FUEL` and `BEDTIME_WINDDOWN` | 3, 7 |
| 3 | Five unserialized triggers cause duplicate notifications, and a slow AI reply overwrites a newer state | High | FM | Accept: one unique work name with `APPEND_OR_REPLACE` plus a `Mutex`; atomic policy check-and-record; drop AI replies whose fingerprint changed | 3, 7 |
| 4 | A bedtime after midnight resets daily caps and water tracking at 00:00 | High | FM | Accept: a "coach day" from wake time to wake time keys the send log; `lastWaterAt` crosses dates | 1, 7 |
| 5 | The climate cache is in memory with a 1 h TTL, so heat nudges never fire from background work | High | FM, SA, AD, SC | Accept: persist the conditions with a timestamp in the `healthos_widgets` store | 1 |
| 6 | Water and meal signals miss server and photo data, and the meal slot is guessed although `mealType` exists | High | FM, AD, SC | Accept: use `mealType`; refresh today's meals when the cache is stale; suppress the hydration gap when the server total exceeds the local one | 1, 3 |
| 7 | Notifications ignore app lock: health numbers show on the lock screen and "+250 ml" works without unlocking | High | FM, SA, AD | Accept: reuse `DoseNotificationPolicy`; non-exported receiver; access re-check | 7 |
| 8 | Sign-out leaves coach jobs, the send log and posted notifications alive | High | FM, SA, AD | Accept: a `CoachCleanup` cancels the work and notifications and clears the stores; an owner guard drops late writes; access checks in the worker, the ⟳ button and the receiver | 3, 7 |
| 9 | The `today()` source is privacy-gated, so the Home card and notifications get no data when app lock is on | High | AD | Accept: an ungated raw flow; widgets apply the gate themselves | 3, 6 |
| 10 | The reused throttle fails open, the route has no rate limit, and the cost estimate is about 10× too low | High | SA, FM | Accept: `user_rate_limiter` on the route; LLM throttle fails closed; daily cap; AI only on a moment change | 2, 3 |
| 11 | Server enrichment would put free-text allergies and medications into the prompt and cites fields that do not exist | High | SA | Accept: send only `_sanitize_profile` and today's kcal computed by the server | 2 |
| 12 | A new ai-worker route duplicates `/api/ai/health-advice`; the 3 s budget versus a 30 s worker call with a retry wastes calls | High | SC, AD | Accept: reuse `/health-advice` with `surface="coach"`; per-request deadline; no second attempt | 2 |
| 13 | The contract is loose: untyped `facts`, no timezone, exact numbers in cached text, a substring-only output filter, and a title-leak test that covers only the data class | Medium | SA, FM | Accept: typed `CoachFacts` with `extra="forbid"`; ISO `local_datetime` and `valid_until`; diacritic-normalized filter plus URL and phone rejection; a serialization test with "SECRET-TITLE" | 1, 2 |
| 14 | Contract gaps with existing consumers: Coach must live in the `AI_TIP` slot; the mobile `getAiAdvice` call has to go; `SMART_COACH` must be added in phase 4 (exhaustive `when`) and to the three dependency sets; `WidgetFormatTest`; Hilt cycle risk | Medium | SC, AD, FM | Accept | 3, 4, 6 |
| 15 | Extra scope: Room index migration, unused MEETING/TRAVEL kinds, per-type in-app toggles that duplicate Android channels, an `en` copy without `values-en`, and a ring "bitmap" that does not exist (`ProgressRing` does) | Medium | SC, AD, SA | Accept: drop the index; keep CLASS/EXAM/WORKOUT/OTHER; four notification channels plus one master switch; vi copy only with locale fixed to "vi"; reuse `ProgressRing` | 1, 3, 4, 6, 7 |

Reviewers: SA = Security Adversary, FM = Failure Mode Analyst, AD = Assumption Destroyer, SC = Scope & Complexity Critic.

## Unresolved questions

- Should bedtime and wake time follow the device (the default, like the other app preferences) or the account?
- Should a MEETING event also trigger the "eat before" reminder? The default is no; the kind is dropped.
