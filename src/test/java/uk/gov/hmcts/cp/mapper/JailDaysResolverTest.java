package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CIMD-4695/CIMD-4253. The real CW payload (CIMD-4695 comment, 2026-12-10) captures duration on the "for" prompt as
 * "20 Days"; fixtures here use that reference and shape.
 */
class JailDaysResolverTest {

    private static final LocalDate ORDERED = LocalDate.of(2026, 5, 3);

    @Test
    void no_cw_or_sc_result_should_resolve_to_none() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("SUMM", prompt("for", "20 Days"))));

        assertThat(outcome).isInstanceOf(JailDaysOutcome.None.class);
    }

    // CIMD-4253 AC1/AC6: "Y" once at the enforcement level when any result is CW or SC
    @Test
    void includes_prison_sentence_should_be_true_for_cw() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        assertThat(resolver.includesPrisonSentence(codes(result("CW", prompt("for", "20 Days"))))).isTrue();
    }

    @Test
    void includes_prison_sentence_should_be_true_for_sc() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        assertThat(resolver.includesPrisonSentence(codes(result("SC", prompt("for", "5 Months"))))).isTrue();
    }

    // CIMD-4253 AC3/AC5: CWN and every other resultCode leave the indicator "N"
    @Test
    void includes_prison_sentence_should_be_false_for_cwn_and_other_codes() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        assertThat(resolver.includesPrisonSentence(codes(result("CWN", prompt("for", "20 Days"))))).isFalse();
        assertThat(resolver.includesPrisonSentence(codes(result("SUMM")))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "20 Days, 20",
            "20 days, 20",
            "20, 20",
            "4 Weeks, 28",
            "5 Months, 150",
            "2 Years, 730",
            "99999 Days, 99999"
    })
    void a_readable_duration_should_be_converted_to_days(final String captured, final int expectedDays) {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", captured))));

        assertThat(outcome).isInstanceOfSatisfying(JailDaysOutcome.Resolved.class,
                resolved -> assertThat(resolved.jailDaysByCode().get("CW")).isEqualByComparingTo(BigDecimal.valueOf(expectedDays)));
    }

    // CWN is named in the gateway contract's free-text description, but it is a Committal Warrant Notice - no new
    // prison term (CIMD-4253 AC3): confirmed with the BA (2026-12-10) as CW and SC only.
    @Test
    void cwn_should_never_require_jail_days() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CWN", prompt("for", "20 Days"))));

        assertThat(outcome).isInstanceOf(JailDaysOutcome.None.class);
    }

    @Test
    void sc_should_also_require_jail_days() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("SC", prompt("for", "150 Months"))));

        assertThat(outcome).isInstanceOfSatisfying(JailDaysOutcome.Resolved.class,
                resolved -> assertThat(resolved.jailDaysByCode().get("SC")).isEqualByComparingTo(BigDecimal.valueOf(150 * 30)));
    }

    @Test
    void missing_duration_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW")));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_MISSING, "CW jail days prompt missing");
    }

    @Test
    void no_configured_prompt_reference_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(new HearingResultProperties());

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "20 Days"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_MISSING, "CW jail days prompt missing");
    }

    @Test
    void unrecognised_unit_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "4 Fortnights"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_UNREADABLE, "CW jail days unit not recognised");
    }

    @Test
    void non_numeric_value_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "two weeks"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_UNREADABLE, "CW jail days not a recognised duration");
    }

    @Test
    void decimal_value_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "4.5 Weeks"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_UNREADABLE, "CW jail days not a recognised duration");
    }

    @Test
    void zero_duration_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "0 Days"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_NOT_POSITIVE, "CW jail days must be a positive integer");
    }

    @Test
    void negative_duration_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "-1 Days"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_NOT_POSITIVE, "CW jail days must be a positive integer");
    }

    @Test
    void duration_converting_to_more_than_99999_days_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));

        final JailDaysOutcome outcome = resolver.resolve(codes(result("CW", prompt("for", "275 Years"))));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_EXCEEDS_LIMIT, "CW jail days exceeds 99999");
    }

    @Test
    void conflicting_captured_values_should_make_the_submission_unsendable() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));
        final ResolvedResult result = new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), "CW", "CW", false, ORDERED,
                List.of(prompt("for", "20 Days"), prompt("for", "4 Weeks")));

        final JailDaysOutcome outcome = resolver.resolve(ResolvedCodes.fromResults(List.of(result), List.of()));

        assertUnsendable(outcome, MappingFailureReason.JAIL_DAYS_CONFLICTING, "CW jail days captured with different values");
    }

    // R21: cpShortCode (not the sent libraCode/gobCode) decides whether a result is CW/SC
    @Test
    void cw_should_still_be_detected_when_its_libra_code_differs_from_the_short_code() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));
        final ResolvedResult result = new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), "CW", "COMWAR", false, ORDERED,
                List.of(prompt("for", "20 Days")));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(result), List.of());

        assertThat(resolver.includesPrisonSentence(codes)).isTrue();
        final JailDaysOutcome outcome = resolver.resolve(codes);

        assertThat(outcome).isInstanceOfSatisfying(JailDaysOutcome.Resolved.class,
                resolved -> assertThat(resolved.jailDaysByCode().get("COMWAR")).isEqualByComparingTo(BigDecimal.valueOf(20)));
    }

    @Test
    void repeating_the_same_captured_value_should_still_resolve() {
        final JailDaysResolver resolver = new JailDaysResolver(withReference("for"));
        final ResolvedResult result = new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), "CW", "CW", false, ORDERED,
                List.of(prompt("for", "20 Days"), prompt("for", "20 Days")));

        final JailDaysOutcome outcome = resolver.resolve(ResolvedCodes.fromResults(List.of(result), List.of()));

        assertThat(outcome).isInstanceOfSatisfying(JailDaysOutcome.Resolved.class,
                resolved -> assertThat(resolved.jailDaysByCode().get("CW")).isEqualByComparingTo(BigDecimal.valueOf(20)));
    }

    private static void assertUnsendable(final JailDaysOutcome outcome, final MappingFailureReason reason, final String detail) {
        assertThat(outcome).isInstanceOfSatisfying(JailDaysOutcome.Unsendable.class, unsendable -> {
            assertThat(unsendable.reason()).isEqualTo(reason);
            assertThat(unsendable.detail()).isEqualTo(detail);
        });
    }

    private static HearingResultProperties withReference(final String reference) {
        final HearingResultProperties properties = new HearingResultProperties();
        properties.setJailDaysPromptReferences(List.of(reference));
        return properties;
    }

    private static ResolvedCodes codes(final ResolvedResult result) {
        return ResolvedCodes.fromResults(List.of(result), List.of());
    }

    private static ResolvedResult result(final String gobCode, final JudicialResultPrompt... prompts) {
        return new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), gobCode, gobCode, false, ORDERED, List.of(prompts));
    }

    private static JudicialResultPrompt prompt(final String reference, final String value) {
        return new JudicialResultPrompt(reference, "For", value);
    }
}
