package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.entity.GobSentOffenceEntity;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.repository.GobSentOffenceRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Leaves out what must not be sent to GOB in this share (feature 002 FR-018, research R19, R20):
 * <ul>
 *   <li>an offence already sent in an earlier share or hearing of the case, with all its results, whatever the
 *       hearing-resulted payload repeats;</li>
 *   <li>an offence still adjourned in this share: an adjournment ({@code isAdjournmentResult}, a next hearing, or a
 *       shortCode in {@code cp.hearing-result.adjournment-result-codes}) is among its latest-ordered results (a result
 *       without an ordered date counts as ordered on the share's hearing day). An earlier adjournment repeated in the
 *       payload does not count once a later result exists, but an offence adjourned on an earlier day and not resulted
 *       since stays adjourned. It is sent when finally resulted;</li>
 *   <li>adjournment results themselves, which are never sent;</li>
 *   <li>a result not attached to an offence that was already sent (by {@code judicialResultId}).</li>
 * </ul>
 * CIMD-4668 (CIMD-4252): an enforcement next-hearing result ({@code cp.hearing-result.next-hearing-result-codes}: AEC, BWTD,
 * SUMM, CWN) is GOB's own result, which GOB takes with the next hearing. On the share that orders it, its offence is not
 * held back although it carries a next hearing: the result is sent with the offence's next hearing (its own, or that of
 * the offence's next hearing child result), its child results (NEXH, NHMC, NHCCS) are not, and the offence is not recorded
 * as sent by it, so the offence's final result is still sent later. On a later share it counts as an adjournment, so it is
 * never sent twice.
 * The items with at least one GOB code left to send are returned, to be recorded with the submission.
 */
@Component
@RequiredArgsConstructor
public class OffenceResultFilter {

    private final GobSentOffenceRepository sentOffenceRepository;
    private final HearingResultProperties properties;

    public OffenceFilterResult filter(final UUID caseId, final LocalDate hearingDay, final ResolvedCodes codes) {
        final Map<UUID, List<ResolvedResult>> byOffence = codes.results().stream()
                .filter(result -> result.offenceId() != null)
                .collect(Collectors.groupingBy(ResolvedResult::offenceId, LinkedHashMap::new, Collectors.toList()));
        final List<ResolvedResult> nonOffence = codes.results().stream().filter(result -> result.offenceId() == null).toList();
        final Set<UUID> sentOffences = byOffence.isEmpty() ? Set.of()
                : sentOffenceRepository.findByCaseIdAndOffenceIdIn(caseId, byOffence.keySet()).stream()
                .map(GobSentOffenceEntity::getOffenceId).collect(Collectors.toSet());

        final List<ResolvedResult> toSend = new ArrayList<>();
        final List<SentItem> sentItems = new ArrayList<>();
        int adjourned = 0;
        for (final Map.Entry<UUID, List<ResolvedResult>> offence : byOffence.entrySet()) {
            if (sentOffences.contains(offence.getKey())) {
                continue;
            }
            final List<ResolvedResult> results = offence.getValue();
            if (!nextHearingShare(results, hearingDay) && stillAdjourned(results, hearingDay)) {
                adjourned++;
                continue;
            }
            final NextHearing nextHearing = offenceNextHearing(results, hearingDay);
            final List<ResolvedResult> sendable = results.stream().filter(r -> !isAdjournment(r, hearingDay))
                    .map(r -> isNextHearingResult(r) && r.nextHearing() == null && nextHearing != null ? r.withNextHearing(nextHearing) : r)
                    .toList();
            toSend.addAll(sendable);
            // CIMD-4668: an enforcement next-hearing result alone does not record the offence, so its final result is sent later
            if (sendable.stream().anyMatch(r -> r.gobCode() != null && !isNextHearingResult(r))) {
                sentItems.add(SentItem.offence(offence.getKey()));
            }
        }

        final List<UUID> nonOffenceIds = nonOffence.stream().map(ResolvedResult::judicialResultId).filter(Objects::nonNull).toList();
        final Set<UUID> sentResults = nonOffenceIds.isEmpty() ? Set.of()
                : sentOffenceRepository.findByCaseIdAndJudicialResultIdIn(caseId, nonOffenceIds).stream()
                .map(GobSentOffenceEntity::getJudicialResultId).collect(Collectors.toSet());
        int resultsAlreadySent = 0;
        for (final ResolvedResult result : nonOffence) {
            if (result.judicialResultId() != null && sentResults.contains(result.judicialResultId())) {
                resultsAlreadySent++;
            } else if (!isAdjournment(result, hearingDay)) {
                toSend.add(result);
                // a result without a judicialResultId cannot be tracked, so it is not recorded
                if (result.gobCode() != null && result.judicialResultId() != null) {
                    sentItems.add(SentItem.judicialResult(result.judicialResultId()));
                }
            }
        }
        return new OffenceFilterResult(ResolvedCodes.fromResults(toSend, codes.droppedCodes()), List.copyOf(sentItems),
                sentOffences.size(), adjourned, resultsAlreadySent);
    }

    /**
     * An adjournment is never sent. An enforcement next-hearing result is one only on a later share than the one ordering it
     * (CIMD-4668), so it is sent once, on its own share.
     */
    private boolean isAdjournment(final ResolvedResult result, final LocalDate hearingDay) {
        return isNextHearingResult(result) ? !orderedOn(result, hearingDay).equals(hearingDay)
                : result.adjournmentMarker()
                || result.cpShortCode() != null && properties.getAdjournmentResultCodes().contains(result.cpShortCode());
    }

    private boolean isNextHearingResult(final ResolvedResult result) {
        return result.cpShortCode() != null && properties.getNextHearingResultCodes().contains(result.cpShortCode());
    }

    /** CIMD-4668: an enforcement next-hearing result ordered on this share's hearing day is among the offence's latest results. */
    private boolean nextHearingShare(final List<ResolvedResult> results, final LocalDate hearingDay) {
        return latest(results, hearingDay).equals(hearingDay)
                && results.stream().anyMatch(r -> isNextHearingResult(r) && orderedOn(r, hearingDay).equals(hearingDay));
    }

    /**
     * CIMD-4668: the next hearing an enforcement next-hearing result of this share is sent with: its own (SUMM carries it), or
     * else that of another of the offence's results ordered on the share's hearing day (its next hearing child result).
     */
    private NextHearing offenceNextHearing(final List<ResolvedResult> results, final LocalDate hearingDay) {
        final List<ResolvedResult> ofTheShare = results.stream()
                .filter(r -> r.nextHearing() != null && orderedOn(r, hearingDay).equals(hearingDay)).toList();
        return ofTheShare.stream().filter(this::isNextHearingResult).findFirst().or(() -> ofTheShare.stream().findFirst())
                .map(ResolvedResult::nextHearing).orElse(null);
    }

    private boolean stillAdjourned(final List<ResolvedResult> results, final LocalDate hearingDay) {
        final LocalDate latest = latest(results, hearingDay);
        return results.stream().anyMatch(r -> isAdjournment(r, hearingDay) && orderedOn(r, hearingDay).equals(latest));
    }

    private static LocalDate latest(final List<ResolvedResult> results, final LocalDate hearingDay) {
        return results.stream().map(r -> orderedOn(r, hearingDay)).max(LocalDate::compareTo).orElse(hearingDay);
    }

    private static LocalDate orderedOn(final ResolvedResult result, final LocalDate hearingDay) {
        return result.orderedDate() == null ? hearingDay : result.orderedDate();
    }
}
