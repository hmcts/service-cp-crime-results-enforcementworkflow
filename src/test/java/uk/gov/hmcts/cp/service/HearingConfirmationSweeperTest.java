package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.config.HearingConfirmedProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (FR-005, research R5, R8; tasks T062): a hearing confirmation left SENDING past the threshold is parked
 * as outcome unknown ({@code INTERRUPTED}) with a {@code PARKED} line; one whose job is still running is left alone.
 */
@ExtendWith(OutputCaptureExtension.class)
class HearingConfirmationSweeperTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(5));
    private static final UUID STALE = UUID.randomUUID();
    private static final UUID RUNNING = UUID.randomUUID();

    private final HearingConfirmationParker parker = mock(HearingConfirmationParker.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final HearingConfirmationSweeper sweeper = new HearingConfirmationSweeper(parker, new JobParking(meters),
            new HearingConfirmedProperties(), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void a_stale_sending_row_should_be_parked_and_a_running_one_left_alone(final CapturedOutput output) {
        when(parker.staleSending(CUTOFF)).thenReturn(List.of(STALE, RUNNING));
        when(parker.parkInterrupted(STALE, CUTOFF, NOW)).thenReturn(true);
        when(parker.parkInterrupted(RUNNING, CUTOFF, NOW)).thenReturn(false);

        sweeper.sweep();

        assertThat(output.getAll()).contains("PARKED flow=HEARING_CONFIRMED stage=CONFIRM_HEARING id=" + STALE
                + " kind=OUTCOME_UNKNOWN code=INTERRUPTED").doesNotContain("id=" + RUNNING)
                .contains("Stale SENDING hearing confirmation(s): 2, parked (outcome at Libra unknown): 1");
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "HEARING_CONFIRMED").counter().count()).isEqualTo(1);
    }

    @Test
    void nothing_stale_should_park_nothing(final CapturedOutput output) {
        when(parker.staleSending(any())).thenReturn(List.of());

        sweeper.sweep();

        verify(parker, never()).parkInterrupted(any(), any(), any());
        assertThat(output.getAll()).doesNotContain("Stale SENDING hearing confirmation");
    }

    // feature 008 review: a row RECEIVED for longer than the threshold whose job is gone, parked or stuck is recovered
    @Test
    void a_received_row_without_a_runnable_job_should_be_recovered(final CapturedOutput output) {
        final UUID stuck = UUID.randomUUID();
        final UUID fine = UUID.randomUUID();
        when(parker.staleSending(CUTOFF)).thenReturn(List.of());
        when(parker.receivedBefore(CUTOFF)).thenReturn(List.of(stuck, fine));
        when(parker.recoverIfStuck(stuck, CUTOFF)).thenReturn(true);

        sweeper.sweep();

        assertThat(output.getAll()).contains("waiting to be sent without a runnable job: 1, given one again");
    }
}
