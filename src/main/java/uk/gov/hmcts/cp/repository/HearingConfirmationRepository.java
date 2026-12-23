package uk.gov.hmcts.cp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Feature 008 (data-model §4): hearing confirmation rows; every outcome write is checked against the row's version. */
@Repository
public interface HearingConfirmationRepository extends JpaRepository<HearingConfirmationEntity, UUID> {

    Optional<HearingConfirmationEntity> findByCaseIdAndHearingId(UUID caseId, UUID hearingId);

    /** Rows SENDING since before {@code cutoff}: the pod stopped mid-call (R5). */
    @Query("SELECT h.id FROM HearingConfirmationEntity h WHERE h.status = :status AND h.updatedAt < :cutoff")
    List<UUID> findByStatusUpdatedBefore(@Param("status") HearingConfirmationStatus status, @Param("cutoff") Instant cutoff);

    /**
     * Moves the row on only while it still has {@code version}: 1 when it did, 0 when a newer event changed it meanwhile
     * (the task then runs again with the newer data). Bumps the version.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE HearingConfirmationEntity h SET h.status = :status, h.failureKind = :kind, h.lastError = :code,"
            + " h.updatedAt = :now, h.version = h.version + 1 WHERE h.id = :id AND h.version = :version")
    int updateStatus(@Param("id") UUID id, @Param("version") long version, @Param("status") HearingConfirmationStatus status,
                     @Param("kind") FailureKind kind, @Param("code") String code, @Param("now") Instant now);

    /** SENDING, with what is being sent, only while the row still has {@code version}; counts the attempt. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE HearingConfirmationEntity h SET h.status = uk.gov.hmcts.cp.entity.HearingConfirmationStatus.SENDING,"
            + " h.caseUrn = :caseUrn, h.courtHearingLocation = :location, h.failureKind = NULL, h.lastError = NULL,"
            + " h.attemptCount = h.attemptCount + 1, h.updatedAt = :now, h.version = h.version + 1"
            + " WHERE h.id = :id AND h.version = :version")
    int markSending(@Param("id") UUID id, @Param("version") long version, @Param("caseUrn") String caseUrn,
                    @Param("location") String location, @Param("now") Instant now);

    /** The stale sweep (R5): a row still SENDING becomes PARKED, whatever its version. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE HearingConfirmationEntity h SET h.status = uk.gov.hmcts.cp.entity.HearingConfirmationStatus.PARKED,"
            + " h.failureKind = :kind, h.lastError = :code, h.updatedAt = :now, h.version = h.version + 1"
            + " WHERE h.id = :id AND h.status = uk.gov.hmcts.cp.entity.HearingConfirmationStatus.SENDING")
    int parkIfSending(@Param("id") UUID id, @Param("kind") FailureKind kind, @Param("code") String code, @Param("now") Instant now);
}
