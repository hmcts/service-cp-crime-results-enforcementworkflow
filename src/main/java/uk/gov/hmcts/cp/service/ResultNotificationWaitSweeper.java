package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.ResultNotificationProperties;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.repository.EnforcementResultNotificationRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Feature 008 (FR-023, research R9): a team email never waits for ever. A row waiting for the document service longer
 * than {@code doc-wait-limit} becomes {@code DOC_FAILED} ({@code NOT_DELIVERED}, {@code DOC_TIMEOUT}) with a parked
 * {@code MATCH} job: the document can be requested again safely. A row waiting for GOV.UK Notify longer than
 * {@code email-wait-limit} becomes {@code EMAIL_FAILED} ({@code OUTCOME_UNKNOWN}, {@code EMAIL_OUTCOME_UNKNOWN}) with a
 * parked {@code DISPATCH} job: Notify may have sent it, so support checks before restarting.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResultNotificationWaitSweeper {

    private final EnforcementResultNotificationRepository repository;
    private final ResultNotificationParker parker;
    private final ResultNotificationProperties properties;
    private final Clock clock;
    private final uk.gov.hmcts.cp.config.EnforcementFlag enforcement;

    /**
     * Not while enforcement is off (feature 008 review): the document service's and Notify's replies are not consumed
     * then, so a wait would be parked although its answer is only held back.
     */
    @Scheduled(fixedDelayString = "${cp.result-notification.wait-sweep-interval}")
    public void sweep() {
        if (!enforcement.isEnabled()) {
            return;
        }
        final Instant now = Instant.now(clock);
        final List<UUID> documents = repository.findWaitingSince(ResultNotificationStatus.DOC_REQUESTED,
                now.minus(properties.getDocWaitLimit()));
        final long parkedDocuments = documents.stream()
                .filter(id -> parker.failDocument(id, FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_TIMEOUT)).count();
        final List<UUID> emails = repository.findWaitingSince(ResultNotificationStatus.EMAIL_REQUESTED,
                now.minus(properties.getEmailWaitLimit()));
        final long parkedEmails = emails.stream()
                .filter(id -> parker.failEmail(id, FailureKind.OUTCOME_UNKNOWN, ResultNotificationParker.EMAIL_OUTCOME_UNKNOWN)).count();
        if (!documents.isEmpty() || !emails.isEmpty()) {
            log.warn("Team email waits past their limit: documents {} (parked {}), emails {} (parked {})", documents.size(),
                    parkedDocuments, emails.size(), parkedEmails);
        }
    }
}
