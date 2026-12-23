package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The number of jobs parked now, per flow: {@code enforcement_jobs_parked_current{flow}} (feature 008, research R10). The
 * counter of parks starts again from 0 when a pod restarts; this gauge reads the jobs table, so an alert on "more than 0
 * parked" keeps firing until support restarts the jobs. It is refreshed on the stale sweeper's schedule and the value is
 * cached, so a metrics scrape never queries the database.
 */
@Slf4j
@Component
public class ParkedJobsGauge {

    /** Micrometer name; Prometheus shows it as {@code enforcement_jobs_parked_current}. */
    public static final String PARKED_GAUGE = "enforcement.jobs.parked.current";

    private static final String COUNT_BY_TASK = "SELECT assigned_task_name, count(*) FROM jobs"
            + " WHERE assigned_task_start_time = ? GROUP BY assigned_task_name";

    private final JdbcTemplate jdbc;
    private final Map<EnforcementFlow, AtomicLong> parkedByFlow = new EnumMap<>(EnforcementFlow.class);

    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops") // one value per flow, once at startup
    public ParkedJobsGauge(final JdbcTemplate jdbc, final MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        for (final EnforcementFlow flow : EnforcementFlow.values()) {
            final AtomicLong value = new AtomicLong();
            parkedByFlow.put(flow, value);
            Gauge.builder(PARKED_GAUGE, value, AtomicLong::get).tag("flow", flow.name())
                    .description("Enforcement jobs parked now, waiting for support").register(meterRegistry);
        }
    }

    /** Re-reads the parked jobs; a failure keeps the last values and is logged with its class only. */
    @Scheduled(fixedDelayString = "${cp.hearing-result.stale-sending-sweep-interval}")
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // a failed read must not stop the schedule
    public void refresh() {
        try {
            final Map<EnforcementFlow, Long> counts = new EnumMap<>(EnforcementFlow.class);
            jdbc.query(COUNT_BY_TASK, row -> {
                final long count = row.getLong(2);
                EnforcementFlow.ofTask(row.getString(1)).ifPresent(flow -> counts.merge(flow, count, Long::sum));
            }, Timestamp.from(JobParking.PARKED_UNTIL.toInstant()));
            parkedByFlow.forEach((flow, value) -> value.set(counts.getOrDefault(flow, 0L)));
        } catch (RuntimeException e) {
            log.warn("Parked jobs could not be counted ({})", e.getClass().getSimpleName());
        }
    }

    /** The cached value for a flow (for tests and diagnostics). */
    public long parked(final EnforcementFlow flow) {
        return parkedByFlow.get(flow).get();
    }
}
