package uk.gov.hmcts.cp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.NotificationStatus;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface EnforcementNotificationRepository extends JpaRepository<EnforcementNotificationEntity, UUID> {

    /** Whether a first-time (not reshare) notification of the hearing, other than {@code id}, is in one of the states. */
    boolean existsByHearingIdAndReshareFalseAndIdNotAndStatusIn(UUID hearingId, UUID id, Collection<NotificationStatus> statuses);

    /**
     * CIMD-4834: candidates for the fallback repeat check of a notification with no {@code nows} (no request id to
     * look up by) - the same share, oldest received first. The caller still verifies the candidate itself has no
     * NOW rows, since this alone does not rule out an earlier notification of the same share that did carry NOWs.
     */
    List<EnforcementNotificationEntity> findByHearingIdAndHearingDateAndReshareOrderByReceivedAtAsc(
            UUID hearingId, LocalDate hearingDate, boolean reshare);

    /**
     * Feature 008 (R5): parks a notification interrupted mid-send, only while it is still {@code processing}, so a share that
     * has moved on is never overwritten.
     */
    @Modifying
    @Query("update EnforcementNotificationEntity n set n.status = :parked, n.failedStage = :stage, n.failureKind = :kind, "
            + "n.lastError = :code where n.id = :id and n.status = :processing")
    int parkIfProcessing(@Param("id") UUID id, @Param("parked") NotificationStatus parked, @Param("stage") FailedStage stage,
                         @Param("kind") FailureKind kind, @Param("code") String code, @Param("processing") NotificationStatus processing);
}
