package uk.gov.hmcts.cp.integration.support;

import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.service.EnforcementFlow;
import uk.gov.hmcts.cp.service.JobParking;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.task.ExecutableTask;
import uk.gov.hmcts.cp.taskmanager.service.task.Task;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.COMPLETED;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Test-only task for {@code JobParkingIntegrationTest} (feature 008, T012): fails and is retried while attempts remain,
 * is parked through {@link JobParking} on its last attempt, and completes once the test says it may (after a restart).
 * Picked up by component scanning in every test context; only that test queues it.
 */
@Component
@Task(ParkingProbeTask.NAME)
public class ParkingProbeTask implements ExecutableTask {

    public static final String NAME = "PARKING_PROBE";

    private static final AtomicInteger RUNS = new AtomicInteger();
    private static final AtomicBoolean COMPLETE_NEXT = new AtomicBoolean();

    private final JobParking parking;

    public ParkingProbeTask(final JobParking parking) {
        this.parking = parking;
    }

    public static void reset() {
        RUNS.set(0);
        COMPLETE_NEXT.set(false);
    }

    public static int runs() {
        return RUNS.get();
    }

    public static void completeNextRun() {
        COMPLETE_NEXT.set(true);
    }

    /** Two attempts: the first is retried after 1 s, the second is the last. */
    @Override
    public Optional<List<Long>> getRetryDurationsInSecs() {
        return Optional.of(List.of(1L, 1L));
    }

    @Override
    public ExecutionInfo execute(final ExecutionInfo executionInfo) {
        RUNS.incrementAndGet();
        final ExecutionInfo next;
        if (COMPLETE_NEXT.get()) {
            next = executionInfo().from(executionInfo).withExecutionStatus(COMPLETED).withShouldRetry(false).build();
        } else if (executionInfo.getRetryAttemptsRemaining() != null && executionInfo.getRetryAttemptsRemaining() > 1) {
            next = executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build();
        } else {
            next = parking.park(executionInfo, EnforcementFlow.HEARING_RESULTED,
                    UUID.fromString(executionInfo.getJobData().getString("notificationId")), FailureKind.NOT_DELIVERED, "PROBE");
        }
        return next;
    }
}
