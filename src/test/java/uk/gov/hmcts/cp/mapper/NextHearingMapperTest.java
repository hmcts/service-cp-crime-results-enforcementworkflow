package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearingCourtCentre;
import uk.gov.hmcts.cp.openapi.model.EnforcementDetails;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** CIMD-4668 (CIMD-4252): the next hearing an enforcement next-hearing result is sent with fills GOB's enforcement block. */
@ExtendWith(OutputCaptureExtension.class)
class NextHearingMapperTest {

    private static final Instant TEN_AM = Instant.parse("2031-02-14T10:00:00Z");

    private final NextHearingMapper mapper = new NextHearingMapper();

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
}
