package uk.gov.hmcts.cp.service;

import com.azure.core.util.BinaryData;
import com.azure.messaging.servicebus.ServiceBusReceivedMessage;
import com.azure.messaging.servicebus.ServiceBusReceivedMessageContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.hmcts.cp.client.ResultNotificationBlobClient;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Feature 005 (research.md R1): bare ASB subject values - not public.notificationnotify.events.* (a legacy-naming
 * correction). notification-validation-failed carries no notificationId (the command was never accepted) and
 * correlates through its own echoed originalEventPayload.
 */
@ExtendWith(OutputCaptureExtension.class)
class ResultNotificationReplyListenerTest {

    private static final UUID ID = UUID.randomUUID();

    private final ResultNotificationStore store = mock(ResultNotificationStore.class);
    private final NotificationStore triggerStore = mock(NotificationStore.class);
    private final ResultNotificationBlobClient blobClient = mock(ResultNotificationBlobClient.class);
    private final ResultNotificationParker parker = mock(ResultNotificationParker.class);
    private final ResultNotificationTasks tasks = mock(ResultNotificationTasks.class);
    private final ResultNotificationReplyListener listener = new ResultNotificationReplyListener(store, triggerStore, blobClient,
            parker, tasks, JsonMapper.builder().build());

    @Test
    void notification_sent_should_mark_sent_then_purge_both_blobs_when_the_case_material_is_attached() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()))
                .thenReturn(Optional.of(row(uk.gov.hmcts.cp.entity.ResultNotificationStatus.SENT, uk.gov.hmcts.cp.entity.CaseMaterialStatus.ATTACHED)));

        listener.handle("notification-sent", "{\"notificationId\":\"" + ID + "\",\"sentTime\":\"2026-11-24T10:00:00Z\"}");

        final org.mockito.InOrder order = org.mockito.Mockito.inOrder(store, blobClient);
        order.verify(store).markSent(ID);
        order.verify(blobClient).purge(ID);
        order.verify(store).markPurged(ID);
        // feature 008 review: a parked job of a row now SENT is dropped
        verify(tasks).dropParked(ID);
    }

    // feature 008 review: the upload still needs the document; it purges both blobs itself once it has attached it
    @Test
    void notification_sent_should_keep_the_blobs_while_the_case_material_is_not_attached() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()))
                .thenReturn(Optional.of(row(uk.gov.hmcts.cp.entity.ResultNotificationStatus.SENT, uk.gov.hmcts.cp.entity.CaseMaterialStatus.UPLOAD_FAILED)));

        listener.handle("notification-sent", "{\"notificationId\":\"" + ID + "\",\"sentTime\":\"2026-11-24T10:00:00Z\"}");

        verify(store).markSent(ID);
        verify(blobClient, never()).purge(any());
        verify(store, never()).markPurged(any());
    }

    private static EnforcementResultNotificationEntity row(final uk.gov.hmcts.cp.entity.ResultNotificationStatus status,
                                                           final uk.gov.hmcts.cp.entity.CaseMaterialStatus caseMaterialStatus) {
        final EnforcementResultNotificationEntity row = new EnforcementResultNotificationEntity();
        row.setStatus(status);
        row.setCaseMaterialStatus(caseMaterialStatus);
        return row;
    }

    @Test
    void notification_sent_for_an_unknown_row_should_be_ignored() {
        when(store.find(ID)).thenReturn(Optional.empty());

        listener.handle("notification-sent", "{\"notificationId\":\"" + ID + "\",\"sentTime\":\"2026-11-24T10:00:00Z\"}");

        verify(store, never()).markSent(any());
        verify(blobClient, never()).purge(any());
    }

    @Test
    // feature 008 (FR-023, design gap 012; tasks T049): parked as not delivered with a code; Notify's text is not kept
    void notification_failed_should_park_the_email_as_not_delivered_without_its_error_text(final CapturedOutput output) {
        listener.handle("notification-failed", "{\"notificationId\":\"" + ID
                + "\",\"failedTime\":\"2026-11-24T10:00:00Z\",\"errorMessage\":\"inbox a@b.com is full\"}");

        verify(parker).failEmail(ID, uk.gov.hmcts.cp.entity.FailureKind.NOT_DELIVERED, ResultNotificationParker.EMAIL_NOT_DELIVERED);
        verify(store, never()).markEmailFailed(any(), any(), any());
        assertThat(output.getAll()).doesNotContain("a@b.com");
    }

    // notification-validation-failed has no notificationId of its own - correlates via its echoed originalEventPayload
    @Test
    void notification_validation_failed_should_correlate_via_the_original_event_payload() {
        final String originalPayload = "{\"notificationId\":\"" + ID + "\",\"templateId\":\"t\",\"sendToAddress\":\"a@b.com\"}";
        final String body = "{\"reason\":\"PAYLOAD_VALIDATION_FAILED\",\"details\":\"sendToAddress: must not be blank\","
                + "\"originalEventPayload\":" + JsonMapper.builder().build().writeValueAsString(originalPayload) + "}";

        listener.handle("notification-validation-failed", body);

        // feature 008 (design gap 012): parked as rejected; the reason and details (may echo the address) are not kept
        verify(parker).failEmail(ID, uk.gov.hmcts.cp.entity.FailureKind.REJECTED, ResultNotificationParker.EMAIL_REJECTED);
    }

    @Test
    void notification_validation_failed_with_no_notification_id_in_the_original_payload_should_not_throw() {
        final String body = "{\"reason\":\"PAYLOAD_VALIDATION_FAILED\",\"details\":\"body unreadable\","
                + "\"originalEventPayload\":\"{}\"}";

        listener.handle("notification-validation-failed", body);

        verifyNoInteractions(parker);
    }

    @Test
    void notification_validation_failed_with_an_unreadable_original_payload_should_not_throw() {
        final String body = "{\"reason\":\"PAYLOAD_VALIDATION_FAILED\",\"details\":\"not json\",\"originalEventPayload\":\"not-json\"}";

        listener.handle("notification-validation-failed", body);

        verifyNoInteractions(parker);
    }

    // a failure reply after the wait sweeper parked the row changes nothing (one parked job per row)
    @Test
    void a_failure_reply_for_a_row_no_longer_waiting_should_be_ignored() {
        when(parker.failEmail(any(), any(), any())).thenReturn(false);

        listener.handle("notification-failed", "{\"notificationId\":\"" + ID + "\",\"errorMessage\":\"x\"}");

        verify(store, never()).markEmailFailed(any(), any(), any());
    }

    @Test
    void unrecognised_subject_should_be_ignored() {
        listener.handle("some-other-subject", "{}");

        verify(store, never()).markSent(any());
        verifyNoInteractions(parker);
    }

    @Test
    void on_message_should_parse_the_subject_and_body_then_complete() {
        final ServiceBusReceivedMessageContext context = mock(ServiceBusReceivedMessageContext.class);
        final ServiceBusReceivedMessage message = mock(ServiceBusReceivedMessage.class);
        when(context.getMessage()).thenReturn(message);
        when(message.getSubject()).thenReturn("notification-failed");
        when(message.getBody()).thenReturn(BinaryData.fromString("{\"notificationId\":\"" + ID
                + "\",\"failedTime\":\"2026-11-24T10:00:00Z\",\"errorMessage\":\"X\"}"));

        listener.onMessage(context);

        verify(parker).failEmail(ID, uk.gov.hmcts.cp.entity.FailureKind.NOT_DELIVERED, ResultNotificationParker.EMAIL_NOT_DELIVERED);
        verify(context).complete();
    }
}
