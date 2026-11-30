-- Schema clean-up (2026-11-24): columns nothing writes or reads any more. V1.002 and V1.005 are not edited (already applied).

-- Feature 002's direct hand-over to hearing-nows was replaced in feature 003 by the GOB data event, whose outcome is
-- recorded on enforcement_notification (status, last_error). These columns have not been written since.
ALTER TABLE hearing_result_submission DROP COLUMN nows_handover_status;
ALTER TABLE hearing_result_submission DROP COLUMN nows_handover_detail;
ALTER TABLE hearing_result_submission DROP COLUMN nows_handover_at;

-- Copies of the sending submission's defendant_id and correlation_id: always equal to
-- hearing_result_submission.defendant_id / correlation_id through submission_id, and never read. The once-per-offence
-- keys (case_id with offence_id or judicial_result_id) and submission_id stay.
ALTER TABLE gob_sent_offence DROP COLUMN defendant_id;
ALTER TABLE gob_sent_offence DROP COLUMN correlation_id;
