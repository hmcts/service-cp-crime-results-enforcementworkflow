package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 008 (FR-023, research R9; tasks T055): the team email's wait limits and sweep interval. */
class ResultNotificationPropertiesTest {

    private final ResultNotificationProperties properties = new ResultNotificationProperties();

    @Test
    void wait_limits_should_default_to_30_minutes_swept_every_minute() {
        assertThat(properties.getDocWaitLimit()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getEmailWaitLimit()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getWaitSweepInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.isWaitsPositive()).isTrue();
    }

    @Test
    void a_wait_limit_that_is_not_positive_should_be_invalid() {
        properties.setEmailWaitLimit(Duration.ZERO);
        assertThat(properties.isWaitsPositive()).isFalse();

        properties.setEmailWaitLimit(Duration.ofMinutes(30));
        properties.setDocWaitLimit(Duration.ofMinutes(-1));
        assertThat(properties.isWaitsPositive()).isFalse();

        properties.setDocWaitLimit(null);
        assertThat(properties.isWaitsPositive()).isFalse();
    }
}
