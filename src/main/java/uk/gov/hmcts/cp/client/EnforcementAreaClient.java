package uk.gov.hmcts.cp.client;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Resolves the team inbox for a Division Code (feature 005, FR-003, CIMD-4543): the enforcement area's own
 * {@code email} (CIMD-4831 confirmed the contract - reference data has no separate {@code teamEmail} field, and no
 * {@code /enforcement-area/internal/{divisionCode}} path; both were this feature's own unconfirmed assumption,
 * {@code contracts/enforcement-area.md}, now replaced). Delegates to {@link ReferenceDataClient#findEnforcementAreaDetails},
 * the same {@code enforcement_area} lookup {@link ReferenceDataClient} already uses for CIMD-4640/CIMD-4831 - not a
 * separate target system or client. An enforcement area found with no (or a blank) email is treated the same as no
 * enforcement area at all: there is nothing to send to.
 */
@Component
@RequiredArgsConstructor
public class EnforcementAreaClient {

    private final ReferenceDataClient referenceDataClient;

    /** @throws EnforcementAreaUnavailableException when the lookup can't be answered (never a confirmed no-match) */
    public Optional<TeamInbox> findTeamInbox(final int divisionCode) {
        return referenceDataClient.findEnforcementAreaDetails(divisionCode)
                .map(EnforcementAreaDetails::email)
                .filter(email -> email != null && !email.isBlank())
                .map(TeamInbox::new);
    }
}
