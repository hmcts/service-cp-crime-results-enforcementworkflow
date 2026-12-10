package uk.gov.hmcts.cp.mapper;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What a submission's CW/SC results give for {@code results[].jailDays} (CIMD-4253, CIMD-4695): no CW/SC result, a
 * resolved days-per-code map, or a reason the whole share cannot be sent. {@code detail} names the result code only,
 * never a captured value.
 */
public sealed interface JailDaysOutcome {

    /** No CW/SC result in this submission: every result is sent without {@code jailDays}. */
    record None() implements JailDaysOutcome {
    }

    /** One entry per CW/SC result code whose duration could be read, converted to a whole number of days. */
    record Resolved(Map<String, BigDecimal> jailDaysByCode) implements JailDaysOutcome {
    }

    record Unsendable(MappingFailureReason reason, String detail) implements JailDaysOutcome {
    }
}
