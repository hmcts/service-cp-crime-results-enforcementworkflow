-- Feature 008 (data-model §1, §3): why a notification's stage failed, next to failed_stage and last_error, so support
-- can read why its job is parked. NOT_DELIVERED, REJECTED or OUTCOME_UNKNOWN; null while it has not failed.
ALTER TABLE enforcement_notification ADD COLUMN failure_kind varchar(20);
