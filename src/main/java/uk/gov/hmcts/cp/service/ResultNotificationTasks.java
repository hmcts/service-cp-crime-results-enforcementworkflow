package uk.gov.hmcts.cp.service;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.UUID;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.STARTED;

/**
 * Task names and job data of feature 005's own, fully independent task chain (research.md R4, FR-010): job data
 * holds an id only, never results or payload data - a trigger notification id for {@link #queueResolve}, and this
 * feature's own {@code enforcement_result_notification} row id for every later stage.
 */
@Component
@RequiredArgsConstructor
public class ResultNotificationTasks {

    public static final String RESOLVE_RESULT_NOTIFICATION = "RESOLVE_RESULT_NOTIFICATION";
    public static final String MATCH_RESULT_NOTIFICATION = "MATCH_RESULT_NOTIFICATION";
    public static final String DISPATCH_RESULT_NOTIFICATION_EMAIL = "DISPATCH_RESULT_NOTIFICATION_EMAIL";
    public static final String UPLOAD_CASE_MATERIAL = "UPLOAD_CASE_MATERIAL";
    private static final String TRIGGER_NOTIFICATION_ID = "triggerNotificationId";
    private static final String RESULT_NOTIFICATION_ID = "resultNotificationId";

    private final ExecutionService executionService;
    private final Clock clock;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Queues resolution of a share/reshare trigger (feature 003's own notification id); runs in the caller's transaction. */
    public void queueResolve(final UUID triggerNotificationId) {
        queue(RESOLVE_RESULT_NOTIFICATION, TRIGGER_NOTIFICATION_ID, triggerNotificationId);
    }

    public void queueMatch(final UUID resultNotificationId) {
        queue(MATCH_RESULT_NOTIFICATION, RESULT_NOTIFICATION_ID, resultNotificationId);
    }

    public void queueDispatchEmail(final UUID resultNotificationId) {
        queue(DISPATCH_RESULT_NOTIFICATION_EMAIL, RESULT_NOTIFICATION_ID, resultNotificationId);
    }

    /** FR-020: queued alongside, never instead of, {@link #queueDispatchEmail} - the two run fully independently. */
    public void queueUploadCaseMaterial(final UUID resultNotificationId) {
        queue(UPLOAD_CASE_MATERIAL, RESULT_NOTIFICATION_ID, resultNotificationId);
    }

    public static UUID triggerNotificationIdOf(final JsonObject jobData) {
        return UUID.fromString(jobData.getString(TRIGGER_NOTIFICATION_ID));
    }

    public static UUID resultNotificationIdOf(final JsonObject jobData) {
        return UUID.fromString(jobData.getString(RESULT_NOTIFICATION_ID));
    }

    /**
     * Feature 008 (R9): a job for {@code task} that is parked from the start (start time {@link JobParking#PARKED_UNTIL}),
     * for a step that failed outside a job (a reply or the wait sweeper); support restarts it like any parked job. Runs in
     * the caller's transaction.
     */
    public void queueParked(final String task, final UUID resultNotificationId) {
        queue(task, RESULT_NOTIFICATION_ID, resultNotificationId, JobParking.PARKED_UNTIL);
    }

    /**
     * Feature 008: drops the row's parked MATCH and DISPATCH jobs, for a late {@code notification-sent} after a park (the
     * email went: nothing to restart, and the job would still count as parked).
     */
    public void dropParked(final UUID resultNotificationId) {
        jdbc.update("DELETE FROM jobs WHERE job_data::jsonb ->> 'resultNotificationId' = ? AND assigned_task_name IN (?, ?)"
                + " AND assigned_task_start_time = ?", resultNotificationId.toString(), MATCH_RESULT_NOTIFICATION,
                DISPATCH_RESULT_NOTIFICATION_EMAIL, java.sql.Timestamp.from(JobParking.PARKED_UNTIL.toInstant()));
    }

    private void queue(final String task, final String key, final UUID id) {
        queue(task, key, id, ZonedDateTime.now(clock));
    }

    private void queue(final String task, final String key, final UUID id, final ZonedDateTime startTime) {
        executionService.executeWith(executionInfo()
                .withJobData(Json.createObjectBuilder().add(key, id.toString()).build())
                .withAssignedTaskName(task)
                .withAssignedTaskStartTime(startTime)
                .withExecutionStatus(STARTED)
                .build());
    }
}
