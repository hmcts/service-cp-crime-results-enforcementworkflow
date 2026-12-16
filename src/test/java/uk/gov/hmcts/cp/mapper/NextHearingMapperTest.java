package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ReferenceDataClient.CourtCentre;
import uk.gov.hmcts.cp.client.ReferenceDataClient.Courtroom;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearingCourtCentre;
import uk.gov.hmcts.cp.openapi.model.EnforcementDetails;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** CIMD-4668 (CIMD-4252): the next hearing an enforcement next-hearing result is sent with fills GOB's enforcement block. */
@ExtendWith(OutputCaptureExtension.class)
class NextHearingMapperTest {

    private static final Instant TEN_AM = Instant.parse("2031-02-14T10:00:00Z");

    private static final String COURTHOUSE = "City Magistrates' Court";
    private static final UUID ROOM_ID = UUID.fromString("9e4932f7-97b2-3010-b942-ddd2624e4dd8");
    private static final CourtCentre CENTRE = new CourtCentre(UUID.randomUUID(), "B01CC00",
            List.of(new Courtroom(UUID.randomUUID(), "Courtroom 02"), new Courtroom(ROOM_ID, "Courtroom 01")));

    private final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
    private final HearingResultProperties properties = new HearingResultProperties();
    private final NextHearingMapper mapper = new NextHearingMapper(properties, new NextHearingPromptResolver(properties, referenceData));

    // AC1-AC3: date and the courtroom's OU code; no reason (AC2, AC3, AC6)
    @Test
    void next_hearing_should_send_its_date_and_the_courtrooms_ou_code() {
        final EnforcementDetails enforcement = apply(result("SUMM", hearing(TEN_AM, "B01LY00", "B01LY01", "Adjourned for summons")));

        assertThat(enforcement.getNextHearingDate()).isEqualTo(LocalDate.of(2031, 2, 14));
        assertThat(enforcement.getNextHearingCourtCode()).isEqualTo("B01LY01");
        assertThat(enforcement.getNextHearingReason()).isNull();
        assertThat(enforcement.getPrisonSentenceIndicator()).isEqualTo(EnforcementDetails.PrisonSentenceIndicatorEnum.N);
    }

    // AC4: no courtroom, so the court centre's OU code ending 00
    @Test
    void next_hearing_without_a_courtroom_should_send_the_court_centre_code() {
        assertThat(apply(result("BWTD", hearing(TEN_AM, "B01LY00", null, null))).getNextHearingCourtCode()).isEqualTo("B01LY00");
        assertThat(apply(result("BWTD", hearing(TEN_AM, "B01LY00", " ", null))).getNextHearingCourtCode()).isEqualTo("B01LY00");
    }

    // a code is never truncated: an over-long courtroom code falls back to the court centre's
    @Test
    void over_long_courtroom_code_should_fall_back_to_the_court_centre_code() {
        assertThat(apply(result("CWN", hearing(TEN_AM, "B01LY00", "B01LY0101", null))).getNextHearingCourtCode()).isEqualTo("B01LY00");
    }

    // listedStartDateTime is UTC: 23:30 UTC in British Summer Time is the next UK day
    @Test
    void next_hearing_date_should_be_the_uk_date() {
        final EnforcementDetails enforcement = apply(result("AEC", hearing(Instant.parse("2031-06-30T23:30:00Z"), "B01LY00", null, null)));

        assertThat(enforcement.getNextHearingDate()).isEqualTo(LocalDate.of(2031, 7, 1));
    }

    @Test
    void no_next_hearing_should_leave_the_fields_out(final CapturedOutput output) {
        final EnforcementDetails enforcement = apply(result("SC", null));

        assertThat(enforcement.getNextHearingDate()).isNull();
        assertThat(enforcement.getNextHearingCourtCode()).isNull();
        assertThat(output).doesNotContain("Next hearing");
    }

    // GOB needs date and court together: neither is sent without a usable court code, and nothing of it is logged
    @Test
    void next_hearing_without_a_usable_court_code_should_send_neither_field(final CapturedOutput output) {
        final EnforcementDetails enforcement = apply(result("SUMM", hearing(TEN_AM, "B01LY0000", null, null)));

        assertThat(enforcement.getNextHearingDate()).isNull();
        assertThat(enforcement.getNextHearingCourtCode()).isNull();
        assertThat(output).contains("Next hearing has no court code").doesNotContain("B01LY0000").doesNotContain("2031");
    }

    @Test
    void next_hearing_without_a_court_centre_or_date_should_send_neither_field(final CapturedOutput output) {
        assertThat(apply(result("SUMM", hearing(TEN_AM, null, null, null))).getNextHearingDate()).isNull();
        assertThat(apply(result("SUMM", new NextHearing(TEN_AM, null, null))).getNextHearingDate()).isNull();
        assertThat(apply(result("SUMM", hearing(null, "B01LY00", null, null))).getNextHearingCourtCode()).isNull();
        assertThat(output).contains("Next hearing has no listed start date");
    }

    // several next hearings in one request: the earliest
    @Test
    void several_next_hearings_should_send_the_earliest() {
        final EnforcementDetails enforcement = apply(result("CWN", hearing(TEN_AM.plusSeconds(86_400), "B01LY00", "B01LY02", null)),
                result("SUMM", hearing(TEN_AM, "B01LY00", "B01LY01", null)));

        assertThat(enforcement.getNextHearingDate()).isEqualTo(LocalDate.of(2031, 2, 14));
        assertThat(enforcement.getNextHearingCourtCode()).isEqualTo("B01LY01");
    }

    private EnforcementDetails apply(final ResolvedResult... results) {
        return mapper.apply(new EnforcementDetails().prisonSentenceIndicator(EnforcementDetails.PrisonSentenceIndicatorEnum.N),
                ResolvedCodes.fromResults(Arrays.asList(results), List.of()));
    }

    private static NextHearing hearing(final Instant start, final String code, final String courtHearingLocation, final String reason) {
        return new NextHearing(start, new NextHearingCourtCentre(code, courtHearingLocation), reason);
    }

    private static ResolvedResult result(final String code, final NextHearing hearing) {
        return new ResolvedResult(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), code, code, hearing != null,
                LocalDate.of(2031, 1, 10), List.of(), hearing);
    }

    // CIMD-4668 (real BWTD payload, 2026-12-16): BWTD has no nextHearing; its bail hearing is in its own prompts
    @Test
    void bwtd_without_a_next_hearing_should_send_its_prompted_date_and_courtroom_ou_code() {
        when(referenceData.findCourtCentreByName(COURTHOUSE)).thenReturn(Optional.of(CENTRE));
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.of("B01CC01"));

        final EnforcementDetails enforcement = apply(prompted("BWTD", "17/12/2026", COURTHOUSE, "courtroom 01"));

        assertThat(enforcement.getNextHearingDate()).isEqualTo(LocalDate.of(2026, 12, 17));
        assertThat(enforcement.getNextHearingCourtCode()).isEqualTo("B01CC01");
        assertThat(enforcement.getNextHearingReason()).isNull();
    }

    // AC4: no courtroom named, a courtroom the centre does not have, or one without an OU code: the court centre's code
    @Test
    void prompted_next_hearing_without_a_usable_courtroom_should_send_the_court_centre_code() {
        when(referenceData.findCourtCentreByName(COURTHOUSE)).thenReturn(Optional.of(CENTRE));
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.empty());

        assertThat(apply(prompted("BWTD", "17/12/2026", COURTHOUSE, null)).getNextHearingCourtCode()).isEqualTo("B01CC00");
        assertThat(apply(prompted("BWTD", "17/12/2026", COURTHOUSE, "Courtroom 09")).getNextHearingCourtCode()).isEqualTo("B01CC00");
        assertThat(apply(prompted("BWTD", "17/12/2026", COURTHOUSE, "Courtroom 01")).getNextHearingCourtCode()).isEqualTo("B01CC00");
    }

    // nothing is guessed: no court centre for the name, or no usable date, sends neither field; no value is logged
    @Test
    void prompted_next_hearing_without_a_known_courthouse_or_a_usable_date_should_send_neither_field(final CapturedOutput output) {
        when(referenceData.findCourtCentreByName(any())).thenReturn(Optional.empty());

        assertThat(apply(prompted("BWTD", "17/12/2026", COURTHOUSE, "Courtroom 01")).getNextHearingDate()).isNull();
        assertThat(apply(prompted("BWTD", "2026-13-45", COURTHOUSE, null)).getNextHearingCourtCode()).isNull();
        assertThat(apply(prompted("BWTD", null, COURTHOUSE, null)).getNextHearingCourtCode()).isNull();
        assertThat(output).contains("courthouse is not in reference data").contains("no usable next hearing date prompt")
                .doesNotContain("City Magistrates").doesNotContain("17/12/2026");
    }

    // a nextHearing object always wins over the prompts, and a result that takes no next hearing never reads them
    @Test
    void next_hearing_object_or_a_non_next_hearing_result_should_not_read_the_prompts() {
        final ResolvedResult withBoth = new ResolvedResult(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "BWTD", "BWTD",
                true, LocalDate.of(2031, 1, 10), prompts("17/12/2026", COURTHOUSE, null), hearing(TEN_AM, "B01LY00", null, null));

        assertThat(apply(withBoth).getNextHearingDate()).isEqualTo(LocalDate.of(2031, 2, 14));
        assertThat(apply(prompted("NBWT", "17/12/2026", COURTHOUSE, null)).getNextHearingDate()).isNull();
        verifyNoInteractions(referenceData);
    }

    // CP's ISO form of a date is read too
    @Test
    void prompted_iso_date_should_be_read() {
        when(referenceData.findCourtCentreByName(COURTHOUSE)).thenReturn(Optional.of(CENTRE));

        assertThat(apply(prompted("AEC", "2026-12-17", COURTHOUSE, null)).getNextHearingDate()).isEqualTo(LocalDate.of(2026, 12, 17));
    }

    private static ResolvedResult prompted(final String code, final String date, final String courthouse, final String room) {
        return new ResolvedResult(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), code, code, false,
                LocalDate.of(2026, 12, 16), prompts(date, courthouse, room), null);
    }

    private static List<JudicialResultPrompt> prompts(final String date, final String courthouse, final String room) {
        return java.util.stream.Stream.of(new JudicialResultPrompt("HDATE", "Date of hearing", date),
                        new JudicialResultPrompt("timeOfHearing", "Time of hearing", "11:30"),
                        new JudicialResultPrompt("HCROOM", "Courtroom", room),
                        new JudicialResultPrompt("hCHOUSEOrganisationName", "Courthouse organisation name", courthouse),
                        new JudicialResultPrompt("enforcerCode", "Enforcer code", "Bail Warrant - Dated"))
                .filter(prompt -> prompt.value() != null).toList();
    }
}
