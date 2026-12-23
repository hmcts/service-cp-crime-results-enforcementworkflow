package uk.gov.hmcts.cp.config;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.cp.taskmanager.domain.executor.JobExecutor;
import uk.gov.hmcts.cp.taskmanager.persistence.service.JobService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

/**
 * cp-task-manager's job executor with its polling switched off: it picks up no job. Used instead of the library's own
 * executor while the umbrella enforcement feature flag is off (feature 008, FR-028; {@link TaskManagerConfig}). Every
 * job in this service is enforcement work, so none runs; jobs already in the table wait, unchanged, until the flag is
 * turned on again.
 */
public class PausedJobExecutor extends JobExecutor {

    public PausedJobExecutor(final JobService jobService, final TaskRegistry taskRegistry,
                             final PlatformTransactionManager transactionManager, final ThreadPoolTaskExecutor threadPool) {
        super(jobService, taskRegistry, transactionManager, threadPool);
    }

    /** Picks up nothing (the library's scheduled poll would assign and run due jobs). */
    @Override
    public void checkAndAssignJobs() {
        // intentionally empty: enforcement is off
    }
}
