package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ResultDefinition;
import uk.gov.hmcts.cp.event.HearingResultedEvent;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.cp.support.TestEvents.SC_TYPE;
import static uk.gov.hmcts.cp.support.TestEvents.WC_TYPE;
import static uk.gov.hmcts.cp.support.TestEvents.defendantOf;
import static uk.gov.hmcts.cp.support.TestEvents.result;
import static uk.gov.hmcts.cp.support.TestEvents.withResults;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.isNull;

class ResultCodeResolverTest {

    private static final UUID TFOUT_TYPE = UUID.randomUUID();
    private static final UUID WWDN_TYPE = UUID.randomUUID();
    private static final UUID BPOCRFSD_TYPE = UUID.randomUUID();
    private static final UUID PGPAY_TYPE = UUID.randomUUID();
    private static final UUID UNKNOWN_TYPE = UUID.randomUUID();
    private static final UUID LONG_TYPE = UUID.randomUUID();
    private static final UUID TEN_TYPE = UUID.randomUUID();
    private static final UUID BLANK_LIBRA_TYPE = UUID.randomUUID();

    private final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
    private final ResultCodeResolver resolver = new ResultCodeResolver(referenceData);

    @BeforeEach
    void stubReferenceData() {
        final Map<UUID, ResultDefinition> definitions = new HashMap<>();
        definitions.put(SC_TYPE, definition("SC", null));
        // WC/TFOUT/WWDN: reference data's libraCode differs from the CP shortCode (R21)
        definitions.put(WC_TYPE, definition("WC", "DW"));
        definitions.put(TFOUT_TYPE, definition("TFOUT", "TFOOUT"));
        definitions.put(WWDN_TYPE, definition("WWDN", "WDN"));
        definitions.put(BPOCRFSD_TYPE, definition("BPOCRFSD", null));
        definitions.put(PGPAY_TYPE, definition("PGPAY", null));
        definitions.put(LONG_TYPE, definition("ABCDEFGHIJK", null));
        definitions.put(TEN_TYPE, definition("ABCDEFGHIJ", null));
        definitions.put(BLANK_LIBRA_TYPE, definition("BLANKLIBRA", "  "));
        when(referenceData.findResultDefinition(any(), any())).thenAnswer(inv -> Optional.ofNullable(definitions.get(inv.<UUID>getArgument(0))));
    }

    private static ResultDefinition definition(final String shortCode, final String libraCode) {
        return new ResultDefinition(shortCode, libraCode, null, null, List.of());
    }

    @Test
    void results_should_be_gathered_from_offence_defendant_case_and_hearing_levels() {
        final HearingResultedEvent event = withResults(List.of(result(SC_TYPE)), List.of(result(WC_TYPE)), List.of(result(TFOUT_TYPE)));

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.cpShortCodes()).containsExactly("SC", "WC", "TFOUT");
        assertThat(codes.gobCodes()).containsExactly("SC", "DW", "TFOOUT");
    }

    // R21: the resultCode sent is the result definition's libraCode, not a hardcoded rename table
    @Test
    void libra_code_should_be_sent_when_reference_data_has_one() {
        final HearingResultedEvent event = withResults(List.of(result(WC_TYPE), result(TFOUT_TYPE), result(WWDN_TYPE)), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes())
                .containsExactly("DW", "TFOOUT", "WDN");
    }

    // R21: no libraCode (null) in reference data falls back to the CP shortCode
    @Test
    void missing_libra_code_should_fall_back_to_the_short_code() {
        final HearingResultedEvent event = withResults(List.of(result(SC_TYPE)), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("SC");
    }

    // R21: a blank (not null) libraCode also falls back to the CP shortCode
    @Test
    void blank_libra_code_should_fall_back_to_the_short_code() {
        final HearingResultedEvent event = withResults(List.of(result(BLANK_LIBRA_TYPE)), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("BLANKLIBRA");
    }

    @Test
    void bpocrfsd_should_be_kept_as_a_distinct_code() {
        final HearingResultedEvent event = withResults(List.of(result(BPOCRFSD_TYPE)), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("BPOCRFSD");
    }

    @Test
    // feature 003 FR-010 (2026-10-22, agreed with GOB/Libra): every code is sent, also codes GOB did not use before
    void codes_outside_the_old_gob_list_should_be_sent() {
        final HearingResultedEvent event = withResults(List.of(result(SC_TYPE), result(PGPAY_TYPE)), List.of(), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).containsExactly("SC", "PGPAY");
        assertThat(codes.droppedCodes()).isEmpty();
        assertThat(codes.cpShortCodes()).containsExactly("SC", "PGPAY");
    }

    // the contract allows 10 characters; a longer code is never truncated (constitution VI): left out and reported
    @Test
    void code_longer_than_the_contract_allows_should_be_dropped_and_reported() {
        final HearingResultedEvent event = withResults(List.of(result(SC_TYPE), result(LONG_TYPE)), List.of(), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).containsExactly("SC");
        assertThat(codes.droppedCodes()).containsExactly("longer-than-10:ABCDEFGHIJK");
    }

    @Test
    void code_of_exactly_ten_characters_should_be_sent() {
        final HearingResultedEvent event = withResults(List.of(result(TEN_TYPE)), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("ABCDEFGHIJ");
    }

    @Test
    void duplicate_codes_should_be_collapsed() {
        final HearingResultedEvent event = withResults(List.of(result(SC_TYPE), result(SC_TYPE)), List.of(result(SC_TYPE)), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).containsExactly("SC");
        assertThat(codes.cpShortCodes()).containsExactly("SC");
    }

    @Test
    void unknown_result_definition_should_be_dropped_and_reported() {
        final HearingResultedEvent event = withResults(List.of(result(UNKNOWN_TYPE), result(SC_TYPE)), List.of(), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).containsExactly("SC");
        assertThat(codes.droppedCodes()).containsExactly("unknown-result-definition:" + UNKNOWN_TYPE);
    }

    @Test
    void lookup_should_fall_back_to_hearing_day_when_ordered_date_is_missing() {
        final HearingResultedEvent.JudicialResult undated =
                new HearingResultedEvent.JudicialResult(UUID.randomUUID(), SC_TYPE, "label", null, List.of(), null, null, null);
        final HearingResultedEvent event = withResults(List.of(undated), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("SC");
        verify(referenceData).findResultDefinition(SC_TYPE, LocalDate.parse("2026-05-03")); // the event's hearingDay
    }

    // a later payload repeats earlier days' results: each is looked up on its own ordered date, not the share's hearing day
    @Test
    void lookup_should_use_the_ordered_date_of_the_result() {
        final HearingResultedEvent.JudicialResult earlier =
                new HearingResultedEvent.JudicialResult(UUID.randomUUID(), SC_TYPE, "label", LocalDate.parse("2026-04-20"), List.of(), null, null, null);
        final HearingResultedEvent event = withResults(List.of(earlier), List.of(), List.of());

        assertThat(resolver.resolve(event, defendantOf(event)).gobCodes()).containsExactly("SC");
        verify(referenceData).findResultDefinition(SC_TYPE, LocalDate.parse("2026-04-20"));
    }

    // W9: a hearing-level result carrying no ids must not be counted for a defendant that also lacks one
    @Test
    void hearing_level_result_should_not_match_on_two_missing_ids() {
        final HearingResultedEvent base = withResults(List.of(result(SC_TYPE)), List.of(), List.of());
        final HearingResultedEvent.Defendant d = defendantOf(base);
        final HearingResultedEvent.Defendant noMasterId = new HearingResultedEvent.Defendant(d.id(), null,
                d.prosecutionAuthorityReference(), d.personDefendant(), d.legalEntityDefendant(),
                d.defendantCaseJudicialResults(), d.offences());
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final HearingResultedEvent event = new HearingResultedEvent(new HearingResultedEvent.Hearing(base.hearing().id(),
                base.hearing().courtCentre(),
                List.of(new HearingResultedEvent.ProsecutionCase(pc.id(), pc.prosecutionCaseIdentifier(), List.of(noMasterId))),
                List.of(new HearingResultedEvent.DefendantJudicialResult(null, UUID.randomUUID(), result(WC_TYPE))),
                base.hearing().courtApplications()), base.isReshare(), base.sharedTime(), base.hearingDay());

        assertThat(resolver.resolve(event, noMasterId).cpShortCodes()).containsExactly("SC");
    }

    // R16: a hearing-level result is the defendant's when CP populated only the defendant id; another defendant's is not
    @Test
    void hearing_level_result_should_match_by_defendant_id_and_never_take_another_defendants_result() {
        final HearingResultedEvent base = withResults(List.of(result(SC_TYPE)), List.of(), List.of());
        final HearingResultedEvent.Defendant d = defendantOf(base);
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final HearingResultedEvent event = new HearingResultedEvent(new HearingResultedEvent.Hearing(base.hearing().id(),
                base.hearing().courtCentre(), base.hearing().prosecutionCases(),
                List.of(new HearingResultedEvent.DefendantJudicialResult(null, d.id(), result(WC_TYPE)),
                        new HearingResultedEvent.DefendantJudicialResult(UUID.randomUUID(), UUID.randomUUID(), result(TFOUT_TYPE))),
                base.hearing().courtApplications()), base.isReshare(), base.sharedTime(), base.hearingDay());

        assertThat(resolver.resolve(event, pc.defendants().getFirst()).gobCodes()).containsExactly("SC", "DW");
    }

    // a result without a result type cannot be looked up: it is left out without asking reference data
    @Test
    void result_without_a_result_type_should_be_ignored_without_a_lookup() {
        final HearingResultedEvent.JudicialResult untyped =
                new HearingResultedEvent.JudicialResult(UUID.randomUUID(), null, "label", LocalDate.parse("2026-05-03"), List.of(), null, null, null);
        final HearingResultedEvent event = withResults(List.of(untyped, result(SC_TYPE)), List.of(), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).containsExactly("SC");
        assertThat(codes.droppedCodes()).isEmpty();
        assertThat(codes.results()).hasSize(1);
        verify(referenceData, never()).findResultDefinition(isNull(), any());
    }

    // no results at any level: nothing to send and nothing dropped (the processor records SKIPPED_NO_RESULT_CODE)
    @Test
    void defendant_without_results_should_give_no_codes() {
        final HearingResultedEvent event = withResults(List.of(), List.of(), List.of());

        final ResolvedCodes codes = resolver.resolve(event, defendantOf(event));

        assertThat(codes.gobCodes()).isEmpty();
        assertThat(codes.droppedCodes()).isEmpty();
        verifyNoInteractions(referenceData);
    }

    // feature 002 T045: each result keeps its offence (or none), ids, codes and adjournment marker; CIMD-4668: and its next hearing
    @Test
    void each_result_should_keep_its_offence_ids_codes_adjournment_marker_and_next_hearing() {
        final HearingResultedEvent.NextHearing nextHearing = new HearingResultedEvent.NextHearing(Instant.parse("2026-05-10T09:00:00Z"),
                new HearingResultedEvent.NextHearingCourtCentre("B01LY00", "B01LY01"), null);
        final HearingResultedEvent.JudicialResult adjournment = new HearingResultedEvent.JudicialResult(UUID.randomUUID(), PGPAY_TYPE,
                "next hearing", LocalDate.parse("2026-05-03"), List.of(), null, nextHearing, null);
        final HearingResultedEvent.JudicialResult offenceResult = result(SC_TYPE);
        final HearingResultedEvent.JudicialResult caseResult = result(WC_TYPE);
        final HearingResultedEvent event = withResults(List.of(offenceResult, adjournment), List.of(caseResult), List.of());
        final UUID offenceId = defendantOf(event).offences().getFirst().id();

        final List<ResolvedResult> results = resolver.resolve(event, defendantOf(event)).results();

        assertThat(results).containsExactly(
                new ResolvedResult(offenceId, offenceResult.judicialResultId(), SC_TYPE, "SC", "SC", false,
                        LocalDate.parse("2026-05-03")),
                new ResolvedResult(offenceId, adjournment.judicialResultId(), PGPAY_TYPE, "PGPAY", "PGPAY", true, LocalDate.parse("2026-05-03"),
                        List.of(), nextHearing),
                new ResolvedResult(null, caseResult.judicialResultId(), WC_TYPE, "WC", "DW", false, LocalDate.parse("2026-05-03")));
    }

    // review 2026-11-18 (FR-014): a logged result never shows prompt values
    @Test
    void to_string_should_not_contain_prompt_values() {
        final ResolvedResult result = new ResolvedResult(null, UUID.randomUUID(), SC_TYPE, "INSTL", "INSTL", false, LocalDate.parse("2026-05-03"),
                List.of(new HearingResultedEvent.JudicialResultPrompt("test-ref", "amount", "487.13")));

        assertThat(result.toString()).contains("prompts=1").doesNotContain("487.13", "test-ref");
        assertThat(result.withNextHearing(new HearingResultedEvent.NextHearing(Instant.parse("2031-02-14T10:00:00Z"),
                new HearingResultedEvent.NextHearingCourtCentre("B01LY00", "B01LY01"), null)).toString())
                .contains("nextHearing=true").doesNotContain("2031", "B01LY0");
    }

    // feature 004 T005: each result carries its prompts (CIMD-4251), empty when the event has none
    @Test
    void each_result_should_carry_its_prompts() {
        final List<HearingResultedEvent.JudicialResultPrompt> prompts = List.of(
                new HearingResultedEvent.JudicialResultPrompt("test-ref-a", "label a", "value a"),
                new HearingResultedEvent.JudicialResultPrompt("test-ref-b", "label b", "value b"));
        final HearingResultedEvent.JudicialResult withPrompts = new HearingResultedEvent.JudicialResult(UUID.randomUUID(), SC_TYPE,
                "sc", LocalDate.parse("2026-05-03"), prompts, null, null, null);
        final HearingResultedEvent.JudicialResult caseWithPrompts = new HearingResultedEvent.JudicialResult(UUID.randomUUID(), WC_TYPE,
                "wc", LocalDate.parse("2026-05-03"), prompts, null, null, null);
        final HearingResultedEvent.JudicialResult noPrompts = new HearingResultedEvent.JudicialResult(UUID.randomUUID(), PGPAY_TYPE,
                "pgpay", LocalDate.parse("2026-05-03"), null, null, null, null);
        final HearingResultedEvent event = withResults(List.of(withPrompts, noPrompts), List.of(caseWithPrompts), List.of());

        final List<ResolvedResult> results = resolver.resolve(event, defendantOf(event)).results();

        assertThat(results).extracting(ResolvedResult::prompts).containsExactly(prompts, List.of(), prompts);
    }
}
