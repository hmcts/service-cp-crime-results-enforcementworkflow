package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CIMD-4831 confirmed {@code enforcement_area}'s real contract: {@link EnforcementAreaClient} now delegates to
 * {@link ReferenceDataClient#findEnforcementAreaDetails}, the same lookup CIMD-4640 already uses, reading its
 * {@code email} field - not a separate {@code /internal/{divisionCode}} path or {@code teamEmail} field.
 */
class EnforcementAreaClientTest {

    private final ReferenceDataClient referenceDataClient = mock(ReferenceDataClient.class);
    private final EnforcementAreaClient client = new EnforcementAreaClient(referenceDataClient);

    @Test
    void should_return_the_enforcement_area_s_email_as_the_team_inbox() {
        when(referenceDataClient.findEnforcementAreaDetails(10)).thenReturn(Optional.of(details("team@example.gov.uk")));

        assertThat(client.findTeamInbox(10)).contains(new TeamInbox("team@example.gov.uk"));
    }

    @Test
    void no_enforcement_area_should_return_empty() {
        when(referenceDataClient.findEnforcementAreaDetails(10)).thenReturn(Optional.empty());

        assertThat(client.findTeamInbox(10)).isEmpty();
    }

    @Test
    void an_enforcement_area_with_no_email_should_return_empty() {
        when(referenceDataClient.findEnforcementAreaDetails(10)).thenReturn(Optional.of(details(null)));

        assertThat(client.findTeamInbox(10)).isEmpty();
    }

    @Test
    void an_enforcement_area_with_a_blank_email_should_return_empty() {
        when(referenceDataClient.findEnforcementAreaDetails(10)).thenReturn(Optional.of(details(" ")));

        assertThat(client.findTeamInbox(10)).isEmpty();
    }

    @Test
    void reference_data_unavailable_should_propagate() {
        when(referenceDataClient.findEnforcementAreaDetails(10)).thenThrow(new EnforcementAreaUnavailableException(
                "accountDivisionCode", new RuntimeException("HTTP 503")));

        assertThatThrownBy(() -> client.findTeamInbox(10)).isInstanceOf(EnforcementAreaUnavailableException.class);
    }

    private static EnforcementAreaDetails details(final String email) {
        return new EnforcementAreaDetails(email, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
