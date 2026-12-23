package uk.gov.hmcts.cp.service;

import static org.mockito.ArgumentMatchers.eq;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Feature 005 (research.md R2, plan.md D8): matches sourceCorrelationId/originatingSource against this feature's own
 * row; anything else is ignored (another service's correlation id could coincidentally share the topic).
 */
class DocGeneratorEventListenerTest {

    private static final UUID ID = UUID.randomUUID();

    private final ResultNotificationStore store = mock(ResultNotificationStore.class);
    private final ResultNotificationTasks tasks = mock(ResultNotificationTasks.class);
    private final ResultNotificationParker parker = mock(ResultNotificationParker.class);
    private final DocGeneratorEventListener listener = new DocGeneratorEventListener(store, tasks, parker, JsonMapper.builder().build());

    @Test
    void document_available_should_mark_ready_and_queue_the_email_dispatch() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));
        givenWaitingForItsDocument(true);

        listener.handle("public.systemdocgenerator.events.document-available", body(ID));

        verify(store).markDocReady(eq(ID), any());
        verify(tasks).queueDispatchEmail(ID);
    }

    // FR-020: queued alongside, never instead of, the email dispatch
    @Test
    void document_available_should_also_queue_the_case_material_upload() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));
        givenWaitingForItsDocument(true);

        listener.handle("public.systemdocgenerator.events.document-available", body(ID));

        verify(tasks).queueUploadCaseMaterial(ID);
    }

    @Test
    // feature 008 (FR-023, design gap 012; tasks T049): parked with a parked MATCH job; the reason text is not kept
    void generation_failed_should_park_the_document_with_a_code() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));

        listener.handle("public.systemdocgenerator.events.generation-failed",
                "{\"sourceCorrelationId\":\"" + ID + "\",\"originatingSource\":\"" + DocGeneratorEventListener.ORIGINATING_SOURCE
                        + "\",\"reason\":\"TEMPLATE_NOT_FOUND\"}");

        verify(parker).failDocument(ID, uk.gov.hmcts.cp.entity.FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_GENERATION_FAILED);
        verify(store, never()).markDocFailed(any(), any(), any());
    }

    @Test
    void generation_failed_for_a_row_no_longer_waiting_should_change_nothing() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));
        when(parker.failDocument(any(), any(), any())).thenReturn(false);

        listener.handle("public.systemdocgenerator.events.generation-failed",
                "{\"sourceCorrelationId\":\"" + ID + "\",\"originatingSource\":\"" + DocGeneratorEventListener.ORIGINATING_SOURCE + "\"}");

        verify(tasks, never()).queueParked(any(), any());
    }

    // feature 008 (FR-011): a second document for a row no longer waiting (its request was sent again) starts no email
    @Test
    void document_available_for_a_row_no_longer_waiting_should_queue_nothing() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));
        givenWaitingForItsDocument(false);

        listener.handle("public.systemdocgenerator.events.document-available", body(ID));

        verify(tasks, never()).queueDispatchEmail(any());
        verify(tasks, never()).queueUploadCaseMaterial(any());
    }

    @Test
    void mismatched_originating_source_should_be_ignored() {
        listener.handle("public.systemdocgenerator.events.document-available",
                "{\"sourceCorrelationId\":\"" + ID + "\",\"originatingSource\":\"some-other-service\"}");

        verifyNoInteractions(store, tasks);
    }

    @Test
    void missing_source_correlation_id_should_be_ignored() {
        listener.handle("public.systemdocgenerator.events.document-available",
                "{\"originatingSource\":\"" + DocGeneratorEventListener.ORIGINATING_SOURCE + "\"}");

        verifyNoInteractions(store, tasks);
    }

    @Test
    void unknown_row_id_should_be_ignored() {
        when(store.find(ID)).thenReturn(Optional.empty());

        listener.handle("public.systemdocgenerator.events.document-available", body(ID));

        verify(store, never()).markDocReady(any(), any());
        verify(tasks, never()).queueDispatchEmail(any());
        verify(tasks, never()).queueUploadCaseMaterial(any());
    }

    @Test
    void unrecognised_cppname_should_be_ignored() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));

        listener.handle("public.systemdocgenerator.events.something-else", body(ID));

        verify(store, never()).markDocReady(any(), any());
        verifyNoInteractions(parker);
    }

    // the store runs the next steps' jobs in its own transaction, only for a row waiting for its document
    private void givenWaitingForItsDocument(final boolean waiting) {
        when(store.markDocReady(eq(ID), any())).thenAnswer(invocation -> {
            if (waiting) {
                ((Runnable) invocation.getArgument(1)).run();
            }
            return waiting;
        });
    }

    // feature 008 review: the jobs are queued inside the row's transaction, so a failure leaves the row waiting and the
    // redelivered event queues them
    @Test
    void a_failure_queueing_the_jobs_should_be_thrown_for_redelivery() {
        when(store.find(ID)).thenReturn(Optional.of(new EnforcementResultNotificationEntity()));
        givenWaitingForItsDocument(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("jobs table down")).when(tasks).queueUploadCaseMaterial(ID);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.handle("public.systemdocgenerator.events.document-available", body(ID)))
                .isInstanceOf(IllegalStateException.class);
    }

    private static String body(final UUID id) {
        return "{\"sourceCorrelationId\":\"" + id + "\",\"originatingSource\":\"" + DocGeneratorEventListener.ORIGINATING_SOURCE + "\"}";
    }
}
