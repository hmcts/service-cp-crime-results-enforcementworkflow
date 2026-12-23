package uk.gov.hmcts.cp.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.event.ConfirmedHearingEvent;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;
import uk.gov.hmcts.cp.service.HearingConfirmationTasks;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Saves a hearing confirmed / updated event before its message is acknowledged (feature 008, FR-018, FR-019, FR-021,
 * research R8, contracts/hearing-confirmed-intake.md): one {@code hearing_confirmation} row per prosecution case and
 * hearing, with its {@code CONFIRM_HEARING} job, in one transaction. A failure throws, so the message is redelivered.
 *
 * <p>Feature 007's ignore rule is unchanged: an event without a sitting day or a court centre code is ignored with a
 * warning. A newer event ({@code createdAt} later than the row's) replaces the row's data and runs its job now; an older
 * or equal one is dropped. Logs carry the hearing and case ids only.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HearingConfirmedIntake {

    private final HearingConfirmationRepository repository;
    private final HearingConfirmationTasks tasks;

    /** The number of rows saved (new or replaced). */
    @Transactional
    public int receive(final String eventName, final ConfirmedHearingEvent event, final Instant createdAt) {
        final Optional<ZonedDateTime> sittingDay = earliestSittingDay(event);
        final String courtCentreCode = event.courtCentre() != null ? event.courtCentre().code() : null;
        int saved = 0;
        if (sittingDay.isEmpty() || courtCentreCode == null) {
            log.warn("Ignoring {} event for hearing {} with no sitting day / court centre code - nothing to confirm", eventName, event.id());
        } else {
            for (final UUID caseId : caseIds(event)) {
                if (save(eventName, event, caseId, sittingDay.get().toInstant(), courtCentreCode, createdAt)) {
                    saved++;
                }
            }
        }
        return saved;
    }

    private boolean save(final String eventName, final ConfirmedHearingEvent event, final UUID caseId, final Instant sittingDay,
                         final String courtCentreCode, final Instant createdAt) {
        final Optional<HearingConfirmationEntity> existing = repository.findByCaseIdAndHearingId(caseId, event.id());
        boolean saved = true;
        if (existing.isEmpty()) {
            final HearingConfirmationEntity row = new HearingConfirmationEntity();
            row.setId(UUID.randomUUID());
            row.setCaseId(caseId);
            row.setHearingId(event.id());
            apply(row, eventName, event, sittingDay, courtCentreCode, createdAt);
            repository.saveAndFlush(row);
            tasks.queue(row.getId());
            log.info("Hearing confirmation {} saved for case {} and hearing {}", row.getId(), caseId, event.id());
        } else if (createdAt.isAfter(existing.get().getEventCreatedAt())) {
            final HearingConfirmationEntity row = existing.get();
            final HearingConfirmationStatus before = row.getStatus();
            apply(row, eventName, event, sittingDay, courtCentreCode, createdAt);
            repository.saveAndFlush(row);
            // a running task (SENDING) is left alone: its version-checked outcome write fails and it runs again
            if (before != HearingConfirmationStatus.SENDING) {
                tasks.runNow(row.getId());
            }
            log.info("Hearing confirmation {} replaced by a newer {} event (was {})", row.getId(), eventName, before);
        } else {
            saved = false;
            log.info("Hearing confirmation {}: older or equal {} event dropped", existing.get().getId(), eventName);
        }
        return saved;
    }

    private static void apply(final HearingConfirmationEntity row, final String eventName, final ConfirmedHearingEvent event,
                              final Instant sittingDay, final String courtCentreCode, final Instant createdAt) {
        row.setEventName(eventName);
        row.setEventCreatedAt(createdAt);
        row.setSittingDay(sittingDay);
        row.setCourtCentreCode(courtCentreCode);
        row.setCourtRoomId(event.courtCentre().roomId());
        row.setStatus(HearingConfirmationStatus.RECEIVED);
        row.setFailureKind(null);
        row.setLastError(null);
    }

    /**
     * A hearing can span multiple days - the earliest is used, as feature 007 does (Progression's own consumers of this
     * event do the same).
     */
    private static Optional<ZonedDateTime> earliestSittingDay(final ConfirmedHearingEvent event) {
        return (event.hearingDays() != null ? event.hearingDays() : List.<ConfirmedHearingEvent.HearingDay>of()).stream()
                .filter(Objects::nonNull)
                .map(ConfirmedHearingEvent.HearingDay::sittingDay)
                .filter(Objects::nonNull)
                .min(ZonedDateTime::compareTo);
    }

    /** A {@code null} entry or id has no case to confirm (feature 007's defect fix). */
    private static List<UUID> caseIds(final ConfirmedHearingEvent event) {
        return (event.prosecutionCases() != null ? event.prosecutionCases() : List.<ConfirmedHearingEvent.ConfirmedProsecutionCase>of())
                .stream().filter(Objects::nonNull).map(ConfirmedHearingEvent.ConfirmedProsecutionCase::id).filter(Objects::nonNull)
                .distinct().toList();
    }
}
