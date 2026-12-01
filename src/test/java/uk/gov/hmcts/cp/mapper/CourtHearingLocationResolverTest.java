package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ReferenceDataUnavailableException;
import uk.gov.hmcts.cp.event.HearingResultedEvent.CourtCentre;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** CIMD-4667: courtHearingLocation is the courtroom's OU code, falling back to the court centre's. */
class CourtHearingLocationResolverTest {

    private static final UUID ROOM_ID = UUID.fromString("76ed7dea-2897-4f63-b1cb-67272423c382");

    private final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
    private final CourtHearingLocationResolver resolver = new CourtHearingLocationResolver(referenceData);

    @Test
    void should_use_the_courtrooms_ou_code() {
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.of("B01LY01"));

        assertThat(resolver.resolve(new CourtCentre("B01LY00", ROOM_ID, null))).isEqualTo("B01LY01");
    }

    @Test
    void should_use_the_court_centre_code_when_the_hearing_has_no_room() {
        assertThat(resolver.resolve(new CourtCentre("B01LY00"))).isEqualTo("B01LY00");
        verifyNoInteractions(referenceData);
    }

    @Test
    void should_use_the_court_centre_code_when_reference_data_has_no_mapping() {
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.empty());

        assertThat(resolver.resolve(new CourtCentre("B01LY00", ROOM_ID, null))).isEqualTo("B01LY00");
    }

    @Test
    void should_use_the_court_centre_code_when_the_courtroom_code_is_longer_than_gob_accepts() {
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.of("B01LY0101"));

        assertThat(resolver.resolve(new CourtCentre("B01LY00", ROOM_ID, null))).isEqualTo("B01LY00");
    }

    @Test
    void reference_data_failure_should_be_thrown_so_the_stage_is_retried() {
        when(referenceData.findCourtroomOuCode(ROOM_ID)).thenThrow(new ReferenceDataUnavailableException("down", null));

        assertThatThrownBy(() -> resolver.resolve(new CourtCentre("B01LY00", ROOM_ID, null)))
                .isInstanceOf(ReferenceDataUnavailableException.class);
    }
}
