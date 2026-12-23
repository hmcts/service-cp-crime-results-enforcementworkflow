package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 008 (Q4, R1, R10, FR-012, FR-025; tasks T011): the parked result, its log line and its counter. */
@ExtendWith(OutputCaptureExtension.class)
class JobParkingTest {

    private static final UUID ID = UUID.randomUUID();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final JobParking parking = new JobParking(meters);

    @Test
    void the_park_result_should_keep_the_job_and_start_it_in_2050_without_a_retry() {
        final ExecutionInfo parked = parking.park(running(), EnforcementFlow.HEARING_RESULTED, ID, FailureKind.REJECTED, "LIBRA_REJECTED");

        assertThat(parked.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(parked.getAssignedTaskName()).isEqualTo(NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION);
        assertThat(parked.isShouldRetry()).isFalse();
        assertThat(parked.getAssignedTaskStartTime()).isEqualTo(ZonedDateTime.parse("2050-01-01T00:00:00Z"));
        assertThat(parked.getJobData()).isEqualTo(NotificationTasks.jobData(ID));
    }

    @Test
    void a_park_should_write_one_error_line_with_ids_and_codes_only(final CapturedOutput output) {
        parking.park(running(), EnforcementFlow.HEARING_RESULTED, ID, FailureKind.OUTCOME_UNKNOWN, "LIBRA_OUTCOME_UNKNOWN");

        assertThat(output.getAll().lines().filter(line -> line.contains("PARKED"))).singleElement()
                .satisfies(line -> assertThat(line)
                        .contains("PARKED flow=HEARING_RESULTED stage=PROCESS_ENFORCEMENT_NOTIFICATION id=" + ID
                                + " kind=OUTCOME_UNKNOWN code=LIBRA_OUTCOME_UNKNOWN")
                        .contains("\"level\":\"ERROR\""));
    }

    @Test
    void a_park_should_count_by_flow_and_kind() {
        parking.park(running(), EnforcementFlow.GOB_DATA, ID, FailureKind.NOT_DELIVERED, "X");
        parking.park(running(), EnforcementFlow.GOB_DATA, ID, FailureKind.NOT_DELIVERED, "X");

        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "GOB_DATA").tag("kind", "NOT_DELIVERED").counter().count())
                .isEqualTo(2.0);
    }

    @Test
    void park_after_should_save_the_status_first() {
        final AtomicBoolean saved = new AtomicBoolean();

        final ExecutionInfo parked = parking.parkAfter(() -> saved.set(true), running(), EnforcementFlow.RESULT_NOTIFICATION, ID,
                FailureKind.REJECTED, "INBOX_NOT_FOUND");

        assertThat(saved).isTrue();
        assertThat(parked.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }

    // FR-012: the job is parked even when its status cannot be saved; only the exception's class is logged
    @Test
    void park_after_should_still_park_and_count_when_the_status_write_fails(final CapturedOutput output) {
        final ExecutionInfo parked = parking.parkAfter(() -> {
            throw new DataAccessResourceFailureException("Connection refused: Edward Harrison");
        }, running(), EnforcementFlow.HEARING_RESULTED, ID, FailureKind.NOT_DELIVERED, "RESULTS_UNAVAILABLE");

        assertThat(parked.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
        assertThat(meters.get(JobParking.PARKED_COUNTER).counter().count()).isEqualTo(1.0);
        assertThat(output.getAll()).contains("could not be saved before parking (DataAccessResourceFailureException)")
                .contains("PARKED flow=HEARING_RESULTED").doesNotContain("Edward").doesNotContain("Connection refused");
    }

    private static ExecutionInfo running() {
        return ExecutionInfo.executionInfo().withJobData(NotificationTasks.jobData(ID))
                .withAssignedTaskName(NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION)
                .withAssignedTaskStartTime(ZonedDateTime.now()).withExecutionStatus(ExecutionStatus.STARTED)
                .withRetryAttemptsRemaining(1).build();
    }

    // ---- feature 008 review: the running job's row is parked before the flow's status is written ----

    @Test
    void the_running_jobs_row_should_be_parked_in_its_own_transaction_by_its_task_and_record_id() {
        final org.springframework.jdbc.core.JdbcTemplate jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        final JobParking withDatabase = new JobParking(meters, jdbc,
                org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class));
        final java.util.UUID id = java.util.UUID.randomUUID();

        withDatabase.parkRunningJob(uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo()
                .withJobData(jakarta.json.Json.createObjectBuilder().add("hearingConfirmationId", id.toString()).build())
                .withAssignedTaskName("CONFIRM_HEARING").build());

        org.mockito.Mockito.verify(jdbc).update(
                org.mockito.ArgumentMatchers.contains("job_data::jsonb ->> CAST(? AS text) = ?"),
                org.mockito.ArgumentMatchers.eq(java.sql.Timestamp.from(JobParking.PARKED_UNTIL.toInstant())),
                org.mockito.ArgumentMatchers.eq("CONFIRM_HEARING"), org.mockito.ArgumentMatchers.eq("hearingConfirmationId"),
                org.mockito.ArgumentMatchers.eq(id.toString()));
    }

    @Test
    void a_failure_parking_the_row_should_not_stop_the_park() {
        final org.springframework.jdbc.core.JdbcTemplate jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        org.mockito.Mockito.when(jdbc.update(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
        final JobParking withDatabase = new JobParking(meters, jdbc,
                org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class));
        final uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo running = uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo()
                .withJobData(jakarta.json.Json.createObjectBuilder().add("notificationId", java.util.UUID.randomUUID().toString()).build())
                .withAssignedTaskName("PROCESS_ENFORCEMENT_NOTIFICATION").build();

        final uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo next = withDatabase.parkAfter(() -> { }, running,
                EnforcementFlow.HEARING_RESULTED, java.util.UUID.randomUUID(), uk.gov.hmcts.cp.entity.FailureKind.REJECTED, "X");

        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }

    // a job with no record id in its job data has no row to find: only the task's result parks it
    @Test
    void a_job_without_a_record_id_should_not_touch_the_jobs_table() {
        final org.springframework.jdbc.core.JdbcTemplate jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        new JobParking(meters, jdbc, org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class))
                .parkRunningJob(uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo()
                        .withJobData(jakarta.json.Json.createObjectBuilder().add("other", "x").build()).withAssignedTaskName("T").build());

        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }
}
