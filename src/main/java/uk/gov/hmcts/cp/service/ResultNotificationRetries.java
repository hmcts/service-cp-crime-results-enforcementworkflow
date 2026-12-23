package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.ResultNotificationProperties;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.COMPLETED;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Retry handling for feature 005's own task chain (research.md R4, R11): a failing stage is retried with back-off
 * ({@code cp.result-notification.retry-durations}). Since feature 008 (FR-022, research R9), after the last retry the
 * row's failed state is saved ({@code DOC_FAILED}/{@code EMAIL_FAILED}, kind and code) and the job is <b>parked</b>, not
 * completed: support restarts it once the cause is fixed, and the restart runs only the failed step and those after it.
 */
@Component
@RequiredArgsConstructor
public class ResultNotificationRetries {

    private final ResultNotificationProperties properties;
    private final JobParking parking;

    public Optional<List<Long>> retryDurationsInSecs() {
        final List<Long> durations = new ArrayList<>(properties.getRetryDurations().stream().map(Duration::toSeconds).toList());
        durations.add(durations.getLast()); // the trailing entry's attempt is the last run, never a retry
        return Optional.of(durations);
    }

    /**
     * Retries the stage when attempts remain; otherwise saves the failure via {@code storeFailure} and parks the job
     * (kind {@code NOT_DELIVERED}, code {@code error}). The job is parked even when the failure cannot be saved (FR-012).
     */
    public ExecutionInfo retryOrPark(final ExecutionInfo executionInfo, final UUID id, final String error,
                                     final BiConsumer<UUID, String> storeFailure) {
        final Integer remaining = executionInfo.getRetryAttemptsRemaining();
        final ExecutionInfo next;
        if (remaining != null && remaining > 1) {
            next = executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build();
        } else {
            next = park(executionInfo, id, FailureKind.NOT_DELIVERED, error, () -> storeFailure.accept(id, error));
        }
        return next;
    }

    /** Saves the failure via {@code statusWrite} and parks the job at once, retries or not. */
    public ExecutionInfo park(final ExecutionInfo executionInfo, final UUID id, final FailureKind kind, final String code,
                              final Runnable statusWrite) {
        return parking.parkAfter(statusWrite, executionInfo, EnforcementFlow.RESULT_NOTIFICATION, id, kind, code);
    }

    public static ExecutionInfo completed(final ExecutionInfo executionInfo) {
        return executionInfo().from(executionInfo).withExecutionStatus(COMPLETED).withShouldRetry(false).build();
    }
}
