package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.ResultNotificationProperties;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Feature 005 (research.md R4, R11): a failing stage is retried with back-off. Feature 008 (FR-022, research R9;
 * tasks T048): after the last retry its failure is saved via the caller's store method and the job is parked, never
 * completed, even when the failure cannot be saved (FR-012).
 */
class ResultNotificationRetriesTest {

    private static final UUID ID = UUID.randomUUID();

    private final ResultNotificationProperties properties = new ResultNotificationProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ResultNotificationRetries retries = new ResultNotificationRetries(properties, new JobParking(meters));

    @SuppressWarnings("unchecked")
    private final BiConsumer<UUID, String> storeFailure = mock(BiConsumer.class);

    @Test
    void retry_durations_should_be_given_in_seconds_with_a_trailing_entry_for_the_last_run() {
        assertThat(retries.retryDurationsInSecs()).contains(List.of(10L, 60L, 300L, 300L));
    }

    @Test
    void attempts_remaining_should_be_retried_without_recording_a_failure() {
        final ExecutionInfo next = retries.retryOrPark(info(2), ID, "X", storeFailure);

        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isTrue();
        verifyNoInteractions(storeFailure);
    }

    @Test
    void last_run_should_record_the_failure_and_park_the_job() {
        final ExecutionInfo next = retries.retryOrPark(info(1), ID, "X", storeFailure);

        assertParked(next);
        verify(storeFailure).accept(ID, "X");
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "RESULT_NOTIFICATION").tag("kind", "NOT_DELIVERED")
                .counter().count()).isEqualTo(1);
    }

    @Test
    void unknown_remaining_attempts_should_record_the_failure_and_park() {
        final ExecutionInfo next = retries.retryOrPark(info(null), ID, "X", storeFailure);

        assertParked(next);
        verify(storeFailure).accept(ID, "X");
    }

    // FR-012: the job is parked even when the failure cannot be recorded (database down); no exception escapes
    @Test
    void failure_to_record_the_failure_should_still_park_the_job() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("database down")).when(storeFailure).accept(ID, "X");

        assertParked(retries.retryOrPark(info(1), ID, "X", storeFailure));
    }

    @Test
    void a_park_at_once_should_save_the_state_and_park_with_its_kind() {
        final Runnable write = mock(Runnable.class);

        assertParked(retries.park(info(3), ID, uk.gov.hmcts.cp.entity.FailureKind.REJECTED, "INBOX_NOT_FOUND", write));

        verify(write).run();
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("kind", "REJECTED").counter().count()).isEqualTo(1);
    }

    private static void assertParked(final ExecutionInfo next) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }

    private static ExecutionInfo info(final Integer remaining) {
        final jakarta.json.JsonObject jobData = jakarta.json.Json.createObjectBuilder()
                .add("resultNotificationId", ID.toString()).build();
        return ExecutionInfo.executionInfo().withJobData(jobData)
                .withAssignedTaskName(ResultNotificationTasks.MATCH_RESULT_NOTIFICATION).withAssignedTaskStartTime(ZonedDateTime.now())
                .withExecutionStatus(ExecutionStatus.STARTED).withRetryAttemptsRemaining(remaining).build();
    }
}
