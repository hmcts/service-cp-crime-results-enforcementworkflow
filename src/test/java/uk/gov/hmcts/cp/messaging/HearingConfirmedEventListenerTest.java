package uk.gov.hmcts.cp.messaging;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.ObjectMapper;
import uk.gov.hmcts.cp.event.ConfirmedHearingEvent;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 007: the enforcement gateway's {@code HearingAllocationEventListenerTest}, copied with its cases and expectations,
 * renamed with the listener (only the received-event log line now says "Hearing confirmed event received"), plus
 * added edge cases below.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class HearingConfirmedEventListenerTest {

    private static final UUID HEARING_ID = UUID.fromString("7a2e9c41-0000-4000-8000-0000000000a1");
    private static final String INNER_HEARING_JSON =
            "\"id\":\"" + HEARING_ID + "\",\"courtCentre\":{\"code\":\"B01LY\"},"
                    + "\"hearingDays\":[{\"sittingDay\":\"2026-07-15T10:00:00Z\"}],"
                    + "\"prosecutionCases\":[{\"id\":\"5b1f6c1e-1111-4a2b-9c3d-000000000001\"}]";

    /** hearing-confirmed wraps the payload under "confirmedHearing". */
    private static final String CONFIRMED_HEARING_JSON = "{\"confirmedHearing\":{" + INNER_HEARING_JSON + "},\"sendNotificationToParties\":true}";
    /** hearing-updated wraps the identically-shaped payload under a different key, "updatedHearing". */
    private static final String UPDATED_HEARING_JSON =
            "{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"sendNotificationToParties\":true,\"isNotificationAllocationFieldUpdated\":true}";
    /** an update unrelated to allocation (e.g. judiciary, public-list-note) - must not trigger a callback. */
    private static final String UPDATED_HEARING_NO_ALLOCATION_CHANGE_JSON =
            "{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"sendNotificationToParties\":true,\"isNotificationAllocationFieldUpdated\":false}";

    @Mock
    private Message message;
    @Mock
    private HearingConfirmedIntake confirmationService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldParseConfirmedHearingBodyAndDelegateToConfirmationService() throws JMSException {
        when(message.getBody(String.class)).thenReturn(CONFIRMED_HEARING_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService).receive(any(), any(ConfirmedHearingEvent.class), any());
    }

    @Test
    void shouldParseUpdatedHearingBodyAndDelegateToConfirmationService() throws JMSException {
        when(message.getBody(String.class)).thenReturn(UPDATED_HEARING_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService).receive(any(), any(ConfirmedHearingEvent.class), any());
    }

    @Test
    void shouldNotDelegateWhenUpdatedHearingAllocationFieldsUnchanged() throws JMSException {
        when(message.getBody(String.class)).thenReturn(UPDATED_HEARING_NO_ALLOCATION_CHANGE_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService, never()).receive(any(), any(), any());
    }

    @Test
    void shouldNotDelegateWhenBodyHasNeitherWrapperKey() throws JMSException {
        when(message.getBody(String.class)).thenReturn("{\"somethingElse\":{}}");
        when(message.getStringProperty("CPPNAME")).thenReturn("public.listing.hearing-confirmed");

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService, never()).receive(any(), any(), any());
    }

    @Test
    void shouldLogAndNotPropagateWhenBodyIsMalformed() throws JMSException {
        when(message.getBody(String.class)).thenReturn("not valid json");
        when(message.getStringProperty("CPPNAME")).thenReturn("public.listing.hearing-confirmed");

        final HearingConfirmedEventListener listener = new HearingConfirmedEventListener(objectMapper, confirmationService);

        assertThatCode(() -> listener.onHearingConfirmedEvent(message)).doesNotThrowAnyException();
    }

    // QA can see that the event arrived: name and JMS message id only, never the body
    @Test
    void shouldLogEveryReceivedEventByNameAndMessageId(final CapturedOutput output) throws JMSException {
        when(message.getStringProperty("CPPNAME")).thenReturn("public.listing.hearing-confirmed");
        when(message.getJMSMessageID()).thenReturn("ID:it-1");
        when(message.getBody(String.class)).thenReturn(CONFIRMED_HEARING_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        assertThat(output.getAll()).contains("Hearing confirmed event received: name=public.listing.hearing-confirmed, hearing=" + HEARING_ID
                        + ", jmsMessageId=ID:it-1")
                .doesNotContain("B01LY", "5b1f6c1e-1111-4a2b-9c3d-000000000001");
    }

    @Test
    void shouldLogAtInfoWhenAnUpdateDoesNotChangeTheAllocation(final CapturedOutput output) throws JMSException {
        when(message.getStringProperty("CPPNAME")).thenReturn("public.listing.hearing-updated");
        when(message.getJMSMessageID()).thenReturn("ID:it-2");
        when(message.getBody(String.class)).thenReturn(UPDATED_HEARING_NO_ALLOCATION_CHANGE_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        assertThat(output.getAll()).contains("\"level\":\"INFO\"")
                .contains("Skipping public.listing.hearing-updated event - allocation fields unchanged (jmsMessageId=ID:it-2)");
    }

    // ---- Feature 007, added edge cases (the copied cases above are the gateway's, unchanged) ----

    private void receive(final String body) throws JMSException {
        when(message.getBody(String.class)).thenReturn(body);
        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);
    }

    // both wrappers present: the confirmedHearing one is used, once
    @Test
    void shouldUseTheConfirmedHearingWrapperWhenBothArePresent() throws JMSException {
        receive("{\"confirmedHearing\":{" + INNER_HEARING_JSON + "},\"updatedHearing\":{\"courtCentre\":{\"code\":\"X\"}},"
                + "\"isNotificationAllocationFieldUpdated\":false}");

        final org.mockito.ArgumentCaptor<ConfirmedHearingEvent> event = org.mockito.ArgumentCaptor.forClass(ConfirmedHearingEvent.class);
        verify(confirmationService).receive(any(), event.capture(), any());
        assertThat(event.getValue().courtCentre().code()).isEqualTo("B01LY");
    }

    // an explicit null flag says nothing about the allocation: processed, like an absent flag
    @Test
    void shouldDelegateWhenTheAllocationFlagIsNull() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":null}");

        verify(confirmationService).receive(any(), any(ConfirmedHearingEvent.class), any());
    }

    @Test
    void shouldNotDelegateWhenTheAllocationFlagIsTheTextFalse() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":\"false\"}");

        verify(confirmationService, never()).receive(any(), any(), any());
    }

    @Test
    void shouldDelegateWhenTheAllocationFlagIsTheTextTrue() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":\"true\"}");

        verify(confirmationService).receive(any(), any(ConfirmedHearingEvent.class), any());
    }

    // an empty body or a JSON array: nothing to process, logged, not thrown (the message is acknowledged)
    @Test
    void shouldNotDelegateOrThrowForAnEmptyBody() {
        assertThatCode(() -> receive("")).doesNotThrowAnyException();
        verify(confirmationService, never()).receive(any(), any(), any());
    }

    @Test
    void shouldNotDelegateOrThrowForAJsonArrayBody(final CapturedOutput output) {
        assertThatCode(() -> receive("[]")).doesNotThrowAnyException();
        verify(confirmationService, never()).receive(any(), any(), any());
    }

    // ---- Feature 008 (FR-019, research R8, R16; tasks T059): saved before the message is acknowledged ----

    // a failed save is thrown, so the transacted session rolls the message back and Artemis redelivers it
    @Test
    void a_failed_save_should_be_thrown_so_the_message_is_redelivered() throws JMSException {
        when(confirmationService.receive(any(), any(), any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
        when(message.getBody(String.class)).thenReturn(CONFIRMED_HEARING_JSON);
        final HearingConfirmedEventListener listener = new HearingConfirmedEventListener(objectMapper, confirmationService);

        assertThatThrownBy(() -> listener.onHearingConfirmedEvent(message))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
    }

    // newer wins (FR-021): the event's _metadata.createdAt orders events
    @Test
    void the_event_creation_time_should_come_from_its_metadata() throws JMSException {
        receive("{\"_metadata\":{\"createdAt\":\"2026-07-01T09:15:00.123Z\"},\"confirmedHearing\":{" + INNER_HEARING_JSON + "}}");

        verify(confirmationService).receive(any(), any(), eq(Instant.parse("2026-07-01T09:15:00.123Z")));
    }

    // _metadata.createdAt is optional on CPP public events: the broker's receive time stands in for it
    @Test
    void without_metadata_the_creation_time_should_be_the_message_timestamp() throws JMSException {
        when(message.getJMSTimestamp()).thenReturn(1_782_900_000_000L);

        receive(CONFIRMED_HEARING_JSON);

        verify(confirmationService).receive(any(), any(), eq(Instant.ofEpochMilli(1_782_900_000_000L)));
    }

    @Test
    void without_metadata_or_a_message_timestamp_the_creation_time_should_be_now() throws JMSException {
        final Instant before = Instant.now();

        receive(CONFIRMED_HEARING_JSON);

        final org.mockito.ArgumentCaptor<Instant> createdAt = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(confirmationService).receive(any(), any(), createdAt.capture());
        assertThat(createdAt.getValue()).isAfterOrEqualTo(before);
    }

    // Listing's schema requires the hearing id; an event without one is unreadable: acknowledged with a warning
    @Test
    void an_event_without_a_hearing_id_should_be_acknowledged_with_a_warning(final CapturedOutput output) {
        assertThatCode(() -> receive("{\"confirmedHearing\":{\"courtCentre\":{\"code\":\"B01LY\"}}}")).doesNotThrowAnyException();

        verify(confirmationService, never()).receive(any(), any(), any());
        assertThat(output.getAll()).contains("without a hearing id ignored");
    }

    // feature 008 review: an unreadable _metadata.createdAt never drops the event: the message's time orders it
    @Test
    void an_unreadable_creation_time_should_fall_back_to_the_message_timestamp() throws JMSException {
        when(message.getJMSTimestamp()).thenReturn(1_782_900_000_000L);

        receive("{\"_metadata\":{\"createdAt\":\"2026-07-01 09:15\"},\"confirmedHearing\":{" + INNER_HEARING_JSON + "}}");

        verify(confirmationService).receive(any(), any(), eq(Instant.ofEpochMilli(1_782_900_000_000L)));
    }
}
