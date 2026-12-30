package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CIMD-4254. The real CIMD-4254 worked example (Lavender Hill Magistrates' Court, lja 2577) is used throughout:
 * TFOOUT's own captured "Courthouse ..." prompts matched against reference data's organisation units.
 */
class TransferLjaCodeResolverTest {

    private static final LocalDate ORDERED = LocalDate.of(2026, 12, 29);
    private static final String NAME = "Lavender Hill Magistrates' Court";
    private static final String ADDRESS1 = "176A Lavender Hill";
    private static final String ADDRESS2 = "London";
    private static final String POSTCODE = "SW11 1JU";

    @Test
    void no_result_should_resolve_to_none() {
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), mock(ReferenceDataClient.class));

        final TransferLjaCodeOutcome outcome = resolver.resolve(ResolvedCodes.fromResults(List.of(), List.of()));

        assertThat(outcome).isInstanceOf(TransferLjaCodeOutcome.None.class);
    }

    @Test
    void a_non_tfoout_result_should_resolve_to_none() {
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), mock(ReferenceDataClient.class));

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("SUMM")));

        assertThat(outcome).isInstanceOf(TransferLjaCodeOutcome.None.class);
    }

    @Test
    void tfoout_with_all_four_prompts_matched_should_resolve_the_lja_code() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findLjaCodeByCourtHouseDetails(NAME, ADDRESS1, ADDRESS2, POSTCODE)).thenReturn(Optional.of("2577"));
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), referenceData);

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("TFOOUT", courtHousePrompts())));

        assertThat(outcome).isInstanceOfSatisfying(TransferLjaCodeOutcome.Resolved.class,
                resolved -> assertThat(resolved.transferLjaCode()).isEqualByComparingTo(BigDecimal.valueOf(2577)));
    }

    @Test
    void missing_a_destination_court_prompt_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), referenceData);

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("TFOOUT",
                prompt("hCHOUSEOrganisationName", NAME), prompt("hCHOUSEAddress1", ADDRESS1), prompt("hCHOUSEAddress2", ADDRESS2))));

        assertUnsendable(outcome, MappingFailureReason.TRANSFER_LJA_CODE_MISSING, "destination court details prompt missing");
    }

    // a null or blank captured value is treated the same as no captured value at all
    @Test
    void a_blank_destination_court_prompt_should_make_the_submission_unsendable_as_missing() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), referenceData);

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("TFOOUT",
                prompt("hCHOUSEOrganisationName", NAME), prompt("hCHOUSEAddress1", ADDRESS1), prompt("hCHOUSEAddress2", ADDRESS2),
                prompt("hCHOUSEPostCode", "  "))));

        assertUnsendable(outcome, MappingFailureReason.TRANSFER_LJA_CODE_MISSING, "destination court details prompt missing");
    }

    @Test
    void no_matching_organisation_unit_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findLjaCodeByCourtHouseDetails(NAME, ADDRESS1, ADDRESS2, POSTCODE)).thenReturn(Optional.empty());
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), referenceData);

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("TFOOUT", courtHousePrompts())));

        assertUnsendable(outcome, MappingFailureReason.TRANSFER_LJA_CODE_NOT_IN_LOOKUP,
                "destination court not found, or ambiguous, in reference data");
    }

    @Test
    void an_unreadable_lja_code_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findLjaCodeByCourtHouseDetails(NAME, ADDRESS1, ADDRESS2, POSTCODE)).thenReturn(Optional.of("not-a-number"));
        final TransferLjaCodeResolver resolver = new TransferLjaCodeResolver(new HearingResultProperties(), referenceData);

        final TransferLjaCodeOutcome outcome = resolver.resolve(codes(result("TFOOUT", courtHousePrompts())));

        assertUnsendable(outcome, MappingFailureReason.TRANSFER_LJA_CODE_UNREADABLE, "destination court's lja is not a number");
    }

    private static void assertUnsendable(final TransferLjaCodeOutcome outcome, final MappingFailureReason reason, final String detail) {
        assertThat(outcome).isInstanceOfSatisfying(TransferLjaCodeOutcome.Unsendable.class, unsendable -> {
            assertThat(unsendable.reason()).isEqualTo(reason);
            assertThat(unsendable.detail()).isEqualTo(detail);
        });
    }

    private static JudicialResultPrompt[] courtHousePrompts() {
        return new JudicialResultPrompt[]{prompt("hCHOUSEOrganisationName", NAME), prompt("hCHOUSEAddress1", ADDRESS1),
                prompt("hCHOUSEAddress2", ADDRESS2), prompt("hCHOUSEPostCode", POSTCODE)};
    }

    private static ResolvedCodes codes(final ResolvedResult result) {
        return ResolvedCodes.fromResults(List.of(result), List.of());
    }

    private static ResolvedResult result(final String gobCode, final JudicialResultPrompt... prompts) {
        return new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), gobCode, gobCode, false, ORDERED, List.of(prompts));
    }

    private static JudicialResultPrompt prompt(final String reference, final String value) {
        return new JudicialResultPrompt(reference, "Courthouse", value);
    }
}
