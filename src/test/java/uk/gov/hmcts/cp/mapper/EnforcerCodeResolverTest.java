package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ResultDefinition;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CIMD-4256. No CP shortCode list is configured here: every case is driven by what the mocked reference data says
 * about the result's own definition. Several cases use the real shapes checked against the CRA-435 static-data
 * patch ({@code cpp.static-data.patches/patches/feature-CRA-435}) and {@code cpp-context-reference-data}: BWTD's
 * real definition id {@code 6069e7b4-4fb1-4109-ad82-fc62bcd7d329}, its real {@code enforcerCode} prompt id
 * {@code 08943860-6bc3-4a15-8774-21a76d58fc97} (reference {@code enforcerCode}, {@code fixedListId}
 * {@code 9977200c-deec-4155-bf36-230265965eb8}, matching the fixed list patched at
 * {@code fixed-list/121.create-9977200c-...json}), its real {@code resultDefinitionGroup}
 * {@code "Enforcement,bulkResulting"} (a comma-separated list, not a single value), and ENFABDC's real shortCode and
 * its today-still-blank direct {@code enforcerCode} ({@code ""}, per the patch's
 * {@code result-definitions/463.create-f7dfefd2-...json} — CIMD-4335/CIMD-4592 is Withdrawn and not yet modelled in
 * {@code cpp-context-reference-data}'s command/domain/event classes, confirmed by grep: no {@code enforcerCode}
 * field anywhere in that repo outside the static-data patch JSON itself).
 */
class EnforcerCodeResolverTest {

    private static final LocalDate ORDERED = LocalDate.of(2026, 5, 3);
    private static final UUID FIXED_LIST_ID = UUID.fromString("9977200c-deec-4155-bf36-230265965eb8");
    /** BWTD's real result-definition id (CRA-435 patch). */
    private static final UUID BWTD_DEFINITION_ID = UUID.fromString("6069e7b4-4fb1-4109-ad82-fc62bcd7d329");

    @Test
    void no_result_should_resolve_to_none() {
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(mock(ReferenceDataClient.class), new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(ResolvedCodes.fromResults(List.of(), List.of()));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    @Test
    void non_enforcement_group_result_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("SUMM", null, "Listing", null, List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("SUMM", definitionId)));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    // CIMD-4256: real reference data's resultDefinitionGroup is comma-separated (BWTD/BWTU/NBWT: "Enforcement,bulkResulting")
    @Test
    void comma_separated_result_definition_group_including_enforcement_should_still_match() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findResultDefinition(BWTD_DEFINITION_ID, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement,bulkResulting", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        when(referenceData.findFixedListCode(FIXED_LIST_ID, ORDERED, "Bail Warrant – Dated")).thenReturn(Optional.of("906"));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(
                codes(result("BWTD", BWTD_DEFINITION_ID, prompt("enforcerCode", "Bail Warrant – Dated"))));

        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Resolved.class,
                resolved -> assertThat(resolved.enforcerCodeByCode().get("BWTD")).isEqualByComparingTo(BigDecimal.valueOf(906)));
    }

    @Test
    void comma_separated_result_definition_group_with_surrounding_spaces_should_match() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("ENFABDC", null, "bulkResulting, Enforcement", "500", List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("ENFABDC", definitionId)));

        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Resolved.class,
                resolved -> assertThat(resolved.enforcerCodeByCode().get("ENFABDC")).isEqualByComparingTo(BigDecimal.valueOf(500)));
    }

    @Test
    void result_definition_group_without_enforcement_among_several_values_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("SUMM", null, "bulkResulting,Listing", null, List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("SUMM", definitionId)));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    @Test
    void null_result_definition_group_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("SUMM", null, null, null, List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("SUMM", definitionId)));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    // CIMD-4256 AC2 vs reference data today: ENFABDC's real definition has resultDefinitionGroup "Enforcement" but
    // no enforcerCode field support yet in cpp-context-reference-data (confirmed: not in its command/domain/event
    // classes) and no enforcerCode-referenced prompt of its own (its prompts are dWPAPNumber/reason/PARENT_GAURDIAN_TO_PAY/
    // PARENT_GUARDIAN_NI_NUMBER) - neither a prompt nor a direct value is not a misconfiguration, just "no enforcerCode
    // for this result", so it resolves to None rather than blocking the whole submission.
    @Test
    void enfabdc_with_blank_direct_value_and_no_enforcer_code_prompt_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.fromString("f7dfefd2-64c6-11e8-adc0-fa7ae01bbebc");
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "ENFABDC", null, "Enforcement", "", List.of(new ResultDefinition.Prompt("reason", FIXED_LIST_ID)))));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("ENFABDC", definitionId)));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    // CIMD-4256: results tagged Enforcement that genuinely never carry an enforcerCode (confirmed against real
    // reference data) - missing prompt/direct value here must not block the whole submission.
    @Test
    void known_enforcement_group_results_without_an_enforcer_code_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        for (final String shortCode : List.of("SUMM", "AEC", "ACNOTE", "REGF", "REM", "FSN", "COLLO", "MPSO", "NOENF", "WDN", "TFOOUT")) {
            final UUID definitionId = UUID.randomUUID();
            when(referenceData.findResultDefinition(definitionId, ORDERED))
                    .thenReturn(Optional.of(new ResultDefinition(shortCode, null, "Enforcement", null, List.of())));
            final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

            final EnforcerCodeOutcome outcome = resolver.resolve(codes(result(shortCode, definitionId)));

            assertThat(outcome).as(shortCode).isInstanceOf(EnforcerCodeOutcome.None.class);
        }
    }

    // CIMD-4256 AC7: each Warrant result in a multi-result share carries its own resolved enforcerCode
    @Test
    void several_distinct_codes_should_each_resolve_independently_and_combine() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID abdcDefinitionId = UUID.randomUUID();
        final UUID cwDefinitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(abdcDefinitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("ENFABDC", null, "Enforcement", "500", List.of())));
        when(referenceData.findResultDefinition(cwDefinitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "CW", null, "Enforcement,bulkResulting", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        when(referenceData.findFixedListCode(FIXED_LIST_ID, ORDERED, "Committal Warrant – For Arrest")).thenReturn(Optional.of("905"));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(
                result("ENFABDC", abdcDefinitionId),
                result("CW", cwDefinitionId, prompt("enforcerCode", "Committal Warrant – For Arrest"))), List.of());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes);

        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Resolved.class, resolved -> {
            assertThat(resolved.enforcerCodeByCode().get("ENFABDC")).isEqualByComparingTo(BigDecimal.valueOf(500));
            assertThat(resolved.enforcerCodeByCode().get("CW")).isEqualByComparingTo(BigDecimal.valueOf(905));
        });
    }

    // a result whose own entries never matched a gobCode (3-arg ResolvedCodes, as several existing mapper fixtures use)
    @Test
    void a_gob_code_with_no_matching_resolved_result_should_resolve_to_none_not_throw() {
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(mock(ReferenceDataClient.class), new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(new ResolvedCodes(List.of("SC", "WC"), new java.util.LinkedHashSet<>(List.of("SC", "DW")), List.of()));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    @Test
    void a_failing_code_should_stop_resolution_without_resolving_a_later_code() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID abdcDefinitionId = UUID.randomUUID();
        final UUID cwDefinitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(abdcDefinitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("ENFABDC", null, "Enforcement", "not-a-number", List.of())));
        when(referenceData.findResultDefinition(cwDefinitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("CW", null, "Enforcement", "905", List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());
        final ResolvedCodes codes = ResolvedCodes.fromResults(
                List.of(result("ENFABDC", abdcDefinitionId), result("CW", cwDefinitionId)), List.of());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes);

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.Unsendable.class);
        org.mockito.Mockito.verify(referenceData, org.mockito.Mockito.never()).findResultDefinition(cwDefinitionId, ORDERED);
    }

    @Test
    void no_result_definition_in_reference_data_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.empty());
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("BWTD", definitionId)));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    // CIMD-4256: a result definition's own direct enforcerCode value is used straight, no prompt or fixed-list read
    @Test
    void direct_enforcer_code_should_be_resolved_without_a_prompt() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("ENFABDC", null, "Enforcement", "500", List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("ENFABDC", definitionId)));

        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Resolved.class,
                resolved -> assertThat(resolved.enforcerCodeByCode().get("ENFABDC")).isEqualByComparingTo(BigDecimal.valueOf(500)));
    }

    @Test
    void unreadable_direct_enforcer_code_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("ENFABDC", null, "Enforcement", "not-a-number", List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("ENFABDC", definitionId)));

        assertUnsendable(outcome, MappingFailureReason.ENFORCER_CODE_UNREADABLE, "ENFABDC enforcerCode is not a number");
    }

    // CIMD-4256/CIMD-4456: no direct value - fall back to the prompt, matched via its own fixedListId
    @Test
    void prompt_enforcer_code_should_be_resolved_via_the_fixed_list() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        when(referenceData.findFixedListCode(FIXED_LIST_ID, ORDERED, "Bail Warrant – Dated")).thenReturn(Optional.of("906"));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(
                codes(result("BWTD", definitionId, prompt("enforcerCode", "Bail Warrant – Dated"))));

        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Resolved.class,
                resolved -> assertThat(resolved.enforcerCodeByCode().get("BWTD")).isEqualByComparingTo(BigDecimal.valueOf(906)));
    }

    @Test
    void definition_without_an_enforcer_code_prompt_should_resolve_to_none() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED))
                .thenReturn(Optional.of(new ResultDefinition("BWTD", null, "Enforcement", null, List.of())));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(
                codes(result("BWTD", definitionId, prompt("enforcerCode", "Bail Warrant – Dated"))));

        assertThat(outcome).isInstanceOf(EnforcerCodeOutcome.None.class);
    }

    @Test
    void missing_captured_value_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("BWTD", definitionId)));

        assertUnsendable(outcome, MappingFailureReason.ENFORCER_CODE_MISSING, "BWTD enforcerCode prompt missing");
    }

    // a captured prompt with a null or blank value is treated the same as no captured value at all
    @Test
    void a_null_or_blank_captured_value_should_make_the_submission_unsendable_as_missing() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(
                result("BWTD", definitionId, prompt("enforcerCode", null), prompt("enforcerCode", "  "))));

        assertUnsendable(outcome, MappingFailureReason.ENFORCER_CODE_MISSING, "BWTD enforcerCode prompt missing");
    }

    @Test
    void conflicting_captured_values_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());
        final ResolvedResult result = new ResolvedResult(null, UUID.randomUUID(), definitionId, "BWTD", "BWTD", false, ORDERED,
                List.of(prompt("enforcerCode", "Bail Warrant – Dated"), prompt("enforcerCode", "No Bail Warrant")));

        final EnforcerCodeOutcome outcome = resolver.resolve(ResolvedCodes.fromResults(List.of(result), List.of()));

        assertUnsendable(outcome, MappingFailureReason.ENFORCER_CODE_CONFLICTING, "BWTD enforcerCode captured with different values");
    }

    // CIMD-4256 AC5: 500 is reserved for ENFABDC's own direct value - it is never in the fixed list
    @Test
    void captured_value_not_in_the_fixed_list_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final UUID definitionId = UUID.randomUUID();
        when(referenceData.findResultDefinition(definitionId, ORDERED)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", FIXED_LIST_ID)))));
        when(referenceData.findFixedListCode(any(), any(), any())).thenReturn(Optional.empty());
        final EnforcerCodeResolver resolver = new EnforcerCodeResolver(referenceData, new HearingResultProperties());

        final EnforcerCodeOutcome outcome = resolver.resolve(codes(result("BWTD", definitionId, prompt("enforcerCode", "Unknown Label"))));

        assertUnsendable(outcome, MappingFailureReason.ENFORCER_CODE_NOT_IN_LOOKUP, "BWTD enforcerCode not in fixed list");
    }

    private static void assertUnsendable(final EnforcerCodeOutcome outcome, final MappingFailureReason reason, final String detail) {
        assertThat(outcome).isInstanceOfSatisfying(EnforcerCodeOutcome.Unsendable.class, unsendable -> {
            assertThat(unsendable.reason()).isEqualTo(reason);
            assertThat(unsendable.detail()).isEqualTo(detail);
        });
    }

    private static ResolvedCodes codes(final ResolvedResult result) {
        return ResolvedCodes.fromResults(List.of(result), List.of());
    }

    private static ResolvedResult result(final String gobCode, final UUID judicialResultTypeId, final JudicialResultPrompt... prompts) {
        return new ResolvedResult(null, UUID.randomUUID(), judicialResultTypeId, gobCode, gobCode, false, ORDERED, List.of(prompts));
    }

    private static JudicialResultPrompt prompt(final String reference, final String value) {
        return new JudicialResultPrompt(reference, "Enforcer code", value);
    }
}
