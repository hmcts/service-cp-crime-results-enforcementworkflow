package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.EnforcementNotificationNowEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.openapi.model.EnforcementNotification;
import uk.gov.hmcts.cp.openapi.model.EnforcementNow;
import uk.gov.hmcts.cp.repository.EnforcementNotificationNowRepository;
import uk.gov.hmcts.cp.repository.EnforcementNotificationRepository;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Accepts a notification from the results-processing Function App (feature 003, FR-002 to FR-004, FR-011, research
 * R1, R2): the caller must be an allow-listed system user; the notification and its request ids are stored and stage 1
 * is queued in one transaction, so a 202 always means the work will be done. A notification whose request ids are all
 * known is a repeat (no effect); one with only some known ids is inconsistent. Logs carry ids and counts only.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationProperties properties;
    private final EnforcementNotificationRepository notificationRepository;
    private final EnforcementNotificationNowRepository nowRepository;
    private final NotificationTasks tasks;
    private final ResultNotificationTasks resultNotificationTasks;
    private final TransactionTemplate transactionTemplate;

    /**
     * @return the id of the stored notification, or of the earlier one for a repeat
     * @throws NotificationRejectedException when the caller is not allowed, the body is inconsistent, or it conflicts
     */
    public UUID notify(final UUID caller, final EnforcementNotification notification) {
        if (caller == null || !properties.isAllowed(caller.toString())) {
            throw new NotificationRejectedException(NotificationRejectedException.Reason.CALLER_NOT_ALLOWED,
                    "CJSCPPUID is not an allowed system user");
        }
        final List<UUID> requestIds = nowsOf(notification).stream().map(EnforcementNow::getRequestId).toList();
        if (new HashSet<>(requestIds).size() != requestIds.size()) {
            throw new NotificationRejectedException(NotificationRejectedException.Reason.INVALID, "nows has a repeated requestId");
        }
        UUID notificationId;
        try {
            notificationId = transactionTemplate.execute(status -> existingFor(requestIds, notification).orElseGet(() -> store(caller, notification)));
        } catch (DataIntegrityViolationException e) {
            // a concurrent identical notification stored the same request ids first
            notificationId = transactionTemplate.execute(status -> existingFor(requestIds, notification).orElseThrow(() -> e));
        }
        return notificationId;
    }

    /**
     * The earlier notification when the notification repeats it exactly: same hearing, date, reshare flag and the same
     * request ids with the same master defendants (FR-011); empty when no request id is known; a conflict otherwise.
     */
    private Optional<UUID> existingFor(final List<UUID> requestIds, final EnforcementNotification notification) {
        final List<EnforcementNotificationNowEntity> known = nowRepository.findByRequestIdIn(requestIds);
        final Optional<UUID> existing;
        if (known.isEmpty()) {
            existing = requestIds.isEmpty() ? existingForEmptyNows(notification) : Optional.empty();
        } else {
            final Set<UUID> notificationIds = new HashSet<>();
            known.forEach(now -> notificationIds.add(now.getNotificationId()));
            if (known.size() != requestIds.size() || notificationIds.size() != 1) {
                throw new NotificationRejectedException(NotificationRejectedException.Reason.CONFLICT,
                        "some requestIds belong to an earlier notification");
            }
            final UUID existingId = notificationIds.iterator().next();
            final boolean sameShare = notificationRepository.findById(existingId)
                    .filter(earlier -> earlier.getHearingId().equals(notification.getHearingId())
                            && earlier.getHearingDate().equals(notification.getHearingDate())
                            && earlier.isReshare() == Boolean.TRUE.equals(notification.getIsReshare()))
                    .isPresent();
            if (!sameShare) {
                throw new NotificationRejectedException(NotificationRejectedException.Reason.CONFLICT,
                        "requestIds belong to an earlier notification for another hearing, date or reshare flag");
            }
            if (!sameNows(nowRepository.findByNotificationId(existingId), notification)) {
                throw new NotificationRejectedException(NotificationRejectedException.Reason.CONFLICT,
                        "requestIds belong to an earlier notification with other request ids or master defendants");
            }
            log.info("Enforcement notification {} repeated ({} NOW request(s)); no effect", existingId, requestIds.size());
            existing = Optional.of(existingId);
        }
        return existing;
    }

    /**
     * CIMD-4834: a notification with no {@code nows} carries no request id to look up a repeat by, so a retry/replay
     * of the same share is instead recognised by (hearingId, hearingDate, isReshare) - matching only an earlier
     * notification of that share which itself also has no NOWs (one that does have NOWs is a different, legitimate
     * notification of the same share, not a repeat of this one).
     */
    private Optional<UUID> existingForEmptyNows(final EnforcementNotification notification) {
        return notificationRepository
                .findByHearingIdAndHearingDateAndReshareOrderByReceivedAtAsc(notification.getHearingId(), notification.getHearingDate(),
                        Boolean.TRUE.equals(notification.getIsReshare()))
                .stream()
                .filter(earlier -> nowRepository.findByNotificationId(earlier.getId()).isEmpty())
                .findFirst()
                .map(earlier -> {
                    log.info("Enforcement notification {} repeated (no NOW request(s)); no effect", earlier.getId());
                    return earlier.getId();
                });
    }

    private static boolean sameNows(final List<EnforcementNotificationNowEntity> earlier, final EnforcementNotification notification) {
        final Set<String> stored = new HashSet<>();
        earlier.forEach(now -> stored.add(now.getRequestId() + ":" + now.getMasterDefendantId()));
        final Set<String> received = new HashSet<>();
        nowsOf(notification).forEach(now -> received.add(now.getRequestId() + ":" + now.getMasterDefendantId()));
        return stored.equals(received);
    }

    private UUID store(final UUID caller, final EnforcementNotification notification) {
        final EnforcementNotificationEntity entity = new EnforcementNotificationEntity();
        entity.setId(UUID.randomUUID());
        entity.setHearingId(notification.getHearingId());
        entity.setHearingDate(notification.getHearingDate());
        entity.setReshare(Boolean.TRUE.equals(notification.getIsReshare()));
        entity.setCaller(caller.toString());
        entity.setStatus(NotificationStatus.RECEIVED);
        notificationRepository.saveAndFlush(entity);
        final List<EnforcementNow> nows = nowsOf(notification);
        // in request id order: concurrent notifications sharing ids then lock their rows in the same order (no deadlock)
        nows.stream().sorted(Comparator.comparing(EnforcementNow::getRequestId))
                .forEach(now -> nowRepository.saveAndFlush(
                        new EnforcementNotificationNowEntity(now.getRequestId(), entity.getId(), now.getMasterDefendantId())));
        tasks.queueProcess(entity.getId());
        // Feature 005 (research.md R4, FR-010): a second, fully independent task chain - deliberately duplicates the
        // Results cache/API lookup rather than sharing state with the GOB pipeline above.
        resultNotificationTasks.queueResolve(entity.getId());
        log.info("Enforcement notification {} received for hearing {} on {} (reshare {}, {} NOW request(s)); queued",
                entity.getId(), entity.getHearingId(), entity.getHearingDate(), entity.isReshare(), nows.size());
        return entity.getId();
    }

    /**
     * CIMD-4834: {@code nows} is optional in the contract - the generated model returns {@code null} when the
     * caller omits it (no enforcement NOW built), which every other method here treats the same as an empty list.
     */
    private static List<EnforcementNow> nowsOf(final EnforcementNotification notification) {
        return notification.getNows() != null ? notification.getNows() : List.of();
    }
}
