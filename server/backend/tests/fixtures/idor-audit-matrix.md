# REST cross-user (IDOR) matrix

Input for `tests/api/v1/test_authz_cross_user.py` (parsed by
`tests/_helpers/matrix_loader.py`). Paths are relative to `/v1`.

Each row with a `{..._id}` path parameter, a non-public owner mechanism and a
module that the test can seed is exercised twice: another user must get the
fail status (or 403/404), and for `GET` the owner must get 200. Rows marked
`N/A-no-resource-id` act only on the caller's own data and are listed so the
audit stays complete; they are not parametrized.

Rebuilt from the routes in `app/api/v1/endpoints/` because the original audit
matrix was never committed. When a route with a resource id is added to one of
these modules, add its row here.

| Module | Verb | Path | Service | Owner mechanism | Fail status | Audited | Notes |
|---|---|---|---|---|---|---|---|
| appointments | GET | /appointments/{appointment_id} | appointments.get_appointment | user_id filter in query | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/prep | appointment_prep.get_prep | user_id filter in query | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id}/prep | appointment_prep.upsert_prep | user_id filter in query | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id} | appointments.update_appointment | user_id filter in query | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id}/status | appointments.update_appointment_status | user_id filter in query | 404 | yes | body needs a valid status |
| reminders | PATCH | /reminders/{reminder_id} | reminders.update_reminder_done | user_id filter in query | 404 | yes | body needs `done` |
| reminders | DELETE | /reminders/{reminder_id} | reminders.delete_reminder | user_id filter in query | 404 | yes | |
| reminders | POST | /reminders/{reminder_id}/skip | reminders.skip_occurrence | user_id filter in query | 404 | yes | |
| reminders | POST | /reminders/{reminder_id}/snooze | reminders.snooze_occurrence | user_id filter in query | 404 | yes | body needs `minutes` or `until` |
| reminders | POST | /reminders/{reminder_id}/done | reminders.mark_done_occurrence | user_id filter in query | 404 | yes | |
| meals | GET | /meals/{meal_id} | meals.get_meal_by_id | user_id filter in query | 404 | yes | |
| meals | PATCH | /meals/{meal_id} | meals.update_meal | user_id filter in query | 404 | yes | |
| meals | DELETE | /meals/{meal_id} | meals.delete_meal | user_id filter in query | 404 | yes | |
| meals | GET | /meals/{meal_id}/ingredients | meals.get_meal_ingredients | user_id filter in query | 404 | yes | |
| meals | GET | /meals/{meal_id}/analysis-status | meals.get_meal_analysis_status | user_id filter in query | 404 | yes | |
| meal_jobs | GET | /meals/analyze-photo/{job_id} | inline select on Meal.job_id | user_id filter in query | 404 | yes | id is an AI job id, not a meal row; no seeder |
| health_metrics | PATCH | /health-metrics/{metric_id} | health_metrics.update_health_metric | user_id filter in query | 404 | yes | |
| notifications | POST | /notifications/{notification_id}/read | notifications.mark_read | user_id filter in query | 404 | yes | |
| friends | GET | /friends | friends.list_friends | N/A-no-resource-id | 200 | yes | caller's own friends only |
| friends | GET | /friends/requests | friends.list_requests | N/A-no-resource-id | 200 | yes | caller's own requests only |
| friends | POST | /friends/requests | friends.send_request | N/A-no-resource-id | 200 | yes | target by username or id; blocked and cooldown checks |
| friends | GET | /friends/search | friends.search_users | N/A-no-resource-id | 200 | yes | rate limited, 3-character minimum |
| friends | POST | /friends/requests/{request_id}/accept | friends.accept_request | addressee_id = caller | 404 | yes | |
| friends | POST | /friends/requests/{request_id}/decline | friends.decline_request | addressee_id = caller | 404 | yes | |
| friends | DELETE | /friends/requests/{request_id} | friends.cancel_request | requester_id = caller | 404 | yes | |
| friends | DELETE | /friends/{user_id} | friends.unfriend | accepted pair includes caller | 404 | yes | path id is the friend's user id |
| emergency_sos | POST | /emergency/sos | emergency_sos.send_sos_alert | N/A-no-resource-id | 200 | yes | emails only the caller's own emergency contacts |
