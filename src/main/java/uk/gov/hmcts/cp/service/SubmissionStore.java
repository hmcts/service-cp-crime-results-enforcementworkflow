package uk.gov.hmcts.cp.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.config.PayloadJson;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.GobSentOffenceEntity;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.mapper.MappingFailureReason;
import uk.gov.hmcts.cp.repository.GobSentOffenceRepository;
import uk.gov.hmcts.cp.repository.HearingResultSubmissionRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists hearing-result submissions (data-model.md §3). Each write is its own short transaction, committed on its
 * own even inside cp-task-manager's task transaction (REQUIRES_NEW, feature 003), so a SENDING row is durable before
 * the HTTP call to the gateway and is never rolled back by a later failure of the same task. Two unique keys enforce idempotency
 * (constitution Principle III): {@code (correlation_id, case_id, defendant_id)}, at most one submission per
 * share (feature 002 research R18/R19), and the sent-offence keys of {@code gob_sent_offence}, each offence
 * (or result not attached to an offence) sent to GOB at most once (FR-018).
 */
@Component
public class SubmissionStore {

    public static final String OUTCOME_UNKNOWN_INTERRUPTED = "INTERRUPTED – outcome at GOB unknown";
    private static final int CASE_URN_MAX = 36;
    private static final Comparator<SentItem> SENT_ITEM_ORDER = Comparator
            .comparing(SentItem::offenceId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(SentItem::judicialResultId, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final HearingResultSubmissionRepository repository;
    private final GobSentOffenceRepository sentOffenceRepository;
    private final HearingResultProperties properties;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public SubmissionStore(final HearingResultSubmissionRepository repository, final GobSentOffenceRepository sentOffenceRepository,
                           final HearingResultProperties properties, final Clock clock,
                           final PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.sentOffenceRepository = sentOffenceRepository;
        this.properties = properties;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Optional<ExistingSubmission> findExisting(final UUID correlationId, final UUID caseId, final UUID defendantId) {
        return repository.findByCorrelationIdAndCaseIdAndDefendantId(correlationId, caseId, defendantId)
                .map(e -> new ExistingSubmission(e.getId(), e.getStatus(), e.getUpdatedAt()));
    }

    /**
     * Inserts the SENDING row and the items it sends ({@code gob_sent_offence}) in one transaction, so an item is
     * recorded as sent exactly when its submission is. {@link SendingRecord.AlreadyRecorded} when a row for the
     * same share, case and defendant exists (a concurrent or repeated delivery); {@link SendingRecord.ItemsAlreadySent}
     * when another share recorded one of the items meanwhile (nothing is recorded; the caller filters again).
     */
    public SendingRecord recordSending(final SubmissionKey key, final String requestJson, final List<SentItem> sentItems) {
        final Optional<HearingResultSubmissionEntity> notDelivered = repository
                .findByCorrelationIdAndCaseIdAndDefendantId(key.correlationId(), key.caseId(), key.defendantId())
                .filter(row -> row.getStatus() == SubmissionStatus.NOT_DELIVERED);
        return notDelivered.isPresent() ? resend(key, notDelivered.get().getId(), requestJson, sentItems)
                : recordNewSending(key, requestJson, sentItems);
    }

    private SendingRecord recordNewSending(final SubmissionKey key, final String requestJson, final List<SentItem> sentItems) {
        final HearingResultSubmissionEntity entity = newRow(key, SubmissionStatus.SENDING);
        entity.setRequestPayload(requestJson);
        SendingRecord record;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                repository.saveAndFlush(entity);
                // a fixed insert order, so two concurrent shares sending overlapping items cannot deadlock on the unique keys
                sentItems.stream().sorted(SENT_ITEM_ORDER)
                        .forEach(item -> sentOffenceRepository.saveAndFlush(sentItemRow(key, entity.getId(), item)));
            });
            record = new SendingRecord.Recorded(entity.getId());
        } catch (DataIntegrityViolationException e) {
            if (findExisting(key.correlationId(), key.caseId(), key.defendantId()).isPresent()) {
                record = new SendingRecord.AlreadyRecorded();
            } else if (anyAlreadySent(key.caseId(), sentItems)) {
                record = new SendingRecord.ItemsAlreadySent();
            } else {
                throw new IllegalStateException("Could not record SENDING submission for hearing " + key.hearingId() + " case "
                        + key.caseId() + " defendant " + key.defendantId() + " (integrity violation other than the unique keys)");
            }
        }
        return record;
    }

    /**
     * Feature 008 (CIMD-4635, research R3): the next attempt of a share that was not delivered reuses its row (the unique
     * key holds): back to SENDING with the new payload, one more attempt, and its items recorded as sent again, in one
     * transaction. {@link SendingRecord.ItemsAlreadySent} when another share sent one of them meanwhile (the row stays
     * NOT_DELIVERED; the caller filters again). Only one job runs a notification, so no other attempt reuses it at the
     * same time.
     */
    private SendingRecord resend(final SubmissionKey key, final UUID id, final String requestJson, final List<SentItem> sentItems) {
        SendingRecord record;
        try {
            record = transactionTemplate.execute(status -> {
                final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
                final SendingRecord result;
                if (row.getStatus() == SubmissionStatus.NOT_DELIVERED) {
                    row.setStatus(SubmissionStatus.SENDING);
                    row.setRequestPayload(requestJson);
                    row.setAttemptCount(row.getAttemptCount() + 1);
                    row.setHttpStatus(null);
                    row.setErrorDetail(null);
                    row.setFailureKind(null);
                    repository.saveAndFlush(row);
                    sentItems.stream().sorted(SENT_ITEM_ORDER)
                            .forEach(item -> sentOffenceRepository.saveAndFlush(sentItemRow(key, id, item)));
                    result = new SendingRecord.Recorded(id);
                } else {
                    result = new SendingRecord.AlreadyRecorded();
                }
                return result;
            });
        } catch (DataIntegrityViolationException e) {
            if (anyAlreadySent(key.caseId(), sentItems)) {
                record = new SendingRecord.ItemsAlreadySent();
            } else {
                throw new IllegalStateException("Could not resend submission " + id + " for hearing " + key.hearingId()
                        + " (integrity violation other than the sent-offence keys)");
            }
        }
        return record;
    }

    /**
     * Feature 008 (CIMD-4635, research R3): the gateway certainly did not deliver it. In one transaction the row becomes
     * NOT_DELIVERED and its items are released, so the retry really sends them again; nothing reached GOB.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markNotDelivered(final UUID id, final Integer httpStatus, final String detail) {
        final HearingResultSubmissionEntity entity = repository.findById(id).orElseThrow();
        entity.setStatus(SubmissionStatus.NOT_DELIVERED);
        entity.setFailureKind(FailureKind.NOT_DELIVERED);
        entity.setHttpStatus(httpStatus);
        entity.setErrorDetail(detail);
        sentOffenceRepository.deleteBySubmissionId(id);
    }

    /**
     * Feature 008 (FR-003, FR-006): something CP depends on was unavailable before the call (e.g. reference data), so
     * nothing reached GOB. Recorded as NOT_DELIVERED, with no request payload and nothing marked as sent; retried.
     */
    public void recordNotDelivered(final SubmissionKey key, final String detail) {
        final HearingResultSubmissionEntity entity = newRow(key, SubmissionStatus.NOT_DELIVERED);
        entity.setFailureKind(FailureKind.NOT_DELIVERED);
        entity.setErrorDetail("NOT_SENT – " + detail);
        insertIfAbsent(entity);
    }

    /** Unsendable: the request could not be built (FR-013). There is no request payload; {@code detail} carries no PII. */
    public void recordMappingFailed(final SubmissionKey key, final MappingFailureReason reason, final String detail) {
        final HearingResultSubmissionEntity entity = newRow(key, SubmissionStatus.MAPPING_FAILED);
        entity.setErrorDetail(reason + ": " + detail);
        insertIfAbsent(entity);
    }

    /**
     * None of the defendant's results is a code GOB accepts (FR-009/FR-013). Returns the new row's id, or empty for a
     * repeated delivery.
     */
    public Optional<UUID> recordSkippedNoResultCode(final SubmissionKey key, final List<String> droppedCodes) {
        final HearingResultSubmissionEntity entity = newRow(key, SubmissionStatus.SKIPPED_NO_RESULT_CODE);
        entity.setErrorDetail("no result code to send; dropped " + droppedCodes);
        return insertIfAbsent(entity);
    }

    /**
     * Nothing left to send (feature 002 FR-018, FR-020): every offence already sent, or the rest adjourned.
     * {@code detail} carries counts only. Returns the new row's id, or empty for a repeated delivery.
     */
    public Optional<UUID> recordSkippedNothingNew(final SubmissionKey key, final String detail) {
        final HearingResultSubmissionEntity entity = newRow(key, SubmissionStatus.SKIPPED_NOTHING_NEW);
        entity.setErrorDetail(detail);
        return insertIfAbsent(entity);
    }

    /**
     * The submissions GOB accepted for a case and defendant, most recent first (feature 002 research R16: the
     * GOB data reused for a reshare or a share with nothing new).
     */
    public List<SucceededSubmission> findSucceeded(final UUID caseId, final UUID defendantId) {
        return repository.findByCaseIdAndDefendantIdAndStatusOrderByCreatedAtDesc(caseId, defendantId, SubmissionStatus.SUCCEEDED).stream()
                .map(e -> new SucceededSubmission(e.getId(), e.getRequestPayload(), e.getResponsePayload()))
                .toList();
    }

    /**
     * The gateway rejected the call or its outcome is unknown ({@code kind}, feature 008). {@code httpStatus} is null when no
     * response was received. Never resent automatically: the notification is parked (FR-007).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailed(final UUID id, final Integer httpStatus, final String detail, final FailureKind kind) {
        final HearingResultSubmissionEntity entity = repository.findById(id).orElseThrow();
        entity.setStatus(SubmissionStatus.FAILED);
        entity.setHttpStatus(httpStatus);
        entity.setErrorDetail(detail);
        entity.setFailureKind(kind);
    }

    /**
     * Feature 008 (R4): a restart by support reopens the notification's FAILED and MAPPING_FAILED submissions: they become
     * NOT_DELIVERED with their items released, so the share is mapped and sent again (reusing the row). A SUCCEEDED
     * submission is never reopened. Returns how many were reopened.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int reopenForRestart(final UUID notificationId) {
        int reopened = 0;
        for (final HearingResultSubmissionEntity row : repository.findByCorrelationId(notificationId)) {
            if (row.getStatus() == SubmissionStatus.FAILED || row.getStatus() == SubmissionStatus.MAPPING_FAILED) {
                row.setStatus(SubmissionStatus.NOT_DELIVERED);
                sentOffenceRepository.deleteBySubmissionId(row.getId());
                reopened++;
            }
        }
        return reopened;
    }

    public List<UUID> findStaleSending(final Instant cutoff) {
        return repository.findIdsByStatusUpdatedBefore(SubmissionStatus.SENDING, cutoff);
    }

    /** A stale SENDING row becomes FAILED with an unknown outcome, and is never resent (research.md R19). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markInterrupted(final UUID id) {
        repository.failIfSending(id, OUTCOME_UNKNOWN_INTERRUPTED, Instant.now(clock), SubmissionStatus.FAILED, SubmissionStatus.SENDING,
                FailureKind.OUTCOME_UNKNOWN);
    }

    private static HearingResultSubmissionEntity newRow(final SubmissionKey key, final SubmissionStatus status) {
        final HearingResultSubmissionEntity entity = new HearingResultSubmissionEntity();
        entity.setId(UUID.randomUUID());
        entity.setCorrelationId(key.correlationId());
        entity.setHearingId(key.hearingId());
        entity.setCaseId(key.caseId());
        entity.setDefendantId(key.defendantId());
        // a caseUrn over 36 characters is never truncated (Principle VI): the row keeps an empty value instead (also for null)
        entity.setCaseUrn(key.caseUrn() != null && key.caseUrn().length() <= CASE_URN_MAX ? key.caseUrn() : "");
        entity.setSharedTime(key.sharedTime());
        entity.setStatus(status);
        return entity;
    }

    private static GobSentOffenceEntity sentItemRow(final SubmissionKey key, final UUID submissionId, final SentItem item) {
        final GobSentOffenceEntity row = new GobSentOffenceEntity();
        row.setId(UUID.randomUUID());
        row.setCaseId(key.caseId());
        row.setOffenceId(item.offenceId());
        row.setJudicialResultId(item.judicialResultId());
        row.setSubmissionId(submissionId);
        return row;
    }

    private boolean anyAlreadySent(final UUID caseId, final List<SentItem> items) {
        final List<UUID> offenceIds = items.stream().map(SentItem::offenceId).filter(Objects::nonNull).toList();
        final List<UUID> resultIds = items.stream().map(SentItem::judicialResultId).filter(Objects::nonNull).toList();
        return !offenceIds.isEmpty() && !sentOffenceRepository.findByCaseIdAndOffenceIdIn(caseId, offenceIds).isEmpty()
                || !resultIds.isEmpty() && !sentOffenceRepository.findByCaseIdAndJudicialResultIdIn(caseId, resultIds).isEmpty();
    }

    /**
     * Inserts the row, or returns empty when a row for the same share/case/defendant already exists (the
     * unique key). Any other integrity violation (e.g. a NOT NULL column) is a defect, not a duplicate. It is
     * rethrown without the database message, which can contain the payload (PII). A NOT_DELIVERED row (feature 008) is
     * the earlier attempt of this share, not a duplicate: it takes the new outcome instead.
     */
    private Optional<UUID> insertIfAbsent(final HearingResultSubmissionEntity entity) {
        Optional<UUID> id;
        try {
            id = Optional.of(transactionTemplate.execute(status -> repository.saveAndFlush(entity).getId()));
        } catch (DataIntegrityViolationException e) {
            final Optional<ExistingSubmission> existing = findExisting(entity.getCorrelationId(), entity.getCaseId(),
                    entity.getDefendantId());
            if (existing.isEmpty()) {
                throw new IllegalStateException("Could not record " + entity.getStatus() + " submission for hearing "
                        + entity.getHearingId() + " case " + entity.getCaseId() + " defendant " + entity.getDefendantId()
                        + " (integrity violation other than the unique key)");
            }
            id = existing.get().status() == SubmissionStatus.NOT_DELIVERED ? takeOver(existing.get().id(), entity) : Optional.empty();
        }
        return id;
    }

    /** The NOT_DELIVERED row of an earlier attempt takes this attempt's outcome (same share, case and defendant). */
    private Optional<UUID> takeOver(final UUID id, final HearingResultSubmissionEntity outcome) {
        return Optional.ofNullable(transactionTemplate.execute(status -> {
            final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
            UUID taken = null;
            if (row.getStatus() == SubmissionStatus.NOT_DELIVERED) {
                row.setStatus(outcome.getStatus());
                row.setErrorDetail(outcome.getErrorDetail());
                row.setFailureKind(outcome.getFailureKind());
                row.setHttpStatus(null);
                row.setRequestPayload(null);
                row.setAttemptCount(row.getAttemptCount() + 1);
                repository.saveAndFlush(row);
                taken = id;
            }
            return taken;
        }));
    }

    /**
     * GOB accepted the submission (a 2xx). The reply is kept even when it isn't JSON (research.md R24):
     * {@code response_payload} is jsonb, so such a reply is stored as a JSON string, and a blank one as null.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSucceeded(final UUID id, final String responseBody, final int httpStatus) {
        final HearingResultSubmissionEntity entity = repository.findById(id).orElseThrow();
        entity.setStatus(SubmissionStatus.SUCCEEDED);
        entity.setResponsePayload(asJsonb(responseBody));
        entity.setHttpStatus(httpStatus);
    }

    private static String asJsonb(final String body) {
        String json = null;
        if (body != null && !body.isBlank()) {
            try {
                PayloadJson.MAPPER.readTree(body);
                json = body;
            } catch (JacksonException e) {
                json = PayloadJson.MAPPER.writeValueAsString(body);
            }
        }
        return json;
    }
}
