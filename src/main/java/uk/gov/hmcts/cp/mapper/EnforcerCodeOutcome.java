package uk.gov.hmcts.cp.mapper;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What a submission's results give for {@code results[].enforcerCode} (CIMD-4256): no Enforcement-group result, a
 * resolved enforcerCode-per-code map, or a reason the whole share cannot be sent. {@code detail} names the result
 * code only, never a captured value.
 */
public sealed interface EnforcerCodeOutcome {

    /** No Enforcement-group result in this submission: every result is sent without {@code enforcerCode}. */
    record None() implements EnforcerCodeOutcome {
    }

    /** One entry per Enforcement-group result code whose {@code enforcerCode} could be resolved. */
    record Resolved(Map<String, BigDecimal> enforcerCodeByCode) implements EnforcerCodeOutcome {
    }

    record Unsendable(MappingFailureReason reason, String detail) implements EnforcerCodeOutcome {
    }
}
