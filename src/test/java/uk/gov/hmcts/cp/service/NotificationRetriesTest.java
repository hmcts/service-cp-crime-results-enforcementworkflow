package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Feature 003 (FR-015, research R10): retries with back-off, then a stored failure (kind NOT_DELIVERED; feature 008 removed the replay). */
class NotificationRetriesTest {

    private static final UUID ID = UUID.randomUUID();

    private final NotificationProperties properties = new NotificationProperties();
    private final NotificationStore store = mock(NotificationStore.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final NotificationRetries retries = new NotificationRetries(properties, store, new JobParking(meters));

    @Test
    void retry_durations_should_be_given_in_seconds_with_a_trailing_entry_for_the_last_run() {
        // cp-task-manager gives a job one attempt per duration: 4 runs = the first attempt + 3 retries (FR-015)
        assertThat(retries.retryDurationsInSecs()).contains(List.of(10L, 60L, 300L, 300L));
    }

    @Test
    void attempts_remaining_should_be_retried_until_the_last_run() {
        assertThat(retries.retryOrStore(info(2), ID, FailedStage.PROCESS, "X").isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
    }

    @Test
    // feature 008 (Q4, FR-009): the last run parks the job instead of ending it (never an orphan job either)
    void last_run_should_store_the_failure_and_park_the_job() {
        when(store.find(ID)).thenReturn(Optional.of(notification()));

        final ExecutionInfo next = retries.retryOrStore(info(1), ID, FailedStage.PROCESS, "X");

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "X", FailureKind.NOT_DELIVERED);
    }

    @Test
    void unknown_remaining_attempts_should_store_the_failure_and_park_the_job() {
        when(store.find(ID)).thenReturn(Optional.of(notification()));

        final ExecutionInfo next = retries.retryOrStore(info(null), ID, FailedStage.PROCESS, "X");

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "X", FailureKind.NOT_DELIVERED);
    }

    @Test
    void notification_gone_should_end_the_job_without_storing() {
        when(store.find(ID)).thenReturn(Optional.empty());

        assertThat(retries.retryOrStore(info(0), ID, FailedStage.PROCESS, "Z").getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
    }

    // feature 008 (FR-012): the job is parked even when the notification cannot be read (database down); no exception
    // escapes to cp-task-manager
    @Test
    void failure_to_find_the_notification_should_still_park_the_job() {
        when(store.find(ID)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database down"));

        final ExecutionInfo next = retries.retryOrStore(info(1), ID, FailedStage.PROCESS, "X");

        assertParked(next);
    }

    @Test
    void failure_to_mark_the_stored_failure_should_still_park_the_job() {
        when(store.find(ID)).thenReturn(Optional.of(notification()));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("database down"))
                .when(store).markStoredFailure(any(), any(), any(), any());

        final ExecutionInfo next = retries.retryOrStore(info(1), ID, FailedStage.PUBLISH, "Y");

        assertParked(next);
        verify(store).markStoredFailure(ID, FailedStage.PUBLISH, "Y", FailureKind.NOT_DELIVERED);
    }

    // ---- Feature 008 (CIMD-4635, Q4): retry then park, and park at once ----

    @Test
    void not_delivered_with_attempts_left_should_be_retried() {
        assertThat(retries.retryOrStore(info(2), ID, FailedStage.PROCESS, "GATEWAY_NOT_DELIVERED").isShouldRetry()).isTrue();
        verify(store, never()).markStoredFailure(any(), any(), any(), any());
    }

    @Test
    void not_delivered_with_unknown_attempts_should_be_parked() {
        when(store.find(ID)).thenReturn(Optional.of(notification()));

        final ExecutionInfo next = retries.retryOrStore(info(null), ID, FailedStage.PROCESS, "GATEWAY_NOT_DELIVERED");

        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
        verify(store).markStoredFailure(ID, FailedStage.PROCESS, "GATEWAY_NOT_DELIVERED", FailureKind.NOT_DELIVERED);
    }

    @Test
    void a_publish_stage_park_should_count_under_the_gob_data_flow() {
        retries.park(info(1), ID, FailedStage.PUBLISH, FailureKind.NOT_DELIVERED, "UncategorizedJmsException");

        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "GOB_DATA").counter().count()).isEqualTo(1.0);
        verify(store).markStoredFailure(ID, FailedStage.PUBLISH, "UncategorizedJmsException", FailureKind.NOT_DELIVERED);
    }

    private static void assertParked(final ExecutionInfo next) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }

    private static ExecutionInfo info(final Integer remaining) {
        return ExecutionInfo.executionInfo().withJobData(NotificationTasks.jobData(ID)).withAssignedTaskName("T")
                .withAssignedTaskStartTime(ZonedDateTime.now()).withExecutionStatus(ExecutionStatus.STARTED)
                .withRetryAttemptsRemaining(remaining).build();
    }

    private static EnforcementNotificationEntity notification() {
        final EnforcementNotificationEntity notification = new EnforcementNotificationEntity();
        notification.setId(ID);
        return notification;
    }
}
