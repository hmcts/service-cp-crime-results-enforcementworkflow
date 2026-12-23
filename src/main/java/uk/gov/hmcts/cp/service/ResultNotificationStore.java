package uk.gov.hmcts.cp.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.cp.entity.Area;
import uk.gov.hmcts.cp.entity.CaseMaterialStatus;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.NotificationType;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.repository.EnforcementResultNotificationRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * State of {@code enforcement_result_notification} rows (feature 005, data-model.md). Every write commits on its own
 * ({@code REQUIRES_NEW}), mirroring {@link NotificationStore}: a recorded state survives a later failure of the same
 * task. Errors are codes only, never payload data (constitution IV).
 */
@Slf4j
@Component
public class ResultNotificationStore {

    private static final int LAST_ERROR_MAX = 255;

    /** Feature 008: the code of a row whose division has no team inbox in reference data. */
    public static final String INBOX_NOT_FOUND = "INBOX_NOT_FOUND";

    private final EnforcementResultNotificationRepository repository;
    private final TransactionTemplate requiresNew;
    private final Clock clock;

    public ResultNotificationStore(final EnforcementResultNotificationRepository repository,
                                   final PlatformTransactionManager transactionManager, final Clock clock) {
        this.repository = repository;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    public Optional<EnforcementResultNotificationEntity> find(final UUID id) {
        return requiresNew.execute(status -> repository.findById(id));
    }

    /** The Previous Share Snapshot (research.md R3): the most recent {@code SENT} row for the same hearing+reference. */
    public Optional<EnforcementResultNotificationEntity> previousShareSnapshot(final UUID hearingId, final String relatedReferenceNumber) {
        return requiresNew.execute(status -> repository.findPreviousShareSnapshot(hearingId, relatedReferenceNumber));
    }

    /**
     * Idempotently creates one {@code REQUESTED} row per unique {@code (triggerNotificationId, relatedReferenceNumber)}
     * (FR-015, research.md R10). Empty when this exact pair was already stored - a duplicate/retried fan-out of the
     * same trigger call, not a new row.
     */
    public Optional<EnforcementResultNotificationEntity> createRequested(final UUID triggerNotificationId, final UUID hearingId,
                                                                         final LocalDate hearingDate, final String relatedReferenceNumber,
                                                                         final NotificationType notificationType, final String caseUrn,
                                                                         final String divisionCode, final Area area,
                                                                         final UUID prosecutionCaseId) {
        final EnforcementResultNotificationEntity entity = new EnforcementResultNotificationEntity();
        entity.setId(UUID.randomUUID());
        entity.setTriggerNotificationId(triggerNotificationId);
        entity.setHearingId(hearingId);
        entity.setHearingDate(hearingDate);
        entity.setRelatedReferenceNumber(relatedReferenceNumber);
        entity.setNotificationType(notificationType);
        entity.setCaseUrn(caseUrn);
        // division_code/area are derived locally (never looked up) and are known as soon as relatedReferenceNumber
        // is, so both NOT NULL columns are populated at creation time, not left for MatchResultNotificationTask
        entity.setDivisionCode(divisionCode);
        entity.setArea(area);
        entity.setStatus(ResultNotificationStatus.REQUESTED);
        // FR-020: prosecutionCaseId is available here alongside caseUrn; persisting it now lets UploadCaseMaterialTask
        // read it from the row later without re-fetching the hearing event (independence principle, FR-010)
        entity.setProsecutionCaseId(prosecutionCaseId);
        entity.setCaseMaterialStatus(CaseMaterialStatus.NOT_STARTED);
        Optional<EnforcementResultNotificationEntity> created;
        try {
            created = requiresNew.execute(status -> Optional.of(repository.saveAndFlush(entity)));
        } catch (DataIntegrityViolationException e) {
            // never the reference number itself: it is this row's GOB account number (constitution IV)
            log.info("Enforcement result notification for trigger {} already exists; no new row", triggerNotificationId);
            created = Optional.empty();
        }
        return created;
    }

    public void markSuppressed(final UUID id) {
        update(id, n -> n.setStatus(ResultNotificationStatus.SUPPRESSED));
    }

    /** Feature 008 (R9): parked at once as rejected; the inbox has to be added in reference data first. */
    public void markInboxNotFound(final UUID id, final String divisionCode, final Area area) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.INBOX_NOT_FOUND);
            n.setFailureKind(FailureKind.REJECTED);
            n.setLastError(INBOX_NOT_FOUND);
            n.setDivisionCode(divisionCode);
            n.setArea(area);
        });
    }

    public void markDocRequested(final UUID id, final String divisionCode, final Area area, final String teamEmail,
                                 final String resultShortCodesJson, final String payloadFileUri, final String destinationFileUri) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.DOC_REQUESTED);
            n.setWaitingSince(Instant.now(clock));
            n.setFailureKind(null);
            n.setLastError(null);
            n.setDivisionCode(divisionCode);
            n.setArea(area);
            n.setTeamEmail(teamEmail);
            n.setResultShortCodes(resultShortCodesJson);
            n.setPayloadFileUri(payloadFileUri);
            n.setDestinationFileUri(destinationFileUri);
        });
    }

    /**
     * The document is ready: only while the row waits for it ({@code DOC_REQUESTED}). False for any other state, so a
     * second document for the same row (a request sent again) never starts a second email (feature 008, FR-011).
     * {@code thenInSameTransaction} (the next steps' jobs) is saved in the same transaction: if it fails, the row stays
     * {@code DOC_REQUESTED} and the redelivered event moves it again, so the email is never left without a job.
     */
    public boolean markDocReady(final UUID id, final Runnable thenInSameTransaction) {
        return Boolean.TRUE.equals(requiresNew.execute(status -> {
            final EnforcementResultNotificationEntity entity = repository.findById(id).orElseThrow();
            final boolean waiting = entity.getStatus() == ResultNotificationStatus.DOC_REQUESTED;
            if (waiting) {
                entity.setStatus(ResultNotificationStatus.DOC_READY);
                entity.setWaitingSince(null);
                repository.saveAndFlush(entity);
                thenInSameTransaction.run();
            }
            return waiting;
        }));
    }

    /**
     * Feature 008 (FR-022): the {@code generate-document} call failed after the row was marked {@code DOC_REQUESTED}, so
     * the row is set back to {@code REQUESTED} and the match retry requests the document again (safe, research R9).
     * Left alone when the document already arrived.
     */
    public void reopenDocRequest(final UUID id) {
        update(id, n -> {
            if (n.getStatus() == ResultNotificationStatus.DOC_REQUESTED) {
                n.setStatus(ResultNotificationStatus.REQUESTED);
                n.setWaitingSince(null);
            }
        });
    }

    /** {@code error} is a code (an exception class name or a fixed code), never reply or payload text. */
    public void markDocFailed(final UUID id, final String error, final FailureKind kind) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.DOC_FAILED);
            n.setFailureKind(kind);
            n.setLastError(truncated(error));
            n.setWaitingSince(null);
        });
    }

    public void markEmailRequested(final UUID id) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.EMAIL_REQUESTED);
            n.setWaitingSince(Instant.now(clock));
            n.setFailureKind(null);
            n.setLastError(null);
        });
    }

    /**
     * Feature 008 (FR-011): the {@code send-email-notification} command could not be sent after the row was marked
     * {@code EMAIL_REQUESTED}, so the row goes back to the state it was dispatched from and the retry sends it.
     */
    public void reopenEmailRequest(final UUID id, final ResultNotificationStatus dispatchedFrom) {
        update(id, n -> {
            if (n.getStatus() == ResultNotificationStatus.EMAIL_REQUESTED) {
                n.setStatus(dispatchedFrom);
                n.setWaitingSince(null);
            }
        });
    }

    /** A late {@code notification-sent} still wins over a parked "outcome unknown": Notify did send it. */
    public void markSent(final UUID id) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.SENT);
            n.setWaitingSince(null);
            n.setFailureKind(null);
            n.setLastError(null);
        });
    }

    /** {@code error} is a code (an exception class name or a fixed code), never reply or payload text. */
    public void markEmailFailed(final UUID id, final String error, final FailureKind kind) {
        update(id, n -> {
            n.setStatus(ResultNotificationStatus.EMAIL_FAILED);
            n.setFailureKind(kind);
            n.setLastError(truncated(error));
            n.setWaitingSince(null);
        });
    }

    /** FR-018: only after {@code notification-sent} confirms delivery - never before. */
    public void markPurged(final UUID id) {
        update(id, n -> n.setPurgedAt(Instant.now(clock)));
    }

    /** FR-020: generates and persists {@code material_id} once; a retry must reuse it, never re-generate. */
    public UUID allocateMaterialId(final UUID id) {
        return requiresNew.execute(status -> {
            final EnforcementResultNotificationEntity entity = repository.findById(id).orElseThrow();
            if (entity.getMaterialId() == null) {
                entity.setMaterialId(UUID.randomUUID());
            }
            entity.setCaseMaterialStatus(CaseMaterialStatus.UPLOADING);
            return repository.saveAndFlush(entity).getMaterialId();
        });
    }

    public void markCaseMaterialUploaded(final UUID id) {
        update(id, n -> n.setCaseMaterialStatus(CaseMaterialStatus.UPLOADED));
    }

    public void markCaseMaterialAttached(final UUID id) {
        update(id, n -> n.setCaseMaterialStatus(CaseMaterialStatus.ATTACHED));
    }

    // error is logged, not persisted - case_material_status has no dedicated error column of its own, unlike the
    // email path's shared last_error
    public void markCaseMaterialUploadFailed(final UUID id, final String error) {
        log.info("Enforcement result notification {} UPLOAD_FAILED: error={}", id, error);
        update(id, n -> n.setCaseMaterialStatus(CaseMaterialStatus.UPLOAD_FAILED));
    }

    public void markCaseMaterialAttachFailed(final UUID id, final String error) {
        log.info("Enforcement result notification {} ATTACH_FAILED: error={}", id, error);
        update(id, n -> n.setCaseMaterialStatus(CaseMaterialStatus.ATTACH_FAILED));
    }

    private void update(final UUID id, final Consumer<EnforcementResultNotificationEntity> change) {
        requiresNew.executeWithoutResult(status -> {
            final EnforcementResultNotificationEntity entity = repository.findById(id).orElseThrow();
            change.accept(entity);
            repository.saveAndFlush(entity);
        });
    }

    private static String truncated(final String error) {
        return error == null || error.length() <= LAST_ERROR_MAX ? error : error.substring(0, LAST_ERROR_MAX);
    }
}
