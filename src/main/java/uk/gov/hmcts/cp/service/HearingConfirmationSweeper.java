package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingConfirmedProperties;
import uk.gov.hmcts.cp.entity.FailureKind;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Feature 008 (FR-005, research R5, R8; US3 scenario 5): a hearing confirmation left SENDING longer than
 * {@code cp.hearing-confirmed.stale-sending-threshold} (the pod stopped mid-call) is parked as outcome unknown with its
 * job, with the same {@code PARKED} line and counter as any other park. Nothing is resent.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HearingConfirmationSweeper {

    private final HearingConfirmationParker parker;
    private final JobParking parking;
    private final HearingConfirmedProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${cp.hearing-confirmed.stale-sending-sweep-interval:PT1M}")
    public void sweep() {
        final Instant now = Instant.now(clock);
        final Instant cutoff = now.minus(properties.getStaleSendingThreshold());
        final List<UUID> stale = parker.staleSending(cutoff);
        int parked = 0;
        for (final UUID id : stale) {
            if (parker.parkInterrupted(id, cutoff, now)) {
                parking.recordPark(EnforcementFlow.HEARING_CONFIRMED, HearingConfirmationTasks.CONFIRM_HEARING, id,
                        FailureKind.OUTCOME_UNKNOWN, ConfirmHearingTask.INTERRUPTED);
                parked++;
            }
        }
        if (!stale.isEmpty()) {
            log.warn("Stale SENDING hearing confirmation(s): {}, parked (outcome at Libra unknown): {}", stale.size(), parked);
        }
        // feature 008 review: newer data left without a runnable job is sent after all
        final long recovered = parker.receivedBefore(cutoff).stream().filter(id -> parker.recoverIfStuck(id, cutoff)).count();
        if (recovered > 0) {
            log.warn("Hearing confirmation(s) waiting to be sent without a runnable job: {}, given one again", recovered);
        }
    }
}
