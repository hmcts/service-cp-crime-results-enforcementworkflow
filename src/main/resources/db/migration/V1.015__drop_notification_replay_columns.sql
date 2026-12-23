-- Feature 008 (R7, FR-013): the automatic replay schedule built in feature 003 is removed. Nothing ever scheduled a
-- replay or incremented replay_count; a failure that retries cannot fix is now parked (Q4) and restarted by support.
-- V1.008 is not edited (already applied).
DROP INDEX IF EXISTS idx_en_replay_due;
ALTER TABLE enforcement_notification DROP COLUMN next_replay_at;
ALTER TABLE enforcement_notification DROP COLUMN replay_count;
