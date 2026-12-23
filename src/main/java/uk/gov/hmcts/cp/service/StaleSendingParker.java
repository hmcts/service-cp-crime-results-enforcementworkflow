package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.repository.EnforcementNotificationRepository;
import uk.gov.hmcts.cp.repository.HearingResultSubmissionRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Feature 008 (FR-005, research R5, data-model §3): parks a share whose submission was left SENDING because the pod
 * stopped mid-call. In one transaction the submission becomes FAILED (outcome unknown, {@code INTERRUPTED}), the
 * notification STORED_FAILURE ({@code PROCESS}, {@code OUTCOME_UNKNOWN}, code {@code INTERRUPTED}), and its job, still
 * locked by the stopped worker, is parked: start time 2050-01-01, lock cleared, one attempt.
 *
 * <p>When the job's lock is still fresh (younger than the stale threshold) nothing is changed: its own run finds the
 * SENDING row and parks the share itself. Changing the notification under a running job would make that run look like a
 * restart by support and resend a request whose outcome is unknown.
 */
@Component
@RequiredArgsConstructor
public class StaleSendingParker {

    /** cp-task-manager's jobs table: the share's job is found by the notification id in its job data. */
    private static final String FRESH_LOCKS = "SELECT count(*) FROM jobs WHERE assigned_task_name = ?"
            + " AND job_data::jsonb ->> 'notificationId' = ? AND worker_lock_time >= ?";
    private static final String PARK_JOB = "UPDATE jobs SET assigned_task_start_time = ?, worker_id = NULL, worker_lock_time = NULL,"
            + " retry_attempts_remaining = 1 WHERE assigned_task_name = ? AND job_data::jsonb ->> 'notificationId' = ?";

    /** The code stored on the notification and written in the {@code PARKED} line. */
    public static final String INTERRUPTED = "INTERRUPTED";

    private final HearingResultSubmissionRepository submissions;
    private final EnforcementNotificationRepository notifications;
    private final JdbcTemplate jdbc;
    private final NowsDataFailedOutbox nowsDataFailed;

    /** The notification id when the share was parked; empty when the row is no longer SENDING or its job is still running. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<UUID> park(final UUID submissionId, final Instant cutoff, final Instant now) {
        // feature 008 review: only the sweep that actually moves the row parks (two pods sweeping at once: one PARKED line)
        final Optional<UUID> notificationId = submissions.findById(submissionId)
                .filter(row -> row.getStatus() == SubmissionStatus.SENDING)
                .map(HearingResultSubmissionEntity::getCorrelationId)
                .filter(id -> !hasFreshLock(id, cutoff))
                .filter(id -> submissions.failIfSending(submissionId, SubmissionStore.OUTCOME_UNKNOWN_INTERRUPTED, now,
                        SubmissionStatus.FAILED, SubmissionStatus.SENDING, FailureKind.OUTCOME_UNKNOWN) > 0);
        notificationId.ifPresent(id -> {
            final boolean parked = notifications.parkIfProcessing(id, NotificationStatus.STORED_FAILURE, FailedStage.PROCESS,
                    FailureKind.OUTCOME_UNKNOWN, INTERRUPTED, NotificationStatus.PROCESSING) > 0;
            jdbc.update(PARK_JOB, Timestamp.from(JobParking.PARKED_UNTIL.toInstant()), NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION,
                    id.toString());
            // feature 008 (US5, R11): the held NOWs are told, in the same transaction, when the share was parked here
            if (parked) {
                nowsDataFailed.queue(id, FailedStage.PROCESS, FailureKind.OUTCOME_UNKNOWN);
            }
        });
        return notificationId;
    }

    private boolean hasFreshLock(final UUID notificationId, final Instant cutoff) {
        final Integer fresh = jdbc.queryForObject(FRESH_LOCKS, Integer.class, NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION,
                notificationId.toString(), Timestamp.from(cutoff));
        return fresh != null && fresh > 0;
    }
}
