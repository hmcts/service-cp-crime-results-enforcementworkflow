-- Feature 008 (CIMD-4635, research R3, data-model §2): a share the gateway could not deliver is retried by reusing its
-- row (NOT_DELIVERED -> SENDING), so the row counts its attempts, and every failed row records why it failed.
ALTER TABLE hearing_result_submission ADD COLUMN failure_kind varchar(20);
ALTER TABLE hearing_result_submission ADD COLUMN attempt_count integer NOT NULL DEFAULT 1;
