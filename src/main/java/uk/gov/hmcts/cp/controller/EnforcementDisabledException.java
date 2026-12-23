package uk.gov.hmcts.cp.controller;

import java.io.Serial;

/**
 * Thrown by the notification endpoint while the umbrella enforcement feature flag is off (feature 008, FR-028):
 * nothing is accepted or stored. Answered 503 {@code ENFORCEMENT_DISABLED} (interim answer, open question O-5).
 */
public class EnforcementDisabledException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public EnforcementDisabledException() {
        super("enforcement is switched off in this environment");
    }
}
