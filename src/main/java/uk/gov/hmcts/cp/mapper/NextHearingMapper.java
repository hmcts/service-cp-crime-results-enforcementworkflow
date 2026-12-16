package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearingCourtCentre;
import uk.gov.hmcts.cp.openapi.model.EnforcementDetails;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.time.ZoneId;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

/**
 * GOB's {@code enforcement.nextHearingDate} and {@code nextHearingCourtCode} (CIMD-4668, CIMD-4252), from the next hearing an
 * enforcement next-hearing result (AEC, BWTD, SUMM, CWN) is sent with ({@code OffenceResultFilter}):
 * <ul>
 *   <li>the date is the UK date of {@code listedStartDateTime} (a UTC instant);</li>
 *   <li>the court code is the courtroom's OU code ({@code courtHearingLocation}, e.g. {@code B01LY01}), or the court
 *       centre's ({@code code}, e.g. {@code B01LY00}) when the hearing has no room (AC4) - the same rule as
 *       {@code courtHearingLocation} (CIMD-4667);</li>
 *   <li>{@code nextHearingReason} is not sent (AC2, AC3, AC6).</li>
 * </ul>
 * A next hearing result without a {@code nextHearing} (BWTD holds its bail hearing in its own prompts) has it read from
 * those prompts by {@link NextHearingPromptResolver}; a {@code nextHearing}, when present, is always used first.
 * GOB needs both fields together, so neither is sent when either cannot be (no date, or no court code of at most 7
 * characters: a code is never truncated). When several results are sent with a next hearing, the earliest one is used.
 * Dates and court codes are never logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NextHearingMapper {

    private static final int COURT_CODE_MAX = 7;
    private static final ZoneId UK = ZoneId.of("Europe/London");

    private final HearingResultProperties properties;
    private final NextHearingPromptResolver promptResolver;

    public EnforcementDetails apply(final EnforcementDetails enforcement, final ResolvedCodes codes) {
        codes.results().stream().map(this::nextHearingOf).filter(Objects::nonNull)
                .filter(hearing -> hearing.listedStartDateTime() != null)
                .min(Comparator.comparing(NextHearing::listedStartDateTime))
                .ifPresentOrElse(hearing -> courtCode(hearing.courtCentre()).ifPresentOrElse(
                        code -> enforcement.nextHearingDate(hearing.listedStartDateTime().atZone(UK).toLocalDate()).nextHearingCourtCode(code),
                        () -> log.warn("Next hearing has no court code of at most {} characters: next hearing not sent to GOB",
                                COURT_CODE_MAX)),
                        () -> logMissingDate(codes));
        return enforcement;
    }

    private NextHearing nextHearingOf(final ResolvedResult result) {
        final NextHearing hearing;
        if (result.nextHearing() != null) {
            hearing = result.nextHearing();
        } else if (result.cpShortCode() != null && properties.getNextHearingResultCodes().contains(result.cpShortCode())) {
            hearing = promptResolver.resolve(result).orElse(null);
        } else {
            hearing = null;
        }
        return hearing;
    }

    private static void logMissingDate(final ResolvedCodes codes) {
        if (codes.results().stream().anyMatch(result -> result.nextHearing() != null)) {
            log.warn("Next hearing has no listed start date: next hearing not sent to GOB");
        }
    }

    private static Optional<String> courtCode(final NextHearingCourtCentre courtCentre) {
        return Optional.ofNullable(courtCentre)
                .flatMap(centre -> usable(centre.courtHearingLocation()).or(() -> usable(centre.code())));
    }

    private static Optional<String> usable(final String code) {
        return Optional.ofNullable(code).filter(value -> !value.isBlank() && value.length() <= COURT_CODE_MAX);
    }
}
