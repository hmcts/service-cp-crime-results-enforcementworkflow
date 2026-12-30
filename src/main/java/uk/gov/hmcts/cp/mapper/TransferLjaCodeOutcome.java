package uk.gov.hmcts.cp.mapper;

import java.math.BigDecimal;

/**
 * What a submission's results give for {@code enforcement.transferLjaCode} (CIMD-4254): no TFOOUT result, a resolved
 * transferLjaCode, or a reason the whole share cannot be sent. {@code detail} never carries a captured value.
 */
public sealed interface TransferLjaCodeOutcome {

    /** No TFOOUT result in this submission: nothing to resolve. */
    record None() implements TransferLjaCodeOutcome {
    }

    /** TFOOUT's destination court was resolved to a numeric {@code lja} code. */
    record Resolved(BigDecimal transferLjaCode) implements TransferLjaCodeOutcome {
    }

    record Unsendable(MappingFailureReason reason, String detail) implements TransferLjaCodeOutcome {
    }
}
