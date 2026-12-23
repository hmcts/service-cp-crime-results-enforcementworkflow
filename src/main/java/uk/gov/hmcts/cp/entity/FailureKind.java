package uk.gov.hmcts.cp.entity;

/**
 * Why a call or a step failed, so a failure is retried or parked the right way (feature 008, Q3, data-model §1). Stored
 * next to every error code ({@code failure_kind}), so support can read why a job is parked.
 */
public enum FailureKind {
    /** The request certainly did not reach Libra, or a lookup was unavailable: retried, then parked. */
    NOT_DELIVERED,
    /** Libra, the gateway or reference data refused it (a data or configuration problem): parked at once. */
    REJECTED,
    /** It may have been processed (timeout, crash during the call, unreadable 2xx): parked at once, never resent. */
    OUTCOME_UNKNOWN
}
