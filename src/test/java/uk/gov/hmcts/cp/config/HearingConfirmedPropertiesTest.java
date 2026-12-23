package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 008 (Q5, research R8; tasks T061): the confirmation's retries and stale sweep. */
class HearingConfirmedPropertiesTest {

    private final HearingConfirmedProperties properties = new HearingConfirmedProperties();

    @Test
    void defaults_should_be_5_10_20_seconds_and_a_5_minute_stale_threshold_swept_every_minute() {
        assertThat(properties.getRetryDurations()).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(20));
        assertThat(properties.getStaleSendingThreshold()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.getStaleSendingSweepInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.isDurationsPositive()).isTrue();
    }

    @Test
    void empty_or_non_positive_durations_should_be_invalid() {
        properties.setRetryDurations(new ArrayList<>());
        assertThat(properties.isDurationsPositive()).isFalse();

        properties.setRetryDurations(null);
        assertThat(properties.isDurationsPositive()).isFalse();

        properties.setRetryDurations(new ArrayList<>(List.of(Duration.ZERO)));
        assertThat(properties.isDurationsPositive()).isFalse();

        properties.setRetryDurations(new ArrayList<>(List.of(Duration.ofSeconds(5))));
        properties.setStaleSendingThreshold(Duration.ofMinutes(-1));
        assertThat(properties.isDurationsPositive()).isFalse();

        properties.setStaleSendingThreshold(Duration.ofMinutes(5));
        properties.setStaleSendingSweepInterval(null);
        assertThat(properties.isDurationsPositive()).isFalse();
    }
}
