package uk.gov.hmcts.cp.entity;

/**
 * States of a {@code hearing_confirmation} row (feature 008, data-model §4). {@link #SENT} and {@link #NOT_ENFORCEMENT}
 * are final; {@link #PARKED} waits for a restart by support or a newer event.
 */
public enum HearingConfirmationStatus {
    RECEIVED,
    SENDING,
    SENT,
    NOT_ENFORCEMENT,
    PARKED
}
