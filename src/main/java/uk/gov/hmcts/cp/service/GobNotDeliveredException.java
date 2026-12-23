package uk.gov.hmcts.cp.service;

import java.io.Serial;

/**
 * A share certainly did not reach GOB (feature 008, CIMD-4635, research R3): the gateway answered "not delivered" (or
 * could not be reached), or a lookup the request needs was unavailable. Its submission is NOT_DELIVERED with its offences
 * released, so Task 1 retries it (10, 60 and 300 s) and then parks it. {@code code} is a code only (FR-025).
 */
public class GobNotDeliveredException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String code;

    public GobNotDeliveredException(final String code) {
        super("not delivered to GOB: " + code);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
