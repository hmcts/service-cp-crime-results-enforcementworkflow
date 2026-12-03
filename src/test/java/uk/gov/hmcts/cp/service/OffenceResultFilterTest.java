package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.entity.GobSentOffenceEntity;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearingCourtCentre;
import uk.gov.hmcts.cp.repository.GobSentOffenceRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Feature 002 FR-018, research R19/R20: each offence's final result, and each non-offence result, is sent once; CIMD-4668. */
class OffenceResultFilterTest {

    private static final UUID CASE_ID = UUID.randomUUID();
    private static final LocalDate DAY_2 = LocalDate.parse("2026-05-10");
    private static final LocalDate DAY_1 = LocalDate.parse("2026-05-03");
    private static final UUID OFFENCE_1 = UUID.randomUUID();
    private static final UUID OFFENCE_2 = UUID.randomUUID();
    private static final NextHearing HEARING = new NextHearing(Instant.parse("2026-05-17T09:00:00Z"),
            new NextHearingCourtCentre("B01LY00", "B01LY01"), "");

    private final GobSentOffenceRepository repository = mock(GobSentOffenceRepository.class);
    private final OffenceResultFilter filter = new OffenceResultFilter(repository, new HearingResultProperties());

    @Test
    void offence_already_sent_should_be_dropped_with_all_its_results_even_when_repeated() {
        sentOffences(OFFENCE_1);
        final ResolvedCodes codes = codes(sc(OFFENCE_1, DAY_1), result(OFFENCE_2, "DW", "DW", false, DAY_2));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("DW");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_2));
        assertThat(result.offencesAlreadySent()).isEqualTo(1);
    }

    @Test
    void offence_adjourned_in_this_share_should_not_be_sent_even_with_a_gob_code() {
        final ResolvedCodes codes = codes(sc(OFFENCE_1, DAY_1), result(OFFENCE_2, "COLLO", "COLLO", false, DAY_1),
                result(OFFENCE_2, "NEXH", null, true, DAY_1));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("SC");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_1));
        assertThat(result.offencesAdjourned()).isEqualTo(1);
    }

    @Test
    void adjournment_code_without_marker_should_also_adjourn_the_offence() {
        final ResolvedCodes codes = codes(result(OFFENCE_2, "ADJNN", "ADJNN", false, DAY_1));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes);

        assertThat(result.nothingToSend()).isTrue();
        assertThat(result.sentItems()).isEmpty();
    }

    // an earlier day's adjournment repeated in this payload does not stop the final result; the adjournment itself is never sent
    @Test
    void earlier_adjournment_repeated_in_the_payload_should_not_stop_the_final_result() {
        final ResolvedCodes codes = codes(result(OFFENCE_2, "ADJNN", "ADJNN", false, DAY_1),
                result(OFFENCE_2, "WC", "DW", false, DAY_2));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("DW");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_2));
    }

    // payloads repeat earlier days' results (research F16): an offence adjourned on day 1 and not resulted since stays adjourned
    @Test
    void offence_adjourned_on_an_earlier_day_and_not_resulted_since_should_not_be_sent() {
        final ResolvedCodes codes = codes(sc(OFFENCE_1, DAY_2), result(OFFENCE_2, "SUMM", "SUMM", false, DAY_1),
                result(OFFENCE_2, "NEXH", null, true, DAY_1));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("SC");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_1));
        assertThat(result.offencesAdjourned()).isEqualTo(1);
    }

    @Test
    void offence_adjourned_again_on_a_later_day_should_not_be_sent() {
        final ResolvedCodes codes = codes(result(OFFENCE_2, "SUMM", "SUMM", false, DAY_1),
                result(OFFENCE_2, "NEXH", null, true, DAY_1), result(OFFENCE_2, "ADJNN", "ADJNN", false, DAY_2));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.nothingToSend()).isTrue();
        assertThat(result.offencesAdjourned()).isEqualTo(1);
    }

    // a result without an ordered date counts as ordered on the share's hearing day, whichever side of the adjournment it is
    @Test
    void result_without_an_ordered_date_should_count_as_ordered_on_the_hearing_day() {
        final ResolvedCodes codes = codes(result(OFFENCE_1, "NEXH", null, true, DAY_1), result(OFFENCE_1, "WC", "DW", false, null),
                sc(OFFENCE_2, DAY_1), result(OFFENCE_2, "NEXH", null, true, null));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("DW");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_1));
        assertThat(result.offencesAdjourned()).isEqualTo(1);
    }

    @Test
    void offence_without_a_gob_code_should_not_be_recorded_as_sent() {
        final ResolvedCodes codes = codes(sc(OFFENCE_1, DAY_1), result(OFFENCE_2, "PGPAY", null, false, DAY_1));

        assertThat(filter.filter(CASE_ID, DAY_1, codes).sentItems()).containsExactly(SentItem.offence(OFFENCE_1));
    }

    @Test
    void non_offence_result_should_be_sent_once_by_judicial_result_id() {
        final ResolvedResult collectionOrder = result(null, "COLLO", "COLLO", false, DAY_1);
        when(repository.findByCaseIdAndJudicialResultIdIn(eq(CASE_ID), any())).thenReturn(List.of());
        final OffenceFilterResult first = filter.filter(CASE_ID, DAY_1, codes(collectionOrder));

        when(repository.findByCaseIdAndJudicialResultIdIn(eq(CASE_ID), any())).thenReturn(List.of(sent(null, collectionOrder.judicialResultId())));
        final OffenceFilterResult again = filter.filter(CASE_ID, DAY_2, codes(collectionOrder));

        assertThat(first.sentItems()).containsExactly(SentItem.judicialResult(collectionOrder.judicialResultId()));
        assertThat(again.nothingToSend()).isTrue();
        assertThat(again.resultsAlreadySent()).isEqualTo(1);
    }

    // an adjournment not attached to an offence is never sent, and never recorded as sent
    @Test
    void non_offence_adjournment_should_never_be_sent() {
        final ResolvedResult collectionOrder = result(null, "COLLO", "COLLO", false, DAY_1);
        final ResolvedResult adjournment = result(null, "ADJNN", "ADJNN", false, DAY_1);
        when(repository.findByCaseIdAndJudicialResultIdIn(eq(CASE_ID), any())).thenReturn(List.of());

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes(collectionOrder, adjournment));

        assertThat(result.toSend().gobCodes()).containsExactly("COLLO");
        assertThat(result.sentItems()).containsExactly(SentItem.judicialResult(collectionOrder.judicialResultId()));
    }

    // R20: a non-offence result is tracked by its judicialResultId, and only when it carries a code to send (since feature 003
    // FR-010 a null code means unknown or too long, e.g. a result reference data does not know)
    @Test
    void non_offence_result_without_judicial_result_id_or_gob_code_should_be_sent_but_not_recorded() {
        final ResolvedResult untracked = new ResolvedResult(null, null, UUID.randomUUID(), "COLLO", "COLLO", false, DAY_1);
        final ResolvedResult notForGob = result(null, "PGPAY", null, false, DAY_1);
        when(repository.findByCaseIdAndJudicialResultIdIn(eq(CASE_ID), any())).thenReturn(List.of());

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes(untracked, notForGob));

        assertThat(result.toSend().results()).containsExactly(untracked, notForGob);
        assertThat(result.sentItems()).isEmpty();
    }

    // CIMD-4668 (CIMD-4252): SUMM carries the next hearing itself; its NHMC child is never sent; the offence is not recorded,
    // so its final result is sent later
    @Test
    void enforcement_next_hearing_result_should_be_sent_on_its_share_with_its_next_hearing() {
        final ResolvedResult summons = nextHearingResult(OFFENCE_2, "SUMM", DAY_1, HEARING);
        final ResolvedCodes codes = codes(sc(OFFENCE_1, DAY_1), summons, result(OFFENCE_2, "NHMC", "NHMC", false, DAY_1));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("SC", "SUMM");
        assertThat(result.toSend().results()).filteredOn(r -> "SUMM".equals(r.cpShortCode())).singleElement()
                .extracting(ResolvedResult::nextHearing).isEqualTo(HEARING);
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_1));
        assertThat(result.offencesAdjourned()).isZero();
    }

    // AEC and CWN: the next hearing sits on their NEXH child, which is not sent; the result is sent with the child's next hearing
    @Test
    void enforcement_next_hearing_result_should_take_the_next_hearing_of_its_child_result() {
        final ResolvedCodes codes = codes(result(OFFENCE_2, "AEC", "AEC", false, DAY_1),
                nextHearingResult(OFFENCE_2, "NEXH", DAY_1, HEARING));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes);

        assertThat(result.toSend().results()).singleElement().satisfies(r -> {
            assertThat(r.gobCode()).isEqualTo("AEC");
            assertThat(r.nextHearing()).isEqualTo(HEARING);
        });
        assertThat(result.sentItems()).isEmpty();
    }

    // a BWTD without a next hearing anywhere is still sent (as before CIMD-4668), without one
    @Test
    void enforcement_next_hearing_result_without_a_next_hearing_should_be_sent_without_one() {
        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes(result(OFFENCE_2, "BWTD", "BWTD", false, DAY_1)));

        assertThat(result.toSend().results()).singleElement().satisfies(r -> {
            assertThat(r.gobCode()).isEqualTo("BWTD");
            assertThat(r.nextHearing()).isNull();
        });
    }

    // another result of the same share, e.g. ACNOTE, is sent with it and records the offence, as any other result does
    @Test
    void other_result_sent_with_an_enforcement_next_hearing_result_should_record_the_offence() {
        final ResolvedCodes codes = codes(nextHearingResult(OFFENCE_2, "SUMM", DAY_1, HEARING),
                result(OFFENCE_2, "ACNOTE", "ACNOTE", false, DAY_1));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("SUMM", "ACNOTE");
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_2));
    }

    // payloads repeat earlier days' results (F16): day 1's SUMM is not sent again with the final result on day 2
    @Test
    void earlier_enforcement_next_hearing_result_should_not_be_sent_again_with_the_final_result() {
        final ResolvedCodes codes = codes(nextHearingResult(OFFENCE_2, "SUMM", DAY_1, HEARING),
                result(OFFENCE_2, "NHMC", "NHMC", false, DAY_1), result(OFFENCE_2, "CW", "CW", false, DAY_2));

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes);

        assertThat(result.toSend().gobCodes()).containsExactly("CW");
        assertThat(result.toSend().results()).allSatisfy(r -> assertThat(r.nextHearing()).isNull());
        assertThat(result.sentItems()).containsExactly(SentItem.offence(OFFENCE_2));
    }

    // a later share that only repeats day 1's SUMM: the offence is still adjourned, nothing is sent again
    @Test
    void earlier_enforcement_next_hearing_result_repeated_alone_should_keep_the_offence_adjourned() {
        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes(sc(OFFENCE_1, DAY_2),
                nextHearingResult(OFFENCE_2, "SUMM", DAY_1, HEARING)));

        assertThat(result.toSend().gobCodes()).containsExactly("SC");
        assertThat(result.offencesAdjourned()).isEqualTo(1);
    }

    @Test
    void non_offence_enforcement_next_hearing_result_should_be_sent_once_on_its_share() {
        final ResolvedResult summons = nextHearingResult(null, "SUMM", DAY_1, HEARING);
        when(repository.findByCaseIdAndJudicialResultIdIn(eq(CASE_ID), any())).thenReturn(List.of());

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_1, codes(summons));

        assertThat(result.toSend().gobCodes()).containsExactly("SUMM");
        assertThat(result.sentItems()).containsExactly(SentItem.judicialResult(summons.judicialResultId()));
    }

    @Test
    void everything_already_sent_should_leave_nothing_to_send() {
        sentOffences(OFFENCE_1, OFFENCE_2);

        final OffenceFilterResult result = filter.filter(CASE_ID, DAY_2, codes(sc(OFFENCE_1, DAY_1), sc(OFFENCE_2, DAY_1)));

        assertThat(result.nothingToSend()).isTrue();
        assertThat(result.summary()).isEqualTo("offences already sent 2, offences adjourned 0, other results already sent 0");
    }

    private void sentOffences(final UUID... offenceIds) {
        when(repository.findByCaseIdAndOffenceIdIn(eq(CASE_ID), any()))
                .thenReturn(Arrays.stream(offenceIds).map(id -> sent(id, null)).toList());
    }

    private static GobSentOffenceEntity sent(final UUID offenceId, final UUID judicialResultId) {
        final GobSentOffenceEntity entity = new GobSentOffenceEntity();
        entity.setOffenceId(offenceId);
        entity.setJudicialResultId(judicialResultId);
        return entity;
    }

    private static ResolvedResult sc(final UUID offenceId, final LocalDate orderedDate) {
        return result(offenceId, "SC", "SC", false, orderedDate);
    }

    private static ResolvedResult result(final UUID offenceId, final String shortCode, final String gobCode,
                                         final boolean adjournmentMarker, final LocalDate orderedDate) {
        return new ResolvedResult(offenceId, UUID.randomUUID(), UUID.randomUUID(), shortCode, gobCode, adjournmentMarker, orderedDate);
    }

    private static ResolvedResult nextHearingResult(final UUID offenceId, final String shortCode, final LocalDate orderedDate,
                                                    final NextHearing hearing) {
        return new ResolvedResult(offenceId, UUID.randomUUID(), UUID.randomUUID(), shortCode, shortCode, true, orderedDate, List.of(),
                hearing);
    }

    private static ResolvedCodes codes(final ResolvedResult... results) {
        return ResolvedCodes.fromResults(List.of(results), List.of());
    }
}
