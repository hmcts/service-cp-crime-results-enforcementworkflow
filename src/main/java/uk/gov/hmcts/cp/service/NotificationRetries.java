package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.COMPLETED;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Retry and stored-failure handling shared by the notification tasks (feature 003, FR-015, research R10): a failing
 * stage is retried with back-off ({@code cp.notification.retry-durations}, or {@code publish-retry-durations} for Task 2);
 * after the last retry it is parked (feature 008, Q4): stored with failure kind {@code NOT_DELIVERED} (every failure
 * retried here never reached Libra) and the job kept, starting in 2050, until support restarts it. Feature 008 removed
 * the unused automatic replay schedule (R7).
 *
 * <p>cp-task-manager runs a job only while its {@code retry_attempts_remaining} is above 0, and gives a new job as many
 * attempts as there are retry durations, decrementing on each retry. A retry scheduled from the run that sees 1 would
 * leave an orphan job that never runs. So the library is given the configured back-offs plus one trailing entry, and the
 * run that sees 1 attempt remaining is the last: first attempt + one retry per configured back-off (spec FR-015).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRetries {

    private final NotificationProperties properties;
    private final NotificationStore store;
    private final JobParking parking;

    /** Task 1 (process a share): {@code cp.notification.retry-durations}, 10, 60 and 300 s by default (Q5). */
    public Optional<List<Long>> retryDurationsInSecs() {
        return withTrailingEntry(properties.getRetryDurations());
    }

    /** Task 2 (publish GOB data): {@code cp.notification.publish-retry-durations}, 5, 10 and 20 s by default (Q5, feature 008). */
    public Optional<List<Long>> publishRetryDurationsInSecs() {
        return withTrailingEntry(properties.getPublishRetryDurations());
    }

    private static Optional<List<Long>> withTrailingEntry(final List<Duration> backOffs) {
        final List<Long> durations = new ArrayList<>(backOffs.stream().map(Duration::toSeconds).toList());
        durations.add(durations.getLast()); // the trailing entry: its attempt is the last run, never a retry (see above)
        return Optional.of(durations);
    }

    /**
     * Retries the stage when attempts remain. After the last retry the notification is parked (feature 008, Q4, FR-009):
     * {@code STORED_FAILURE} with kind {@code NOT_DELIVERED} (every failure retried here never reached Libra) and the job
     * kept, starting in 2050. A notification that no longer exists ends the job. {@code error} is a code only.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // an unreadable notification (database down) is still parked
    public ExecutionInfo retryOrStore(final ExecutionInfo executionInfo, final UUID notificationId, final FailedStage stage,
                                      final String error) {
        final Integer remaining = executionInfo.getRetryAttemptsRemaining();
        final ExecutionInfo next;
        if (remaining != null && remaining > 1) {
            next = executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build();
        } else {
            boolean exists;
            try {
                exists = store.find(notificationId).isPresent();
            } catch (RuntimeException e) {
                log.error("Notification {}: could not be read before parking ({})", notificationId, e.getClass().getSimpleName());
                exists = true;
            }
            next = exists ? park(executionInfo, notificationId, stage, FailureKind.NOT_DELIVERED, error) : completed(executionInfo);
        }
        return next;
    }

    /**
     * Feature 008 (Q4, FR-009, FR-012): parks the notification's job: its status becomes {@code STORED_FAILURE} with the
     * stage, kind and code, and the job stays, starting in 2050, even when the status cannot be saved.
     */
    public ExecutionInfo park(final ExecutionInfo executionInfo, final UUID notificationId, final FailedStage stage,
                              final FailureKind kind, final String code) {
        final EnforcementFlow flow = stage == FailedStage.PUBLISH ? EnforcementFlow.GOB_DATA : EnforcementFlow.HEARING_RESULTED;
        return parking.parkAfter(() -> store.markStoredFailure(notificationId, stage, code, kind), executionInfo, flow,
                notificationId, kind, code);
    }

    /** The job stays parked (already counted and logged by whoever parked it). */
    public static ExecutionInfo keepParked(final ExecutionInfo executionInfo) {
        return executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(false)
                .withAssignedTaskStartTime(JobParking.PARKED_UNTIL).build();
    }

    public static ExecutionInfo completed(final ExecutionInfo executionInfo) {
        return executionInfo().from(executionInfo).withExecutionStatus(COMPLETED).withShouldRetry(false).build();
    }
}
