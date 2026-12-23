package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 008 (R7, FR-013, tasks T013): after {@code V1.015} the unused automatic replay is gone from
 * {@code enforcement_notification} (both columns and their index), and after {@code V1.016} the table has
 * {@code failure_kind}. The context starting at all shows the entity matches the schema ({@code ddl-auto: validate}).
 */
class NotificationReplayRemovalIntegrationTest extends IntegrationTestBase {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void replayColumnsAndTheirIndexShouldBeGone() {
        assertThat(columns()).doesNotContain("next_replay_at", "replay_count");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = 'idx_en_replay_due'", Integer.class))
                .isZero();
    }

    @Test
    void failureKindColumnShouldExist() {
        assertThat(columns()).contains("failure_kind", "failed_stage", "last_error");
    }

    private List<String> columns() {
        return jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name = 'enforcement_notification'",
                String.class);
    }
}
