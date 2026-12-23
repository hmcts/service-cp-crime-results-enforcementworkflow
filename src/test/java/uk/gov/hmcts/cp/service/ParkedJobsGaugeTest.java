package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Feature 008 (R10; tasks T011): the gauge of jobs parked now, per flow, refreshed from the jobs table and cached. */
class ParkedJobsGaugeTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ParkedJobsGauge gauge = new ParkedJobsGauge(jdbc, meters);

    @Test
    void a_refresh_should_count_the_parked_jobs_per_flow() throws SQLException {
        rows(new Object[][] {{NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION, 2L},
            {ResultNotificationTasks.MATCH_RESULT_NOTIFICATION, 1L}, {ResultNotificationTasks.UPLOAD_CASE_MATERIAL, 3L},
            {"SOME_OTHER_TASK", 9L}});

        gauge.refresh();

        assertThat(gauge.parked(EnforcementFlow.HEARING_RESULTED)).isEqualTo(2);
        assertThat(gauge.parked(EnforcementFlow.RESULT_NOTIFICATION)).isEqualTo(4);
        assertThat(gauge.parked(EnforcementFlow.GOB_DATA)).isZero();
        assertThat(meters.get(ParkedJobsGauge.PARKED_GAUGE).tag("flow", "RESULT_NOTIFICATION").gauge().value()).isEqualTo(4.0);
    }

    @Test
    void a_failed_read_should_keep_the_last_values() throws SQLException {
        rows(new Object[][] {{NotificationTasks.PUBLISH_GOB_DATA, 1L}});
        gauge.refresh();
        doThrow(new DataAccessResourceFailureException("database down")).when(jdbc)
                .query(anyString(), any(RowCallbackHandler.class), any(Object[].class));

        gauge.refresh();

        assertThat(gauge.parked(EnforcementFlow.GOB_DATA)).isEqualTo(1);
    }

    private void rows(final Object[][] rows) throws SQLException {
        final ResultSet resultSet = mock(ResultSet.class);
        doAnswer(invocation -> {
            final RowCallbackHandler handler = invocation.getArgument(1);
            for (final Object[] row : rows) {
                when(resultSet.getString(1)).thenReturn((String) row[0]);
                when(resultSet.getLong(2)).thenReturn((Long) row[1]);
                handler.processRow(resultSet);
            }
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));
    }
}
