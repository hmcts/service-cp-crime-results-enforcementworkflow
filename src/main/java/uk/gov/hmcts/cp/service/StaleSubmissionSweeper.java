package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.entity.FailureKind;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Periodically marks SENDING rows older than the stale threshold as FAILED with an unknown outcome
 * (research.md R19), and since feature 008 parks their share and job (R5). This covers attempts interrupted by a restart when the JMS message is never
 * redelivered. Worst case to a final outcome is threshold + interval (default about 6 min; FR-013).
 * Nothing is resent.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaleSubmissionSweeper {

    private final SubmissionStore store;
    private final HearingResultProperties properties;
    private final Clock clock;
    private final StaleSendingParker parker;
    private final JobParking parking;

    /**
     * Feature 008 (FR-005, R5): each stale SENDING row is parked with its share and its job (outcome unknown,
     * {@code INTERRUPTED}), with the same {@code PARKED} line and counter as any other park; a row whose job is still
     * running is left to that run.
     */
    @Scheduled(fixedDelayString = "${cp.hearing-result.stale-sending-sweep-interval}")
    public void sweep() {
        final Instant now = Instant.now(clock);
        final Instant cutoff = now.minus(properties.getStaleSendingThreshold());
        final List<UUID> stale = store.findStaleSending(cutoff);
        int parked = 0;
        for (final UUID submissionId : stale) {
            final Optional<UUID> notificationId = parker.park(submissionId, cutoff, now);
            if (notificationId.isPresent()) {
                parking.recordPark(EnforcementFlow.HEARING_RESULTED, NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION,
                        notificationId.get(), FailureKind.OUTCOME_UNKNOWN, StaleSendingParker.INTERRUPTED);
                parked++;
            }
        }
        if (!stale.isEmpty()) {
            log.warn("Stale SENDING submission(s): {}, parked with their share (outcome at GOB unknown): {}", stale.size(), parked);
        }
    }
}
