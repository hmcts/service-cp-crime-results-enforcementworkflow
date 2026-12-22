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
import uk.gov.hmcts.cp.service.EnforcementHearingConfirmationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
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

    private static final String INNER_HEARING_JSON =
            "\"courtCentre\":{\"code\":\"B01LY\"},"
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
    private EnforcementHearingConfirmationService confirmationService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldParseConfirmedHearingBodyAndDelegateToConfirmationService() throws JMSException {
        when(message.getBody(String.class)).thenReturn(CONFIRMED_HEARING_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService).processConfirmedHearing(any(ConfirmedHearingEvent.class));
    }

    @Test
    void shouldParseUpdatedHearingBodyAndDelegateToConfirmationService() throws JMSException {
        when(message.getBody(String.class)).thenReturn(UPDATED_HEARING_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService).processConfirmedHearing(any(ConfirmedHearingEvent.class));
    }

    @Test
    void shouldNotDelegateWhenUpdatedHearingAllocationFieldsUnchanged() throws JMSException {
        when(message.getBody(String.class)).thenReturn(UPDATED_HEARING_NO_ALLOCATION_CHANGE_JSON);

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService, never()).processConfirmedHearing(any());
    }

    @Test
    void shouldNotDelegateWhenBodyHasNeitherWrapperKey() throws JMSException {
        when(message.getBody(String.class)).thenReturn("{\"somethingElse\":{}}");
        when(message.getStringProperty("CPPNAME")).thenReturn("public.listing.hearing-confirmed");

        new HearingConfirmedEventListener(objectMapper, confirmationService).onHearingConfirmedEvent(message);

        verify(confirmationService, never()).processConfirmedHearing(any());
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

        assertThat(output.getAll()).contains("Hearing confirmed event received: name=public.listing.hearing-confirmed, jmsMessageId=ID:it-1")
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
        verify(confirmationService).processConfirmedHearing(event.capture());
        assertThat(event.getValue().courtCentre().code()).isEqualTo("B01LY");
    }

    // an explicit null flag says nothing about the allocation: processed, like an absent flag
    @Test
    void shouldDelegateWhenTheAllocationFlagIsNull() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":null}");

        verify(confirmationService).processConfirmedHearing(any(ConfirmedHearingEvent.class));
    }

    @Test
    void shouldNotDelegateWhenTheAllocationFlagIsTheTextFalse() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":\"false\"}");

        verify(confirmationService, never()).processConfirmedHearing(any());
    }

    @Test
    void shouldDelegateWhenTheAllocationFlagIsTheTextTrue() throws JMSException {
        receive("{\"updatedHearing\":{" + INNER_HEARING_JSON + "},\"isNotificationAllocationFieldUpdated\":\"true\"}");

        verify(confirmationService).processConfirmedHearing(any(ConfirmedHearingEvent.class));
    }

    // an empty body or a JSON array: nothing to process, logged, not thrown (the message is acknowledged)
    @Test
    void shouldNotDelegateOrThrowForAnEmptyBody() {
        assertThatCode(() -> receive("")).doesNotThrowAnyException();
        verify(confirmationService, never()).processConfirmedHearing(any());
    }

    @Test
    void shouldNotDelegateOrThrowForAJsonArrayBody(final CapturedOutput output) {
        assertThatCode(() -> receive("[]")).doesNotThrowAnyException();
        verify(confirmationService, never()).processConfirmedHearing(any());
    }

    // the service failing for the whole event is logged with the class name only and not thrown
    @Test
    void shouldLogAndNotPropagateWhenTheServiceFails(final CapturedOutput output) throws JMSException {
        org.mockito.Mockito.doThrow(new IllegalStateException("defendant Edward Harrison")).when(confirmationService)
                .processConfirmedHearing(any());

        assertThatCode(() -> receive(CONFIRMED_HEARING_JSON)).doesNotThrowAnyException();
        assertThat(output.getAll()).contains("IllegalStateException").doesNotContain("Edward");
    }
}
