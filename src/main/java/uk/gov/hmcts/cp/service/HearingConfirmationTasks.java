package uk.gov.hmcts.cp.service;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.UUID;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.STARTED;

/**
 * The {@code CONFIRM_HEARING} job of a hearing confirmation row (feature 008, research R8): its job data holds the row
 * id only. cp-task-manager returns no job id, so a newer event finds the row's job by that id (data-model §4).
 */
@Component
@RequiredArgsConstructor
public class HearingConfirmationTasks {

    public static final String CONFIRM_HEARING = "CONFIRM_HEARING";
    private static final String HEARING_CONFIRMATION_ID = "hearingConfirmationId";

    private static final String JOBS_OF_ROW = "SELECT count(*) FROM jobs WHERE assigned_task_name = ?"
            + " AND job_data::jsonb ->> 'hearingConfirmationId' = ?";
    /** A job no worker holds: run it now, with all its attempts again. A running job is left to its run. */
    private static final String RESTART_IDLE_JOB = "UPDATE jobs SET assigned_task_start_time = ?, retry_attempts_remaining = ?"
            + " WHERE assigned_task_name = ? AND job_data::jsonb ->> 'hearingConfirmationId' = ? AND worker_id IS NULL";

    /** A job that will run by itself: waiting (no worker, not parked) or running with a lock taken after the cutoff. */
    private static final String HEALTHY_JOBS_OF_ROW = "SELECT count(*) FROM jobs WHERE assigned_task_name = ?"
            + " AND job_data::jsonb ->> 'hearingConfirmationId' = ? AND assigned_task_start_time < ?"
            + " AND (worker_id IS NULL OR worker_lock_time >= ?)";
    private static final String RELEASE_JOB = "UPDATE jobs SET assigned_task_start_time = ?, worker_id = NULL, worker_lock_time = NULL,"
            + " retry_attempts_remaining = ? WHERE assigned_task_name = ? AND job_data::jsonb ->> 'hearingConfirmationId' = ?";

    private final ExecutionService executionService;
    private final TaskRegistry taskRegistry;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    /** Queues the row's job; runs in the caller's transaction (saved with the row, before the message is acknowledged). */
    public void queue(final UUID hearingConfirmationId) {
        executionService.executeWith(executionInfo()
                .withJobData(Json.createObjectBuilder().add(HEARING_CONFIRMATION_ID, hearingConfirmationId.toString()).build())
                .withAssignedTaskName(CONFIRM_HEARING)
                .withAssignedTaskStartTime(ZonedDateTime.now(clock))
                .withExecutionStatus(STARTED)
                .build());
    }

    /**
     * A newer event for the row (FR-021): its waiting or parked job runs now with all its attempts; a completed job (none
     * left) gets a new one; a job a worker is running is left alone (its version-checked outcome write fails and it runs
     * again with the newer data). Runs in the caller's transaction.
     */
    public void runNow(final UUID hearingConfirmationId) {
        final Integer jobs = jdbc.queryForObject(JOBS_OF_ROW, Integer.class, CONFIRM_HEARING, hearingConfirmationId.toString());
        if (jobs == null || jobs == 0) {
            queue(hearingConfirmationId);
        } else {
            jdbc.update(RESTART_IDLE_JOB, Timestamp.from(clock.instant()), taskRegistry.findRetryAttemptsRemainingFor(CONFIRM_HEARING),
                    CONFIRM_HEARING, hearingConfirmationId.toString());
        }
    }

    /**
     * Found in the feature 008 review: a RECEIVED row (newer data waiting to be sent) can be left without a runnable job
     * when a newer event arrives in the window where cp-task-manager is finishing the previous run (it deletes or parks the
     * job after the task's own status write has committed), or while the job is still locked by a pod that stopped
     * (cp-task-manager never releases such a lock). For a row RECEIVED since before {@code cutoff}: a job waiting, or
     * running with a lock taken after {@code cutoff}, is left alone; a job parked or locked since before {@code cutoff} is
     * released to run now with all its attempts; with no job at all, a new one is queued. Runs in the caller's transaction.
     *
     * @return true when the row's job was released or queued
     */
    public boolean recover(final UUID hearingConfirmationId, final java.time.Instant cutoff) {
        final String id = hearingConfirmationId.toString();
        final Integer healthy = jdbc.queryForObject(HEALTHY_JOBS_OF_ROW, Integer.class, CONFIRM_HEARING, id,
                Timestamp.from(JobParking.PARKED_UNTIL.toInstant()), Timestamp.from(cutoff));
        boolean recovered = false;
        if (healthy == null || healthy == 0) {
            final int released = jdbc.update(RELEASE_JOB, Timestamp.from(clock.instant()),
                    taskRegistry.findRetryAttemptsRemainingFor(CONFIRM_HEARING), CONFIRM_HEARING, id);
            if (released == 0) {
                queue(hearingConfirmationId);
            }
            recovered = true;
        }
        return recovered;
    }

    public static UUID hearingConfirmationIdOf(final JsonObject jobData) {
        return UUID.fromString(jobData.getString(HEARING_CONFIRMATION_ID));
    }
}
