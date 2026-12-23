package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.GovUkNotifyEmailSender;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.task.ExecutableTask;
import uk.gov.hmcts.cp.taskmanager.service.task.Task;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gov.hmcts.cp.service.ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL;
import static uk.gov.hmcts.cp.service.ResultNotificationTasks.resultNotificationIdOf;

/**
 * Third stage of feature 005's own task chain: sends the {@code send-email-notification} command once the PDF is
 * ready ({@code DOC_READY}); the row's own outcome (SENT/EMAIL_FAILED) is recorded later by
 * {@link ResultNotificationReplyListener} from the gateway's own result event, not by this task.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Task(DISPATCH_RESULT_NOTIFICATION_EMAIL)
public class DispatchResultNotificationEmailTask implements ExecutableTask {

    private final ResultNotificationStore store;
    private final NotificationStore triggerStore;
    private final GovUkNotifyEmailSender emailSender;
    private final ResultNotificationRetries retries;

    /** Runs in the job's log context (feature 008, FR-029): its record id and task name in the MDC. */
    @Override
    public ExecutionInfo execute(final ExecutionInfo executionInfo) {
        try (JobLogContext _ = JobLogContext.forJob(executionInfo)) {
            return runTask(executionInfo);
        }
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    private ExecutionInfo runTask(final ExecutionInfo executionInfo) {
        final UUID id = resultNotificationIdOf(executionInfo.getJobData());
        ExecutionInfo next;
        try {
            next = dispatch(executionInfo, id);
        } catch (RuntimeException e) {
            log.error("Enforcement result notification {} email dispatch failed ({})", id, e.getClass().getSimpleName());
            next = retries.retryOrPark(executionInfo, id, e.getClass().getSimpleName(), this::markEmailFailed);
        }
        return next;
    }

    // FR-016: EMAIL_FAILED (from a dispatch failure, as distinct from a later gateway-reported notification-failed)
    // is also a notification outcome that must be logged with caseUrn, Division Code, team email, shortCodes and the
    // sharing user's identifier
    private void markEmailFailed(final UUID id, final String error) {
        store.markEmailFailed(id, error, FailureKind.NOT_DELIVERED);
        store.find(id).ifPresent(row -> log.info("Enforcement result notification {} EMAIL_FAILED: caseUrn={}, divisionCode={}, "
                + "area={}, teamEmail={}, resultShortCodes={}, sharingUser={}, error={}, at={}", id, row.getCaseUrn(),
                row.getDivisionCode(), row.getArea(), row.getTeamEmail(), row.getResultShortCodes(), callerOf(row), error, Instant.now()));
    }

    private String callerOf(final EnforcementResultNotificationEntity row) {
        return triggerStore.find(row.getTriggerNotificationId())
                .map(uk.gov.hmcts.cp.entity.EnforcementNotificationEntity::getCaller).orElse(null);
    }

    @Override
    public Optional<List<Long>> getRetryDurationsInSecs() {
        return retries.retryDurationsInSecs();
    }

    private ExecutionInfo dispatch(final ExecutionInfo executionInfo, final UUID id) {
        final Optional<EnforcementResultNotificationEntity> row = store.find(id);
        final ExecutionInfo next;
        // feature 008 (FR-022): a restart by support of a parked email sends it again; a SENT row is never emailed again
        if (row.isEmpty() || row.get().getStatus() != ResultNotificationStatus.DOC_READY
                && row.get().getStatus() != ResultNotificationStatus.EMAIL_FAILED) {
            log.info("Enforcement result notification {}: nothing to dispatch ({})", id,
                    row.map(EnforcementResultNotificationEntity::getStatus).orElse(null));
            next = ResultNotificationRetries.completed(executionInfo);
        } else {
            // feature 008 (FR-011): marked before sending, so a failed status write (e.g. an optimistic-lock conflict with
            // the case material task on the same row) is retried before any email goes out, never after one did
            store.markEmailRequested(id);
            try {
                emailSender.sendEmail(id, row.get().getNotificationType(), row.get().getTeamEmail(), row.get().getDestinationFileUri());
            } catch (@SuppressWarnings("PMD.AvoidCatchingGenericException") RuntimeException e) {
                // any failure: the command was not sent (the sender wraps the send failure; anything else failed before
                // it), so the row goes back and the retry sends it - never left EMAIL_REQUESTED to time out as "outcome unknown"
                store.reopenEmailRequest(id, row.get().getStatus());
                throw e;
            }
            next = ResultNotificationRetries.completed(executionInfo);
        }
        return next;
    }
}
