package uk.gov.hmcts.cp.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.repository.EnforcementResultNotificationRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Feature 008 (FR-023, research R9; design gap artifact 012): a team email step that fails outside a job - a failure
 * reply from the document service or GOV.UK Notify, or a wait past its limit - ends like any other failed step: the
 * row's failed state with its kind and code, and a parked job for the step to run again ({@code MATCH} for a document,
 * {@code DISPATCH} for an email). Both are written in one transaction, and only while the row still waits, so a reply
 * that comes after the sweeper (or the other way round) changes nothing and one row never has two parked jobs.
 */
@Component
public class ResultNotificationParker {

    /** The document service answered {@code generation-failed}. */
    public static final String DOC_GENERATION_FAILED = "DOC_GENERATION_FAILED";
    /** No document service answer within {@code cp.result-notification.doc-wait-limit}. */
    public static final String DOC_TIMEOUT = "DOC_TIMEOUT";
    /** Notify answered {@code notification-failed}. */
    public static final String EMAIL_NOT_DELIVERED = "EMAIL_NOT_DELIVERED";
    /** Notify answered {@code notification-validation-failed}. */
    public static final String EMAIL_REJECTED = "EMAIL_REJECTED";
    /** No Notify answer within {@code cp.result-notification.email-wait-limit}: Notify may have sent it. */
    public static final String EMAIL_OUTCOME_UNKNOWN = "EMAIL_OUTCOME_UNKNOWN";

    private final EnforcementResultNotificationRepository repository;
    private final ResultNotificationTasks tasks;
    private final JobParking parking;
    private final TransactionTemplate requiresNew;
    private final Clock clock;

    public ResultNotificationParker(final EnforcementResultNotificationRepository repository, final ResultNotificationTasks tasks,
                                    final JobParking parking, final PlatformTransactionManager transactionManager,
                                    final Clock clock) {
        this.repository = repository;
        this.tasks = tasks;
        this.parking = parking;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** A document request that failed: DOC_REQUESTED becomes DOC_FAILED with a parked MATCH job. */
    public boolean failDocument(final UUID id, final FailureKind kind, final String code) {
        return failWaiting(id, ResultNotificationStatus.DOC_REQUESTED, ResultNotificationStatus.DOC_FAILED,
                ResultNotificationTasks.MATCH_RESULT_NOTIFICATION, kind, code);
    }

    /**
     * An email that failed or was never answered: EMAIL_REQUESTED becomes EMAIL_FAILED with a parked DISPATCH job. A
     * rejected email (Notify's validation refused the command, e.g. a bad inbox address in reference data) gets a parked
     * MATCH job instead: once the data is fixed, its restart reads the inbox again and requests the document again,
     * instead of sending to the same address.
     */
    public boolean failEmail(final UUID id, final FailureKind kind, final String code) {
        return failWaiting(id, ResultNotificationStatus.EMAIL_REQUESTED, ResultNotificationStatus.EMAIL_FAILED,
                kind == FailureKind.REJECTED ? ResultNotificationTasks.MATCH_RESULT_NOTIFICATION
                        : ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL, kind, code);
    }

    private boolean failWaiting(final UUID id, final ResultNotificationStatus waiting, final ResultNotificationStatus failed,
                                final String task, final FailureKind kind, final String code) {
        final boolean parked = Boolean.TRUE.equals(requiresNew.execute(status -> {
            final boolean changed = repository.failIfWaiting(id, waiting, failed, kind, code, Instant.now(clock)) == 1;
            if (changed) {
                tasks.queueParked(task, id);
            }
            return changed;
        }));
        if (parked) {
            parking.recordPark(EnforcementFlow.RESULT_NOTIFICATION, task, id, kind, code);
        }
        return parked;
    }
}
