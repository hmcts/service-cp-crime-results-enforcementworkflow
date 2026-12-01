package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.event.HearingResultedEvent.CourtCentre;

import java.util.Optional;

/**
 * GOB's {@code courtHearingLocation} (CIMD-4667): the OU code of the courtroom the hearing sat in (e.g. {@code B01LY01}),
 * falling back to the court centre's own OU code (e.g. {@code B01LY00}) when the hearing has no room, or reference data
 * has no usable mapping for it - the same rule as the enforcement gateway's hearing confirmation, Progression and Results.
 * A reference data failure is thrown ({@code ReferenceDataUnavailableException}), so the stage is retried rather than
 * sending the court centre's code by mistake.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CourtHearingLocationResolver {

    /* default */ static final int COURT_HEARING_LOCATION_MAX = 7;

    private final ReferenceDataClient referenceDataClient;

    public String resolve(final CourtCentre courtCentre) {
        final String location;
        if (courtCentre.roomId() == null) {
            location = courtCentre.code();
        } else {
            final Optional<String> courtroomOuCode = referenceDataClient.findCourtroomOuCode(courtCentre.roomId())
                    .filter(code -> code.length() <= COURT_HEARING_LOCATION_MAX);
            location = courtroomOuCode.orElse(courtCentre.code());
            if (courtroomOuCode.isEmpty()) {
                log.warn("No usable OU code for courtroom {}: courtHearingLocation falls back to the court centre code {}",
                        courtCentre.roomId(), location);
            }
        }
        return location;
    }
}
