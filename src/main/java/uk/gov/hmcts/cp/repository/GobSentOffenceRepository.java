package uk.gov.hmcts.cp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.cp.entity.GobSentOffenceEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface GobSentOffenceRepository extends JpaRepository<GobSentOffenceEntity, UUID> {

    List<GobSentOffenceEntity> findByCaseIdAndOffenceIdIn(UUID caseId, Collection<UUID> offenceIds);

    List<GobSentOffenceEntity> findByCaseIdAndJudicialResultIdIn(UUID caseId, Collection<UUID> judicialResultIds);

    /** Releases a submission's items (feature 008, R3): a share that was not delivered must be able to send them again. */
    @Modifying
    @Query("delete from GobSentOffenceEntity o where o.submissionId = :submissionId")
    int deleteBySubmissionId(@Param("submissionId") UUID submissionId);
}
