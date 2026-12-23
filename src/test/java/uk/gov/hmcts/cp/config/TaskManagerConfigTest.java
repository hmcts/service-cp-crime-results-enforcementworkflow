package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.cp.taskmanager.domain.executor.JobExecutor;
import uk.gov.hmcts.cp.taskmanager.persistence.service.JobService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Feature 008 (FR-028; review): the job executor follows {@link EnforcementFlag}, the one reading of the flag, so a value
 * such as {@code 0} or {@code off} pauses the jobs exactly as it stops the listeners and the endpoint.
 */
class TaskManagerConfigTest {

    private final TaskManagerConfig config = new TaskManagerConfig();

    @Test
    void enforcement_on_should_run_the_librarys_executor() {
        assertThat(executor(true)).isExactlyInstanceOf(JobExecutor.class);
    }

    @Test
    void enforcement_off_should_pause_every_job() {
        assertThat(executor(false)).isInstanceOf(PausedJobExecutor.class);
    }

    private JobExecutor executor(final boolean enabled) {
        return config.jobExecutor(mock(JobService.class), mock(TaskRegistry.class), mock(PlatformTransactionManager.class),
                mock(ThreadPoolTaskExecutor.class), new EnforcementFlag(enabled));
    }
}
