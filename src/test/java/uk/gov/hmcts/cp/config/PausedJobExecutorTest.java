package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.cp.taskmanager.persistence.service.JobService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Feature 008 (FR-028): while enforcement is off the job executor picks up nothing. */
class PausedJobExecutorTest {

    @Test
    void a_poll_should_not_touch_the_jobs_table() {
        final JobService jobService = mock(JobService.class);
        final TaskRegistry taskRegistry = mock(TaskRegistry.class);
        final ThreadPoolTaskExecutor threadPool = mock(ThreadPoolTaskExecutor.class);

        new PausedJobExecutor(jobService, taskRegistry, mock(PlatformTransactionManager.class), threadPool).checkAndAssignJobs();

        verifyNoInteractions(jobService, taskRegistry, threadPool);
    }

    @Test
    void the_flag_should_state_on_or_off() {
        assertThat(new EnforcementFlag(true).state()).isEqualTo("on");
        assertThat(new EnforcementFlag(false).state()).isEqualTo("off");
        assertThat(new EnforcementFlag(false).isEnabled()).isFalse();
    }
}
