package uk.gov.hmcts.cp.entity;

/**
 * Outcome of one hearing-result submission to GOB (spec FR-013; data-model.md §3). {@code SENDING} is
 * the only transient status, and a stale {@code SENDING} becomes {@code FAILED} (research.md R19). {@code NOT_DELIVERED}
 * (feature 008, CIMD-4635) is reused by the next attempt: its offences are released, so the retry really resends.
 */
public enum SubmissionStatus {
    SENDING,
    SUCCEEDED,
    /** The gateway certainly did not deliver it (or a lookup was unavailable): retried by reusing this row (R3). */
    NOT_DELIVERED,
    FAILED,
    MAPPING_FAILED,
    SKIPPED_NO_RESULT_CODE,
    /** Nothing left to send: every offence already sent, or the rest adjourned (feature 002 FR-018, FR-020). */
    SKIPPED_NOTHING_NEW;

    public boolean isFinal() {
        return this != SENDING;
    }
}
