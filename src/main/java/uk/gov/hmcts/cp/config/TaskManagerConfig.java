package uk.gov.hmcts.cp.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.taskmanager.domain.executor.JobExecutor;
import uk.gov.hmcts.cp.taskmanager.persistence.entity.Job;
import uk.gov.hmcts.cp.taskmanager.persistence.service.JobService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

/**
 * cp-task-manager (feature 003, research R10). The library registers its own entity package for scanning, which
 * would replace the default scan of this service's entities, so both packages are listed here. Its schema is created
 * by this service's Flyway migrations (V1.006, V1.007; {@code taskmanager.schema.enabled=false}).
 *
 * <p>Feature 008 (FR-028): this configuration supplies the job executor, so the library's own backs off
 * ({@code @ConditionalOnMissingBean}): the library's {@link JobExecutor}, built as the library builds it, while the
 * umbrella enforcement feature flag is on; a {@link PausedJobExecutor}, which picks up no job, while it is off. The flag
 * is read through {@link EnforcementFlag}, as everywhere else (feature 008 review: a {@code @ConditionalOnProperty}
 * compares the text, so {@code 0} or {@code off} would have left the executor running while the rest read "off").
 */
@Slf4j
@Configuration
@EntityScan(basePackageClasses = {HearingResultSubmissionEntity.class, Job.class})
public class TaskManagerConfig {

    @Bean
    public JobExecutor jobExecutor(final JobService jobService, final TaskRegistry taskRegistry,
                                   final PlatformTransactionManager transactionManager,
                                   @Qualifier("jobExecutorThreadPool") final ThreadPoolTaskExecutor threadPool,
                                   final EnforcementFlag enforcement) {
        final JobExecutor executor;
        if (enforcement.isEnabled()) {
            executor = new JobExecutor(jobService, taskRegistry, transactionManager, threadPool);
        } else {
            log.info("Enforcement is off ({}=false): cp-task-manager picks up no job", EnforcementFlag.PROPERTY);
            executor = new PausedJobExecutor(jobService, taskRegistry, transactionManager, threadPool);
        }
        return executor;
    }
}
