package uk.gov.hmcts.cp.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EnforcementResultNotificationRepository extends JpaRepository<EnforcementResultNotificationEntity, UUID> {

    Optional<EnforcementResultNotificationEntity> findByTriggerNotificationIdAndRelatedReferenceNumber(
            UUID triggerNotificationId, String relatedReferenceNumber);

    /**
     * The Previous Share Snapshot (feature 005, research.md R3): the single most recent {@code SENT} row for the same
     * hearing+reference, used only for the "original" side of an AMEND_RESHARE comparison. Implemented in US2 (T052).
     */
    default Optional<EnforcementResultNotificationEntity> findPreviousShareSnapshot(final UUID hearingId,
                                                                                    final String relatedReferenceNumber) {
        return findByHearingIdAndRelatedReferenceNumberAndStatusOrderByReceivedAtDesc(
                hearingId, relatedReferenceNumber, ResultNotificationStatus.SENT, Limit.of(1))
                .stream().findFirst();
    }

    List<EnforcementResultNotificationEntity> findByHearingIdAndRelatedReferenceNumberAndStatusOrderByReceivedAtDesc(
            UUID hearingId, String relatedReferenceNumber, ResultNotificationStatus status, Limit limit);

    /**
     * Feature 008 (R9): the rows waiting in {@code status} since before {@code cutoff}. A row from before V1.018 has no
     * {@code waiting_since}; its last change stands in for it.
     */
    @Query("SELECT n.id FROM EnforcementResultNotificationEntity n WHERE n.status = :status"
            + " AND COALESCE(n.waitingSince, n.updatedAt) < :cutoff")
    List<UUID> findWaitingSince(@Param("status") ResultNotificationStatus status, @Param("cutoff") Instant cutoff);

    /**
     * Feature 008: fails the row only while it still waits in {@code waiting}; 1 when it did, 0 when the row has moved on
     * (an answer or the wait sweeper got there first). Bumps the version, like any other write to this row.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE EnforcementResultNotificationEntity n SET n.status = :failed, n.failureKind = :kind, n.lastError = :code,"
            + " n.waitingSince = NULL, n.updatedAt = :now, n.version = n.version + 1 WHERE n.id = :id AND n.status = :waiting")
    int failIfWaiting(@Param("id") UUID id, @Param("waiting") ResultNotificationStatus waiting,
                      @Param("failed") ResultNotificationStatus failed, @Param("kind") FailureKind kind,
                      @Param("code") String code, @Param("now") Instant now);
}
