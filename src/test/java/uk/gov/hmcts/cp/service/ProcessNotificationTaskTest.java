package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.client.ResultsUnavailableException;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.event.HearingResultedEvent;
import uk.gov.hmcts.cp.support.Fixtures;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gov.hmcts.cp.client.EnforcementAreaUnavailableException;
import org.mockito.stubbing.Answer;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;

/** Feature 003 (US1, FR-006 to FR-010, FR-015, research R10): stage 1 of a notification. */
@ExtendWith(OutputCaptureExtension.class)
class ProcessNotificationTaskTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID HEARING_ID = UUID.fromString("04180ff1-99b0-40b7-9929-ca05bdc767d8");
    private static final LocalDate DAY = LocalDate.parse("2026-05-03");

    private final NotificationStore store = mock(NotificationStore.class);
    private final HearingResultsSource source = mock(HearingResultsSource.class);
    private final HearingResultedProcessor processor = mock(HearingResultedProcessor.class);
    private final NotificationRetries retries = new NotificationRetries(new NotificationProperties(), store, new JobParking(new SimpleMeterRegistry()));
    private final SubmissionStore submissionStore = mock(SubmissionStore.class);
    private final ProcessNotificationTask task = new ProcessNotificationTask(store, source, processor, retries, submissionStore);

    @Test
    void ready_gob_data_should_continue_with_stage_2() {
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.SUBMITTED));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(event));

        final ExecutionInfo next = task.execute(info(3));

        verify(store).markProcessing(ID);
        verify(processor).process(event, ID);
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.getAssignedTaskName()).isEqualTo(NotificationTasks.PUBLISH_GOB_DATA);
        assertThat(next.isShouldRetry()).isFalse();
    }

    @Test
    void no_gob_data_should_end_in_the_outcome_of_its_submission() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.PROCESSING));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        when(store.submissionsOf(ID)).thenReturn(List.of(row(SubmissionStatus.FAILED)));

        final ExecutionInfo next = task.execute(info(3));

        verify(store).markFinal(ID, NotificationStatus.GOB_FAILED, "FAILED");
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    }

    @Test
    void results_not_ready_should_be_retried_while_attempts_remain() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.empty());

        final ExecutionInfo next = task.execute(info(2));

        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isTrue();
        verify(processor, never()).process(any(), any());
    }

    @Test
    // feature 008 (Q4): after the last retry the share is parked (no automatic replay any more)
    void results_unavailable_after_the_last_retry_should_be_stored_and_parked() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenThrow(new ResultsUnavailableException("HTTP 503", null));

        final ExecutionInfo next = task.execute(info(0));

        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "RESULTS_UNAVAILABLE", FailureKind.NOT_DELIVERED);
        assertParked(next);
    }

    @Test
    void unexpected_failure_should_be_stored_with_the_exception_class_only(final CapturedOutput output) {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        doThrow(new IllegalStateException("Edward Harrison")).when(processor).process(any(), eq(ID));

        task.execute(info(0));

        verify(store).markStoredFailure(eq(ID), eq(FailedStage.PROCESS), eq("IllegalStateException"), any());
        assertThat(withoutTempDiagnostics(output.getAll())).doesNotContain("Edward", "Harrison");
    }

    // CIMD-4640: reference data failing for the enforcement area is retried like any stage 1 failure, then stored
    @Test
    void enforcement_area_unavailable_should_be_retried_then_stored_and_parked() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        doThrow(new EnforcementAreaUnavailableException("postcode", new IllegalStateException()))
                .when(processor).process(any(), eq(ID));

        final ExecutionInfo retried = task.execute(info(2));
        assertThat(retried.isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
        verify(store, never()).markFinal(any(), any(), any());

        final ExecutionInfo last = task.execute(info(1));
        assertParked(last);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "EnforcementAreaUnavailableException",
                FailureKind.NOT_DELIVERED);
    }

    // FR-015: results not ready on the last attempt are stored (not a final "no data" state), so a replay can pick them up
    @Test
    void results_not_ready_on_the_last_attempt_should_be_stored_and_parked() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.empty());

        final ExecutionInfo next = task.execute(info(1));

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "RESULTS_NOT_READY", FailureKind.NOT_DELIVERED);
        verify(store, never()).markFinal(any(), any(), any());
    }

    // a stored failure being replayed while its stage 1 is still failing keeps counting attempts (markProcessing each run)
    @Test
    void each_run_of_stage_1_should_count_an_attempt() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.STORED_FAILURE)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.empty());

        task.execute(info(3));
        task.execute(info(2));

        verify(store, times(2)).markProcessing(ID);
    }

    @Test
    void replayed_publish_failure_should_go_straight_to_stage_2() {
        final EnforcementNotificationEntity stored = notification(NotificationStatus.STORED_FAILURE);
        stored.setFailedStage(FailedStage.PUBLISH);
        when(store.find(ID)).thenReturn(Optional.of(stored));

        assertThat(task.execute(info(3)).getAssignedTaskName()).isEqualTo(NotificationTasks.PUBLISH_GOB_DATA);
        verify(store, never()).markProcessing(any());
        verifyNoInteractions(source, processor);
    }

    // research R22: the notification's reshare flag decides how the results are processed (a reshare is never sent)
    @Test
    void reshare_notification_should_read_the_results_as_a_reshare() {
        final EnforcementNotificationEntity reshare = notification(NotificationStatus.RECEIVED);
        reshare.setReshare(true);
        when(store.find(ID)).thenReturn(Optional.of(reshare));
        when(source.sharedResults(HEARING_ID, DAY, true)).thenReturn(Optional.empty());

        task.execute(info(3));

        verify(source).sharedResults(HEARING_ID, DAY, true);
    }

    @Test
    void reshare_waiting_for_its_first_share_should_be_retried() {
        when(store.find(ID)).thenReturn(Optional.of(reshare(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, true)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-reshare.json")));
        doThrow(new FirstShareInProgressException(ID, HEARING_ID)).when(processor).process(any(), eq(ID));

        final ExecutionInfo next = task.execute(info(3));

        assertThat(next.isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
    }

    @Test
    void reshare_still_waiting_for_its_first_share_on_the_last_attempt_should_be_stored_and_parked() {
        when(store.find(ID)).thenReturn(Optional.of(reshare(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, true)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-reshare.json")));
        doThrow(new FirstShareInProgressException(ID, HEARING_ID)).when(processor).process(any(), eq(ID));

        // 1 attempt remaining is the last run (NotificationRetries)
        final ExecutionInfo next = task.execute(info(1));

        assertParked(next);
        assertThat(next.isShouldRetry()).isFalse();
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "FIRST_SHARE_IN_PROGRESS", FailureKind.NOT_DELIVERED);
    }

    // a failure reading or updating the notification itself is retried, then stored: never an exception escaping to
    // cp-task-manager (which would leave a job that never runs again)
    @Test
    void failure_reading_the_notification_should_be_retried_while_attempts_remain() {
        when(store.find(ID)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database down"));

        final ExecutionInfo next = task.execute(info(2));

        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
        verifyNoInteractions(source, processor);
    }

    @Test
    void failure_reading_the_notification_on_the_last_attempt_should_be_stored_and_parked() {
        when(store.find(ID)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database down"))
                .thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));

        final ExecutionInfo next = task.execute(info(1));

        assertParked(next);
        assertThat(next.isShouldRetry()).isFalse();
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "DataAccessResourceFailureException",
                FailureKind.NOT_DELIVERED);
    }

    @Test
    void failure_marking_the_notification_processing_should_be_retried_then_parked() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("database down"))
                .when(store).markProcessing(ID);

        assertThat(task.execute(info(2)).isShouldRetry()).isTrue();
        final ExecutionInfo last = task.execute(info(1));

        assertParked(last);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "DataAccessResourceFailureException",
                FailureKind.NOT_DELIVERED);
        verifyNoInteractions(source, processor);
    }

    @Test
    void final_notification_should_not_be_processed_again() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.PUBLISHED)));

        assertThat(task.execute(info(3)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(store, never()).markProcessing(any());
    }

    @Test
    void unknown_notification_should_end_the_job() {
        when(store.find(ID)).thenReturn(Optional.empty());

        assertThat(task.execute(info(3)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(store, never()).markProcessing(any());
    }

    @Test
    void notification_already_ready_should_continue_with_stage_2_without_processing_again() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.SKIPPED_NOTHING_NEW)));

        final ExecutionInfo next = task.execute(info(3));

        assertThat(next.getAssignedTaskName()).isEqualTo(NotificationTasks.PUBLISH_GOB_DATA);
        verify(processor, never()).process(any(), any());
    }

    @Test
    void stored_process_failure_should_be_processed_again_on_replay() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.STORED_FAILURE, NotificationStatus.SUBMITTED));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));

        task.execute(info(3));

        verify(store).markProcessing(ID);
        verify(processor).process(any(), eq(ID));
    }

    @Test
    void state_set_during_processing_should_be_kept() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.PUBLISH_REJECTED));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));

        assertThat(task.execute(info(3)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(store, never()).markFinal(any(), any(), any());
    }

    @Test
    void no_submission_row_should_end_as_not_enforcement_without_an_error() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.PROCESSING));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-non-enforcement.json")));
        when(store.submissionsOf(ID)).thenReturn(List.of());

        task.execute(info(3));

        verify(store).markFinal(ID, NotificationStatus.SKIPPED_NOT_ENFORCEMENT, null);
    }

    @Test
    void outcome_should_follow_the_submission_rows() {
        assertThat(ProcessNotificationTask.outcomeOf(List.of())).isEqualTo(NotificationStatus.SKIPPED_NOT_ENFORCEMENT);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.SKIPPED_NO_RESULT_CODE))))
                .isEqualTo(NotificationStatus.SKIPPED_NO_RESULT_CODE);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.SKIPPED_NOTHING_NEW)))).isEqualTo(NotificationStatus.NO_GOB_DATA);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.MAPPING_FAILED)))).isEqualTo(NotificationStatus.GOB_FAILED);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.SUCCEEDED)))).isEqualTo(NotificationStatus.PUBLISH_REJECTED);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.SENDING)))).isEqualTo(NotificationStatus.GOB_FAILED);
        assertThat(ProcessNotificationTask.outcomeOf(List.of(row(SubmissionStatus.FAILED)))).isEqualTo(NotificationStatus.GOB_FAILED);
    }

    /** The notification as stored before processing, then after it. */
    // ---- Feature 008 (CIMD-4635, FR-006, FR-007, FR-009; tasks T024) ----

    @Test
    void not_delivered_should_be_retried_while_attempts_remain() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        org.mockito.Mockito.doThrow(new GobNotDeliveredException("GATEWAY_NOT_DELIVERED")).when(processor).process(any(), any());

        final ExecutionInfo next = task.execute(info(2));

        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
    }

    @Test
    void not_delivered_after_the_last_retry_should_park_the_job() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        org.mockito.Mockito.doThrow(new GobNotDeliveredException("GATEWAY_NOT_DELIVERED")).when(processor).process(any(), any());

        final ExecutionInfo next = task.execute(info(1));

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "GATEWAY_NOT_DELIVERED", FailureKind.NOT_DELIVERED);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = FailureKind.class, names = {"REJECTED", "OUTCOME_UNKNOWN"})
    void a_send_rejected_or_with_an_unknown_outcome_should_park_at_once_instead_of_ending(final FailureKind kind) {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.PROCESSING));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        final HearingResultSubmissionEntity failed = row(SubmissionStatus.FAILED);
        failed.setFailureKind(kind);
        failed.setErrorDetail("error=LIBRA_X; libraStatus=422; errorCode=E1");
        when(store.submissionsOf(ID)).thenReturn(List.of(failed));

        final ExecutionInfo next = task.execute(info(3));

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "error=LIBRA_X; libraStatus=422; errorCode=E1", kind);
        verify(store, never()).markFinal(any(), any(), any());
    }

    // FR-012: the job is parked even when the stored failure cannot be saved
    @Test
    void the_job_should_be_parked_even_when_the_status_cannot_be_saved() {
        when(store.find(ID)).thenReturn(Optional.of(notification(NotificationStatus.RECEIVED)));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        org.mockito.Mockito.doThrow(new GobNotDeliveredException("GATEWAY_NOT_DELIVERED")).when(processor).process(any(), any());
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("down")).when(store)
                .markStoredFailure(any(), any(), any(), any());

        assertParked(task.execute(info(1)));
    }

    // ---- Feature 008 (R4; tasks T037): a run of a parked share is a restart by support ----

    @Test
    void a_restart_of_a_share_parked_at_process_should_reopen_its_failed_submissions_first() {
        final EnforcementNotificationEntity parked = notification(NotificationStatus.STORED_FAILURE);
        parked.setFailedStage(FailedStage.PROCESS);
        when(store.find(ID)).thenAnswer(sequenceFrom(parked, NotificationStatus.SUBMITTED));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));

        task.execute(info(1));

        final org.mockito.InOrder order = org.mockito.Mockito.inOrder(submissionStore, store, processor);
        order.verify(submissionStore).reopenForRestart(ID);
        order.verify(store).markProcessing(ID);
        order.verify(processor).process(any(), org.mockito.ArgumentMatchers.eq(ID));
    }

    @Test
    void a_first_run_should_not_reopen_anything() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.SUBMITTED));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));

        task.execute(info(3));

        verify(submissionStore, never()).reopenForRestart(any());
    }

    // developer decision 2026-12-22: a request that cannot be built from CP's data is parked at once as rejected
    @Test
    void a_mapping_failure_should_park_at_once_with_its_reason_only() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.PROCESSING));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));
        final HearingResultSubmissionEntity failed = row(SubmissionStatus.MAPPING_FAILED);
        failed.setErrorDetail("JAIL_DAYS_MISSING: CW jail days prompt missing");
        when(store.submissionsOf(ID)).thenReturn(List.of(failed));

        assertParked(task.execute(info(3)));

        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "JAIL_DAYS_MISSING", FailureKind.REJECTED);
        verify(store, never()).markFinal(any(), any(), any());
    }

    @Test
    void the_mapping_reason_should_be_the_code_before_the_detail() {
        assertThat(ProcessNotificationTask.mappingReasonOf("ADDRESS1_MISSING: x")).isEqualTo("ADDRESS1_MISSING");
        assertThat(ProcessNotificationTask.mappingReasonOf("NO_DETAIL")).isEqualTo("NO_DETAIL");
        assertThat(ProcessNotificationTask.mappingReasonOf(null)).isEqualTo("MAPPING_FAILED");
    }

    private static Answer<Optional<EnforcementNotificationEntity>> sequenceFrom(final EnforcementNotificationEntity first,
                                                                                 final NotificationStatus after) {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        return invocation -> Optional.of(calls.getAndIncrement() == 0 ? first : notification(after));
    }

    private static void assertParked(final ExecutionInfo next) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskName()).isEqualTo(NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION);
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }

    private static Answer<Optional<EnforcementNotificationEntity>> sequence(final NotificationStatus before,
                                                                                                final NotificationStatus after) {
        final AtomicInteger calls = new AtomicInteger();
        return invocation -> Optional.of(notification(calls.getAndIncrement() == 0 ? before : after));
    }

    private static ExecutionInfo info(final int retriesRemaining) {
        return ExecutionInfo.executionInfo().withJobData(NotificationTasks.jobData(ID))
                .withAssignedTaskName(NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION).withAssignedTaskStartTime(ZonedDateTime.now())
                .withExecutionStatus(ExecutionStatus.STARTED).withRetryAttemptsRemaining(retriesRemaining).build();
    }

    private static EnforcementNotificationEntity notification(final NotificationStatus status) {
        final EnforcementNotificationEntity notification = new EnforcementNotificationEntity();
        notification.setId(ID);
        notification.setHearingId(HEARING_ID);
        notification.setHearingDate(DAY);
        notification.setStatus(status);
        return notification;
    }

    private static EnforcementNotificationEntity reshare(final NotificationStatus status) {
        final EnforcementNotificationEntity notification = notification(status);
        notification.setReshare(true);
        return notification;
    }

    private static HearingResultSubmissionEntity row(final SubmissionStatus status) {
        final HearingResultSubmissionEntity row = new HearingResultSubmissionEntity();
        row.setStatus(status);
        return row;
    }

    // feature 008 review: the stale sweeper parked the share (and its job) while this run was finishing: the job stays
    // parked, never completed (deleted), so support can still restart it
    @Test
    void a_share_parked_by_the_sweeper_while_this_run_finished_should_stay_parked() {
        when(store.find(ID)).thenAnswer(sequence(NotificationStatus.RECEIVED, NotificationStatus.STORED_FAILURE));
        when(source.sharedResults(HEARING_ID, DAY, false)).thenReturn(Optional.of(Fixtures.event("hearing-resulted-enforcement.json")));

        assertParked(task.execute(info(3)));
        verify(store, never()).markFinal(any(), any(), any());
    }
}
