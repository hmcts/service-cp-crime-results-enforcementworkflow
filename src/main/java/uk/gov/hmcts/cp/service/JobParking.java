package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;

import java.sql.Timestamp;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.UUID;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Parks a job (feature 008, Q4, research R1, R10; ADR-006): the result cp-task-manager keeps as the same job, with the
 * same task name, not retried, starting on 1 Jan 2050, so it never runs by itself; support brings the start time forward
 * to run it again. Every park writes one {@code ERROR} line ({@code PARKED flow=… stage=… id=… kind=… code=…}, ids and
 * codes only, FR-025) and increments {@code enforcement_jobs_parked_total{flow,kind}}.
 *
 * <p>cp-task-manager keeps the job's remaining attempts when the task name stays the same: a job parked after its last
 * retry keeps one attempt, so a restart runs it once; a job parked at once keeps the attempts it had not used.
 */
@Slf4j
@Component
public class JobParking {

    /** The start time of a parked job. */
    public static final ZonedDateTime PARKED_UNTIL = ZonedDateTime.of(2050, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    /** Micrometer name; Prometheus shows it as {@code enforcement_jobs_parked_total}. */
    public static final String PARKED_COUNTER = "enforcement.jobs.parked";

    /** cp-task-manager's jobs table: the running job, by its task name and the record id in its job data. */
    private static final String PARK_RUNNING_JOB = "UPDATE jobs SET assigned_task_start_time = ? WHERE assigned_task_name = ?"
            + " AND job_data::jsonb ->> %s = ?";

    private final MeterRegistry meterRegistry;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;

    /** For unit tests: parks through the task's result only (no database). */
    public JobParking(final MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.jdbc = null;
        this.requiresNew = null;
    }

    @Autowired
    public JobParking(final MeterRegistry meterRegistry, final JdbcTemplate jdbc, final PlatformTransactionManager transactionManager) {
        this.meterRegistry = meterRegistry;
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Parks the running job's row in its own transaction, before the flow's parked status is written (found in the
     * feature 008 review): cp-task-manager writes the task's result to the job row only after the task returns, in its
     * own transaction. If that write failed after the parked status had committed, the job would run again at once, and
     * a run that finds a parked status is taken as a restart by support, which could resend an "outcome unknown" request.
     * Parked first, the job never runs by itself whatever happens next. The executor holds no lock on the row while the
     * task runs (it changes the row only after the task returns), so this cannot block. A failure here is logged; the
     * task's parked result still parks the job.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // the park must go on whatever happens here
    public void parkRunningJob(final ExecutionInfo current) {
        final java.util.Optional<String> key = JobLogContext.recordIdKeyOf(current.getJobData());
        if (jdbc != null && key.isPresent()) {
            try {
                requiresNew.executeWithoutResult(status -> jdbc.update(PARK_RUNNING_JOB.formatted("'" + key.get() + "'"),
                        Timestamp.from(PARKED_UNTIL.toInstant()), current.getAssignedTaskName(),
                        current.getJobData().getString(key.get())));
            } catch (RuntimeException e) {
                log.error("Job {} of {} could not be parked before its status ({})", current.getAssignedTaskName(),
                        current.getJobData().getString(key.get()), e.getClass().getSimpleName());
            }
        }
    }

    /** The parked result for {@code current}; {@code code} is a code, never payload or free text. */
    public ExecutionInfo park(final ExecutionInfo current, final EnforcementFlow flow, final UUID recordId,
                              final FailureKind kind, final String code) {
        recordPark(flow, current.getAssignedTaskName(), recordId, kind, code);
        return executionInfo().from(current).withExecutionStatus(INPROGRESS).withShouldRetry(false)
                .withAssignedTaskStartTime(PARKED_UNTIL).build();
    }

    /**
     * The {@code PARKED} line and the counter, for a park done outside a task's own result (the stale sweeper, R5).
     * {@code stage} is the task name.
     */
    public void recordPark(final EnforcementFlow flow, final String stage, final UUID recordId, final FailureKind kind,
                           final String code) {
        log.error("PARKED flow={} stage={} id={} kind={} code={}", flow, stage, recordId, kind, code);
        meterRegistry.counter(PARKED_COUNTER, "flow", flow.name(), "kind", kind.name()).increment();
    }

    /**
     * Saves the flow's status, then parks. If the status cannot be saved (database down), the job is still parked
     * (FR-012): the failure is logged with its exception class only.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // any failure of the status write must not stop the park
    public ExecutionInfo parkAfter(final Runnable statusWrite, final ExecutionInfo current, final EnforcementFlow flow,
                                   final UUID recordId, final FailureKind kind, final String code) {
        parkRunningJob(current);
        try {
            statusWrite.run();
        } catch (RuntimeException e) {
            log.error("Status of {} {} could not be saved before parking ({})", flow, recordId, e.getClass().getSimpleName());
        }
        return park(current, flow, recordId, kind, code);
    }
}
