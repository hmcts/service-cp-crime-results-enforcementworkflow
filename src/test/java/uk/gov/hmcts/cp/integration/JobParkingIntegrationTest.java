package uk.gov.hmcts.cp.integration;

import jakarta.json.Json;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.cp.integration.support.ParkingProbeTask;
import uk.gov.hmcts.cp.service.JobParking;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.STARTED;

/**
 * Feature 008 (Q4, R1, R10; tasks T012): a job parked after its last retry stays in the jobs table with one attempt
 * and a start time of 1 Jan 2050, is not picked up, and runs exactly once after support's restart SQL
 * (contracts/parked-job.md: the job is found by the row id in its job data).
 */
class JobParkingIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    /** contracts/parked-job.md, with the flow's job data key and the row id as parameters. */
    private static final String RESTART_SQL = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL,"
            + " worker_lock_time = NULL WHERE job_data::jsonb ->> ? = ? AND assigned_task_start_time = '2050-01-01T00:00:00Z'";

    @Autowired
    private ExecutionService executionService;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aParkedJobShouldWaitUntilRestartedAndThenRunOnce() {
        ParkingProbeTask.reset();
        final UUID rowId = UUID.randomUUID();
        executionService.executeWith(executionInfo()
                .withJobData(Json.createObjectBuilder().add("notificationId", rowId.toString()).build())
                .withAssignedTaskName(ParkingProbeTask.NAME).withAssignedTaskStartTime(ZonedDateTime.now())
                .withExecutionStatus(STARTED).build());

        // first attempt retried, the last one parked
        await().atMost(PROCESSING_TIMEOUT).until(() -> ParkingProbeTask.runs() == 2 && parked(rowId).size() == 1);
        final Map<String, Object> job = parked(rowId).getFirst();
        assertThat(((Number) job.get("retry_attempts_remaining")).intValue()).isEqualTo(1);
        assertThat(job.get("worker_id")).isNull();

        // parked: not picked up again by itself
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(4)).until(() -> ParkingProbeTask.runs() == 2);

        ParkingProbeTask.completeNextRun();
        assertThat(jdbc.update(RESTART_SQL, "notificationId", rowId.toString())).isEqualTo(1);

        await().atMost(PROCESSING_TIMEOUT).until(() -> ParkingProbeTask.runs() == 3 && jobs(rowId).isEmpty());
    }

    private List<Map<String, Object>> parked(final UUID rowId) {
        return jdbc.queryForList("SELECT retry_attempts_remaining, worker_id FROM jobs WHERE job_data::jsonb ->> 'notificationId' = ?"
                + " AND assigned_task_start_time = ?", rowId.toString(), Timestamp.from(JobParking.PARKED_UNTIL.toInstant()));
    }

    private List<Map<String, Object>> jobs(final UUID rowId) {
        return jdbc.queryForList("SELECT job_id FROM jobs WHERE job_data::jsonb ->> 'notificationId' = ?", rowId.toString());
    }
}
