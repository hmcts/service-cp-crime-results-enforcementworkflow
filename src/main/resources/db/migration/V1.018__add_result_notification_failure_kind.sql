-- Feature 008 (data-model §5, research R9): why a team email step failed, next to its status and last_error (a code),
-- so support can read why its job is parked; and since when the row has waited for the document service or GOV.UK
-- Notify, read by the wait sweeper. last_error already exists (feature 005).
ALTER TABLE enforcement_result_notification ADD COLUMN failure_kind varchar(20);
ALTER TABLE enforcement_result_notification ADD COLUMN waiting_since timestamptz;
