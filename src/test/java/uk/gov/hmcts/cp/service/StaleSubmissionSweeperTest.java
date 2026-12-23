package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.config.HearingResultProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/** Feature 008 (FR-005, R5; tasks T039): stale SENDING rows are parked with their share and job, and counted as parks. */
@ExtendWith(OutputCaptureExtension.class)
class StaleSubmissionSweeperTest {

    private static final Instant NOW = Instant.parse("2026-05-03T15:00:00Z");
    private static final Instant CUTOFF = NOW.minusSeconds(300); // default threshold 5 min

    private final SubmissionStore store = mock(SubmissionStore.class);
    private final StaleSendingParker parker = mock(StaleSendingParker.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final StaleSubmissionSweeper sweeper = new StaleSubmissionSweeper(store, new HearingResultProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC), parker, new JobParking(meters));

    @Test
    void a_stale_row_should_be_parked_with_its_share_and_counted(final CapturedOutput output) {
        final UUID stale = UUID.randomUUID();
        final UUID notification = UUID.randomUUID();
        when(store.findStaleSending(CUTOFF)).thenReturn(List.of(stale));
        when(parker.park(stale, CUTOFF, NOW)).thenReturn(Optional.of(notification));

        sweeper.sweep();

        assertThat(output.getAll()).contains("PARKED flow=HEARING_RESULTED stage=PROCESS_ENFORCEMENT_NOTIFICATION id=" + notification
                + " kind=OUTCOME_UNKNOWN code=INTERRUPTED");
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("kind", "OUTCOME_UNKNOWN").counter().count()).isEqualTo(1.0);
    }

    // its job is still running (a fresh lock): the parker changes nothing, so nothing is counted as parked
    @Test
    void a_row_whose_job_is_still_running_should_not_be_counted(final CapturedOutput output) {
        final UUID stale = UUID.randomUUID();
        when(store.findStaleSending(CUTOFF)).thenReturn(List.of(stale));
        when(parker.park(stale, CUTOFF, NOW)).thenReturn(Optional.empty());

        sweeper.sweep();

        assertThat(output.getAll()).doesNotContain("PARKED flow=");
        assertThat(meters.find(JobParking.PARKED_COUNTER).counter()).isNull();
    }

    @Test
    void no_stale_rows_should_park_nothing() {
        when(store.findStaleSending(CUTOFF)).thenReturn(List.of());

        sweeper.sweep();

        verify(parker, never()).park(any(), any(), any());
    }
}
