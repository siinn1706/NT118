# Cross-User Authorization Audit Matrix

REST endpoints with path parameters audited for caller-scoped ownership checks.

`Audited: yes` means `tests/api/v1/test_authz_cross_user.py` runs the row against live data;
`no` rows are listed there with the reason they are not run yet.

| Module | Verb | Path | Service | Owner Mechanism | Fail Status | Audited | Notes |
|--------|------|------|---------|-----------------|-------------|---------|-------|
| admin | PATCH | /admin/subscription-plans/{plan_id} | app.api.v1.endpoints.admin.update_admin_subscription_plan | require_admin dependency | 403 | no | Admin role required |
| admin | GET | /admin/users/{user_id} | app.api.v1.endpoints.admin.get_admin_user_detail | require_admin dependency | 403 | no | Admin role required |
| admin | POST | /admin/users/{user_id}/ban | app.api.v1.endpoints.admin.ban_admin_user | require_admin dependency | 403 | no | Admin role required |
| admin | GET | /admin/users/{user_id}/subscription | app.api.v1.endpoints.admin.get_admin_user_subscription | require_admin dependency | 403 | no | Admin role required |
| admin | PATCH | /admin/users/{user_id}/subscription | app.api.v1.endpoints.admin.update_admin_user_subscription | require_admin dependency | 403 | no | Admin role required |
| admin | POST | /admin/users/{user_id}/unban | app.api.v1.endpoints.admin.unban_admin_user | require_admin dependency | 403 | no | Admin role required |
| appointments | GET | /appointments/{appointment_id} | app.api.v1.endpoints.appointments.get_appointment | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id} | app.api.v1.endpoints.appointments.update_appointment | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/assets | app.api.v1.endpoints.appointment_assets.list_appointment_assets | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | POST | /appointments/{appointment_id}/assets | app.api.v1.endpoints.appointment_assets.upload_appointment_asset | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | DELETE | /appointments/{appointment_id}/assets/{asset_id} | app.api.v1.endpoints.appointment_assets.delete_appointment_asset | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/assets/{asset_id}/url | app.api.v1.endpoints.appointment_assets.get_appointment_asset_url | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/prep | app.api.v1.endpoints.appointments.get_appointment_prep | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id}/prep | app.api.v1.endpoints.appointments.update_appointment_prep | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/prescription/assets | app.api.v1.endpoints.prescriptions.list_prescription_assets | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | POST | /appointments/{appointment_id}/prescription/assets | app.api.v1.endpoints.prescriptions.upload_prescription_asset | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | DELETE | /appointments/{appointment_id}/prescription/assets/{asset_id} | app.api.v1.endpoints.prescriptions.delete_prescription_asset | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | GET | /appointments/{appointment_id}/prescription/assets/{asset_id}/url | app.api.v1.endpoints.prescriptions.get_prescription_asset_url | Appointment.user_id == current_user.id | 404 | yes | |
| appointments | PATCH | /appointments/{appointment_id}/status | app.api.v1.endpoints.appointments.update_status | Appointment.user_id == current_user.id | 404 | yes | |
| auth | GET | /auth/check-password-breach/range/{prefix} | app.api.v1.endpoints.auth.check_password_breach_range_endpoint | N/A-public | 200 | yes | Public k-anonymity HIBP range proxy |
| auth | DELETE | /auth/oauth/links/{link_id} | app.api.v1.endpoints.auth.remove_oauth_link | OAuthLink.user_id == current_user.id | 404 | no | |
| chat | GET | /chat/conversations/{conversation_id} | app.api.v1.chat_rest.get_conversation | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/accept | app.api.v1.chat_rest.accept_conversation | ConversationMember check | 403/404 | no | |
| chat | GET | /chat/conversations/{conversation_id}/messages | app.api.v1.chat_rest.get_messages | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/messages | app.api.v1.chat_rest.send_message | ConversationMember check | 403/404 | no | |
| chat | DELETE | /chat/conversations/{conversation_id}/messages/{message_id} | app.api.v1.chat_rest.recall_message | Message.sender_id == current_user.id | 403/404 | no | |
| chat | PATCH | /chat/conversations/{conversation_id}/messages/{message_id} | app.api.v1.chat_rest.edit_message | Message.sender_id == current_user.id | 403/404 | no | |
| chat | DELETE | /chat/conversations/{conversation_id}/messages/{message_id}/pin | app.api.v1.chat_rest.unpin_message | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/messages/{message_id}/pin | app.api.v1.chat_rest.pin_message | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/messages/{message_id}/reactions | app.api.v1.chat_rest.react_to_message | ConversationMember check | 403/404 | no | |
| chat | GET | /chat/conversations/{conversation_id}/pinned | app.api.v1.chat_rest.get_pinned_messages | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/read | app.api.v1.chat_rest.mark_read | ConversationMember check | 403/404 | no | |
| chat | POST | /chat/conversations/{conversation_id}/reject | app.api.v1.chat_rest.reject_conversation | ConversationMember check | 403/404 | no | |
| chat | PATCH | /chat/conversations/{conversation_id}/settings | app.api.v1.chat_rest.update_conversation_settings | ConversationMember check | 403/404 | no | |
| conversations | GET | /conversations/{conversation_id} | app.api.v1.endpoints.conversations.get_conversation | ConversationMember check | 403/404 | no | |
| conversations | PATCH | /conversations/{conversation_id} | app.api.v1.endpoints.conversations.update_group_metadata | ConversationMember admin check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/accept | app.api.v1.endpoints.conversations.accept_conversation | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/leave | app.api.v1.endpoints.conversations.leave_group | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/members | app.api.v1.endpoints.conversations.add_group_members | ConversationMember admin check | 403/404 | no | |
| conversations | DELETE | /conversations/{conversation_id}/members/{user_id} | app.api.v1.endpoints.conversations.remove_group_member | ConversationMember admin check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/members/{user_id}/role | app.api.v1.endpoints.conversations.set_member_role | ConversationMember owner check | 403/404 | no | |
| conversations | GET | /conversations/{conversation_id}/messages | app.api.v1.endpoints.conversations.get_messages | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/messages | app.api.v1.endpoints.conversations.send_message | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/messages/stream | app.api.v1.endpoints.conversations.stream_message | ConversationMember check | 403/404 | no | |
| conversations | DELETE | /conversations/{conversation_id}/messages/{message_id} | app.api.v1.endpoints.conversations.recall_message | Message.sender_id == current_user.id | 403/404 | no | |
| conversations | PATCH | /conversations/{conversation_id}/messages/{message_id} | app.api.v1.endpoints.conversations.edit_message | Message.sender_id == current_user.id | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/messages/{message_id}/reactions | app.api.v1.endpoints.conversations.react_to_message | ConversationMember check | 403/404 | no | |
| conversations | GET | /conversations/{conversation_id}/pinned | app.api.v1.endpoints.conversations.get_pinned_messages | ConversationMember check | 403/404 | no | |
| conversations | DELETE | /conversations/{conversation_id}/pinned/{message_id} | app.api.v1.endpoints.conversations.unpin_message | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/pinned/{message_id} | app.api.v1.endpoints.conversations.pin_message | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/read | app.api.v1.endpoints.conversations.mark_read | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/reject | app.api.v1.endpoints.conversations.reject_conversation | ConversationMember check | 403/404 | no | |
| conversations | PATCH | /conversations/{conversation_id}/settings | app.api.v1.endpoints.conversations.update_conversation_settings | ConversationMember check | 403/404 | no | |
| conversations | POST | /conversations/{conversation_id}/transfer-owner | app.api.v1.endpoints.conversations.transfer_ownership | ConversationMember owner check | 403/404 | no | |
| devices | DELETE | /devices/{device_id} | app.api.v1.endpoints.devices.disconnect_device | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| devices | POST | /devices/{device_id}/ingest | app.api.v1.endpoints.devices.ingest_health_data | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| devices | PATCH | /devices/{device_id}/permissions | app.api.v1.endpoints.devices.patch_device_permissions | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| devices | POST | /devices/{device_id}/sync | app.api.v1.endpoints.devices.sync_device | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| devices | GET | /devices/{device_id}/sync-state | app.api.v1.endpoints.devices.get_sync_state | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| devices | PUT | /devices/{device_id}/sync-state | app.api.v1.endpoints.devices.put_sync_state | ConnectedDevice.user_id == current_user.id | 404 | yes | |
| emergency | POST | /emergency/sos | app.api.v1.endpoints.emergency_sos.send_sos_alert | N/A-no-resource-id | 200 | yes | Caller-scoped contacts and verified card_url |
| emergency | GET | /emergency/sos/{client_event_id} | app.api.v1.endpoints.emergency_sos.get_sos_delivery | N/A-caller-scoped-key | 404 | yes | Redis key includes the caller's user id |
| emergency | DELETE | /users/me/emergency-profile/tokens/{token_id} | app.api.v1.endpoints.emergency.revoke_emergency_token | EmergencyShareToken.user_id == current_user.id | 404 | yes | |
| friends | DELETE | /friends/requests/{request_id} | app.api.v1.endpoints.friends.cancel_request | Friendship.requester_id == current_user.id | 404 | yes | |
| friends | POST | /friends/requests/{request_id}/accept | app.api.v1.endpoints.friends.accept_request | Friendship.addressee_id == current_user.id | 404 | yes | |
| friends | POST | /friends/requests/{request_id}/decline | app.api.v1.endpoints.friends.decline_request | Friendship.addressee_id == current_user.id | 404 | yes | |
| friends | DELETE | /friends/{user_id} | app.api.v1.endpoints.friends.unfriend | Friendship pair contains current_user.id | 404 | yes | |
| health_goals | DELETE | /health-goals/{goal_id} | app.api.v1.endpoints.health_goals.delete_health_goal | HealthGoal.user_id == current_user.id | 404 | yes | |
| health_goals | PATCH | /health-goals/{goal_id} | app.api.v1.endpoints.health_goals.update_health_goal | HealthGoal.user_id == current_user.id | 404 | yes | |
| health_metrics | PATCH | /health-metrics/{metric_id} | app.api.v1.endpoints.health_metrics.update_metric | HealthMetric.user_id == current_user.id | 404 | yes | |
| meals | GET | /meals/analyze-photo/{job_id} | app.api.v1.endpoints.meals.get_analysis_status_by_job | MealAnalysisJob.user_id == current_user.id | 404 | yes | |
| meals | DELETE | /meals/{meal_id} | app.api.v1.endpoints.meals.delete_meal | MealLog.user_id == current_user.id | 404 | yes | |
| meals | GET | /meals/{meal_id} | app.api.v1.endpoints.meals.get_meal | MealLog.user_id == current_user.id | 404 | yes | |
| meals | PATCH | /meals/{meal_id} | app.api.v1.endpoints.meals.update_meal | MealLog.user_id == current_user.id | 404 | yes | |
| meals | GET | /meals/{meal_id}/analysis-status | app.api.v1.endpoints.meals.get_meal_analysis_status | MealLog.user_id == current_user.id | 404 | yes | |
| meals | GET | /meals/{meal_id}/ingredients | app.api.v1.endpoints.meals.get_meal_ingredients | MealLog.user_id == current_user.id | 404 | yes | |
| medications | POST | /medications/import/{appointment_id} | app.api.v1.endpoints.medications.import_from_appointment | Appointment.user_id == current_user.id | 404 | yes | |
| medications | DELETE | /medications/{plan_id} | app.api.v1.endpoints.medications.delete_medication | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | GET | /medications/{plan_id} | app.api.v1.endpoints.medications.get_medication | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | PATCH | /medications/{plan_id} | app.api.v1.endpoints.medications.update_medication | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | GET | /medications/{plan_id}/adherence | app.api.v1.endpoints.medications.get_adherence | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | POST | /medications/{plan_id}/pause | app.api.v1.endpoints.medications.pause_medication | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | POST | /medications/{plan_id}/refill | app.api.v1.endpoints.medications.log_refill | MedicationPlan.user_id == current_user.id | 404 | yes | |
| medications | POST | /medications/{plan_id}/resume | app.api.v1.endpoints.medications.resume_medication | MedicationPlan.user_id == current_user.id | 404 | yes | |
| notifications | POST | /notifications/{notification_id}/read | app.api.v1.endpoints.notifications.mark_read | Notification.user_id == current_user.id | 404 | yes | |
| plans | DELETE | /plans/{plan_id} | app.api.v1.endpoints.plans.delete_plan | Plan.user_id == current_user.id | 404 | yes | |
| plans | GET | /plans/{plan_id} | app.api.v1.endpoints.plans.get_plan | Plan.user_id == current_user.id | 404 | yes | |
| plans | PATCH | /plans/{plan_id} | app.api.v1.endpoints.plans.update_plan | Plan.user_id == current_user.id | 404 | yes | |
| plans | POST | /plans/{plan_id}/archive | app.api.v1.endpoints.plans.archive_plan | Plan.user_id == current_user.id | 404 | yes | |
| public | GET | /public/emergency/{token} | app.api.v1.endpoints.emergency_public.get_public_emergency_card | N/A-public | 404 | yes | Public bearer share token lookup |
| reminders | DELETE | /reminders/{reminder_id} | app.api.v1.endpoints.reminders.delete_reminder | Reminder.user_id == current_user.id | 404 | yes | |
| reminders | PATCH | /reminders/{reminder_id} | app.api.v1.endpoints.reminders.update_reminder | Reminder.user_id == current_user.id | 404 | yes | |
| reminders | POST | /reminders/{reminder_id}/done | app.api.v1.endpoints.reminders.mark_done | Reminder.user_id == current_user.id | 404 | yes | |
| reminders | POST | /reminders/{reminder_id}/skip | app.api.v1.endpoints.reminders.skip_reminder | Reminder.user_id == current_user.id | 404 | yes | |
| reminders | POST | /reminders/{reminder_id}/snooze | app.api.v1.endpoints.reminders.snooze_reminder | Reminder.user_id == current_user.id | 404 | yes | |
| reports | GET | /reports/export-pdf/{request_id} | app.api.v1.endpoints.reports.get_report_pdf_status | ExportRequest.user_id == current_user.id | 404 | no | |
| reports | GET | /reports/export-pdf/{request_id}/download | app.api.v1.endpoints.reports.get_report_pdf_download | ExportRequest.user_id == current_user.id | 404 | no | |
| users | GET | /users/me/export/{request_id} | app.api.v1.endpoints.users.get_data_export_status | ExportRequest.user_id == current_user.id | 404 | no | |
| users | GET | /users/me/export/{request_id}/download | app.api.v1.endpoints.users.get_data_export_download | ExportRequest.user_id == current_user.id | 404 | no | |
| visit_briefs | DELETE | /visit-briefs/{brief_id} | app.api.v1.endpoints.visit_briefs.archive_brief | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | GET | /visit-briefs/{brief_id} | app.api.v1.endpoints.visit_briefs.get_brief | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | PATCH | /visit-briefs/{brief_id} | app.api.v1.endpoints.visit_briefs.update_brief | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | POST | /visit-briefs/{brief_id}/attach | app.api.v1.endpoints.visit_briefs.attach | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | DELETE | /visit-briefs/{brief_id}/attach/{link_id} | app.api.v1.endpoints.visit_briefs.detach | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | POST | /visit-briefs/{brief_id}/finalize | app.api.v1.endpoints.visit_briefs.finalize_brief | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | GET | /visit-briefs/{brief_id}/pdf | app.api.v1.endpoints.visit_briefs.download_pdf | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | PATCH | /visit-briefs/{brief_id}/questions | app.api.v1.endpoints.visit_briefs.replace_questions | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | GET | /visit-briefs/{brief_id}/questions/suggested | app.api.v1.endpoints.visit_briefs.list_suggested_questions | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | POST | /visit-briefs/{brief_id}/route-now | app.api.v1.endpoints.visit_briefs.route_now | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | POST | /visit-briefs/{brief_id}/symptoms | app.api.v1.endpoints.visit_briefs.add_symptom | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | DELETE | /visit-briefs/{brief_id}/symptoms/{symptom_id} | app.api.v1.endpoints.visit_briefs.delete_symptom | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | PATCH | /visit-briefs/{brief_id}/symptoms/{symptom_id} | app.api.v1.endpoints.visit_briefs.edit_symptom | VisitBrief.user_id == current_user.id | 404 | no | |
| visit_briefs | GET | /visit-briefs/{brief_id}/triage-history | app.api.v1.endpoints.visit_briefs.list_triage_history | VisitBrief.user_id == current_user.id | 404 | no | |
