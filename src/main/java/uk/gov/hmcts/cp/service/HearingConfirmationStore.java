package uk.gov.hmcts.cp.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The task's writes to a hearing confirmation row (feature 008, research R8): each commits on its own and only while
 * the row still has the version the task read. False means a newer event changed the row meanwhile: the task then runs
 * again with the newer data instead of recording an outcome for the older one.
 */
@Component
public class HearingConfirmationStore {

    private final HearingConfirmationRepository repository;
    private final TransactionTemplate requiresNew;
    private final Clock clock;

    public HearingConfirmationStore(final HearingConfirmationRepository repository, final PlatformTransactionManager transactionManager,
                                    final Clock clock) {
        this.repository = repository;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    public Optional<HearingConfirmationEntity> find(final UUID id) {
        return requiresNew.execute(status -> repository.findById(id));
    }

    public boolean markSending(final UUID id, final long version, final String caseUrn, final String courtHearingLocation) {
        return changed(() -> repository.markSending(id, version, caseUrn, courtHearingLocation, Instant.now(clock)));
    }

    /** {@code kind} and {@code code} are null for an outcome without a failure (SENT, NOT_ENFORCEMENT). */
    public boolean markStatus(final UUID id, final long version, final HearingConfirmationStatus status, final FailureKind kind,
                              final String code) {
        return changed(() -> repository.updateStatus(id, version, status, kind, code, Instant.now(clock)));
    }

    private boolean changed(final java.util.function.IntSupplier update) {
        return Boolean.TRUE.equals(requiresNew.execute(status -> update.getAsInt() == 1));
    }
}
