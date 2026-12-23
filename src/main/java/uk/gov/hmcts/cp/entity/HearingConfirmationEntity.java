package uk.gov.hmcts.cp.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * One prosecution case and hearing from a {@code public.listing.hearing-confirmed}/{@code hearing-updated} event
 * (feature 008, data-model §4, research R8). It holds the event it came from ({@code event_created_at}: a newer event
 * replaces it, an older or equal one is dropped) and the state of its confirmation to Libra. The version guards the
 * newer-wins update against the running task.
 */
@Entity
@Table(name = "hearing_confirmation")
@Getter
@Setter
@NoArgsConstructor
public class HearingConfirmationEntity {

    @Id
    private UUID id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "hearing_id", nullable = false)
    private UUID hearingId;

    @Column(name = "event_name", nullable = false, length = 80)
    private String eventName;

    @Column(name = "event_created_at", nullable = false)
    private Instant eventCreatedAt;

    @Column(name = "sitting_day", nullable = false)
    private Instant sittingDay;

    @Column(name = "court_centre_code", nullable = false, length = 20)
    private String courtCentreCode;

    @Column(name = "court_room_id")
    private UUID courtRoomId;

    @Column(name = "case_urn", length = 30)
    private String caseUrn;

    @Column(name = "court_hearing_location", length = 20)
    private String courtHearingLocation;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private HearingConfirmationStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_kind", length = 20)
    private FailureKind failureKind;

    /** A code only, never free text (FR-025). */
    @Column(name = "last_error", length = 200)
    private String lastError;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    /* default */ void touch() {
        final Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }
}
