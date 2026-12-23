package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * Feature 008 (FR-005, research R5, R8): parks a hearing confirmation left SENDING because the pod stopped mid-call.
 * In one transaction the row becomes PARKED (outcome unknown, {@code INTERRUPTED}) and its {@code CONFIRM_HEARING} job,
 * still locked by the stopped worker, is parked: start time 2050-01-01, lock cleared, one attempt. A job whose lock is
 * still fresh is left to its own run, as for a share (StaleSendingParker).
 */
@Component
@RequiredArgsConstructor
public class HearingConfirmationParker {

    private static final String FRESH_LOCKS = "SELECT count(*) FROM jobs WHERE assigned_task_name = ?"
            + " AND job_data::jsonb ->> 'hearingConfirmationId' = ? AND worker_lock_time >= ?";
    private static final String PARK_JOB = "UPDATE jobs SET assigned_task_start_time = ?, worker_id = NULL, worker_lock_time = NULL,"
            + " retry_attempts_remaining = 1 WHERE assigned_task_name = ? AND job_data::jsonb ->> 'hearingConfirmationId' = ?";

    private final HearingConfirmationRepository repository;
    private final JdbcTemplate jdbc;
    private final HearingConfirmationTasks tasks;

    /** True when the row was parked; false when it is no longer SENDING or its job is still running. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean parkInterrupted(final UUID id, final Instant cutoff, final Instant now) {
        final Integer fresh = jdbc.queryForObject(FRESH_LOCKS, Integer.class, HearingConfirmationTasks.CONFIRM_HEARING, id.toString(),
                Timestamp.from(cutoff));
        final boolean parked = (fresh == null || fresh == 0)
                && repository.parkIfSending(id, FailureKind.OUTCOME_UNKNOWN, ConfirmHearingTask.INTERRUPTED, now) == 1;
        if (parked) {
            jdbc.update(PARK_JOB, Timestamp.from(JobParking.PARKED_UNTIL.toInstant()), HearingConfirmationTasks.CONFIRM_HEARING,
                    id.toString());
        }
        return parked;
    }

    /**
     * Feature 008 review: a row RECEIVED since before {@code cutoff} whose job is gone, parked or stuck under a stopped
     * pod's lock gets a runnable job again ({@link HearingConfirmationTasks#recover}), in one transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recoverIfStuck(final UUID id, final Instant cutoff) {
        return repository.findById(id).filter(row -> row.getStatus() == HearingConfirmationStatus.RECEIVED)
                .map(row -> tasks.recover(id, cutoff)).orElse(false);
    }

    /** For the sweeper: the rows RECEIVED since before {@code cutoff}. */
    public java.util.List<UUID> receivedBefore(final Instant cutoff) {
        return repository.findByStatusUpdatedBefore(HearingConfirmationStatus.RECEIVED, cutoff);
    }

    /** For the sweeper: the rows SENDING since before {@code cutoff}. */
    public java.util.List<UUID> staleSending(final Instant cutoff) {
        return repository.findByStatusUpdatedBefore(HearingConfirmationStatus.SENDING, cutoff);
    }
}
