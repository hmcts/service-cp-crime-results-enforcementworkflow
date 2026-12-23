package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.EnforcementNotificationNowEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.messaging.GobDataEventPublisher;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.task.ExecutableTask;
import uk.gov.hmcts.cp.taskmanager.service.task.Task;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static uk.gov.hmcts.cp.service.NowsDataFailedOutbox.PUBLISH_NOWS_DATA_FAILED;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Feature 008 (US5, FR-017, research R11): publishes {@code public.enforcementworkflow.enforcement-nows-data-failed} for
 * a parked share, from the outbox job {@link NowsDataFailedOutbox} saved with the parked status: {@code hearingId}, the
 * share's NOW requests ({@code requestId}, {@code masterDefendantId}), the reason code, the share's failure kind and its
 * shared time. hearing-nows then marks those NOWs held in {@code WAITING_FOR_GOB} as {@code FAILED}. A broker outage is
 * retried like Task 2 (5, 10, 20 s), then the job is parked; the share's own park is not undone. Ids and codes only.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Task(PUBLISH_NOWS_DATA_FAILED)
public class PublishNowsDataFailedTask implements ExecutableTask {

    private final NotificationStore store;
    private final GobDataEventPublisher publisher;
    private final NotificationRetries retries;
    private final JobParking parking;

    /** Runs in the job's log context (FR-029): the notification id and the task name in the MDC. */
    @Override
    public ExecutionInfo execute(final ExecutionInfo executionInfo) {
        try (JobLogContext _ = JobLogContext.forJob(executionInfo)) {
            return runTask(executionInfo);
        }
    }

    @Override
    public Optional<List<Long>> getRetryDurationsInSecs() {
        return retries.publishRetryDurationsInSecs();
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException") // a broker or database failure is retried, then parked
    private ExecutionInfo runTask(final ExecutionInfo executionInfo) {
        final UUID id = NowsDataFailedOutbox.notificationIdOf(executionInfo.getJobData());
        final String reasonCode = NowsDataFailedOutbox.reasonCodeOf(executionInfo.getJobData());
        final FailureKind kind = NowsDataFailedOutbox.failureKindOf(executionInfo.getJobData());
        final boolean kindKept = NowsDataFailedOutbox.keepsFailureKind(executionInfo.getJobData());
        ExecutionInfo next = NotificationRetries.completed(executionInfo);
        try {
            final Optional<ObjectNode> payload = payload(id, reasonCode, kind, kindKept);
            if (payload.isEmpty()) {
                log.warn("Notification {}: nothing to tell hearing-nows ({}, {}): no longer parked by this park, or no NOW request",
                        id, reasonCode, kind);
            } else {
                final UUID messageId = publisher.publishNowsDataFailed(payload.get());
                log.info("Notification {}: held NOWs told GOB data will not come ({}, message {})", id, reasonCode, messageId);
            }
        } catch (RuntimeException e) {
            log.warn("Notification {}: publishing the held NOWs failure event failed ({})", id, e.getClass().getSimpleName());
            final Integer remaining = executionInfo.getRetryAttemptsRemaining();
            next = remaining != null && remaining > 1
                    ? executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build()
                    : parking.park(executionInfo, EnforcementFlow.GOB_DATA, id, FailureKind.NOT_DELIVERED, e.getClass().getSimpleName());
        }
        return next;
    }

    /**
     * Empty when the share is no longer parked (restarted, and perhaps published, before this job ran: telling
     * hearing-nows now would fail NOWs that will get their data; feature 008 review), or when it or its NOW requests are
     * gone: there is nothing to tell hearing-nows. Also empty when the share is parked again, differently, since this
     * job was queued (restarted and parked at another stage or with another kind before this job ran; Tech Lead review,
     * 2026-12-23): this job's reason would be stale, and the later park's own job tells hearing-nows the current one.
     * A job queued before the kind was kept is matched on its stage only.
     */
    private Optional<ObjectNode> payload(final UUID id, final String reasonCode, final FailureKind kind, final boolean kindKept) {
        final Optional<EnforcementNotificationEntity> notification = store.find(id)
                .filter(n -> n.getStatus() == NotificationStatus.STORED_FAILURE)
                .filter(n -> NowsDataFailedOutbox.reasonCodeFor(n.getFailedStage()).equals(reasonCode)
                        && (!kindKept || NowsDataFailedOutbox.kindFor(n.getFailureKind()) == kind));
        final List<EnforcementNotificationNowEntity> nows = notification.map(this::nowsOf).orElse(List.of());
        final Optional<ObjectNode> payload;
        if (nows.isEmpty()) {
            payload = Optional.empty();
        } else {
            final ObjectNode event = JsonNodeFactory.instance.objectNode();
            event.put("hearingId", notification.get().getHearingId().toString());
            final ArrayNode items = event.putArray("nows");
            nows.forEach(now -> items.addObject().put("requestId", now.getRequestId().toString())
                    .put("masterDefendantId", now.getMasterDefendantId().toString()));
            event.put("reasonCode", reasonCode);
            event.put("failureKind", kind.name());
            sharedTime(id).ifPresent(sharedTime -> event.put("sharedTime", sharedTime.toString()));
            payload = Optional.of(event);
        }
        return payload;
    }

    /** The NOW requests waiting for this share's GOB data: its defendant's when known (as for Task 2), else all of them. */
    private List<EnforcementNotificationNowEntity> nowsOf(final EnforcementNotificationEntity notification) {
        return store.nowsOf(notification.getId()).stream()
                .filter(now -> notification.getMasterDefendantId() == null
                        || notification.getMasterDefendantId().equals(now.getMasterDefendantId()))
                .toList();
    }

    private Optional<Instant> sharedTime(final UUID id) {
        return store.submissionsOf(id).stream().map(HearingResultSubmissionEntity::getSharedTime).filter(Objects::nonNull)
                .max(Comparator.naturalOrder());
    }
}
