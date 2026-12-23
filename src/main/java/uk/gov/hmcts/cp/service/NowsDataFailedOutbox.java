package uk.gov.hmcts.cp.service;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.UUID;

import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.STARTED;

/**
 * Feature 008 (US5, FR-017, research R11): the transactional outbox of the held-NOWs failure event. When a share's
 * Task 1 or Task 2 is parked, a {@code PUBLISH_NOWS_DATA_FAILED} job is saved in the same transaction as the parked
 * status (job data: the notification id and the reason code); the job publishes the event. A park whose status write
 * fails therefore publishes nothing, and a broker outage at that moment loses nothing. Only while
 * {@code cp.notification.nows-data-failed-event-enabled} is on, so no idle jobs build up before hearing-nows subscribes.
 */
@Component
@RequiredArgsConstructor
public class NowsDataFailedOutbox {

    public static final String PUBLISH_NOWS_DATA_FAILED = "PUBLISH_NOWS_DATA_FAILED";
    /** Task 1 (processing the share, the call to GOB) was parked. */
    public static final String PROCESS_PARKED = "PROCESS_PARKED";
    /** Task 2 (publishing the share's GOB data) was parked. */
    public static final String PUBLISH_PARKED = "PUBLISH_PARKED";

    private static final String NOTIFICATION_ID = "notificationId";
    private static final String REASON_CODE = "reasonCode";
    private static final String FAILURE_KIND = "failureKind";

    private final ExecutionService executionService;
    private final NotificationProperties properties;
    private final Clock clock;

    /**
     * Saves the event's job in the caller's transaction, when the event is switched on. The failure kind is the park's,
     * taken now (feature 008 review: a restart clears the share's own kind before the job may run).
     */
    public void queue(final UUID notificationId, final FailedStage parkedStage, final FailureKind kind) {
        if (properties.isNowsDataFailedEventEnabled()) {
            executionService.executeWith(executionInfo()
                    .withJobData(Json.createObjectBuilder().add(NOTIFICATION_ID, notificationId.toString())
                            .add(REASON_CODE, reasonCodeFor(parkedStage))
                            .add(FAILURE_KIND, kindFor(kind).name()).build())
                    .withAssignedTaskName(PUBLISH_NOWS_DATA_FAILED)
                    .withAssignedTaskStartTime(ZonedDateTime.now(clock))
                    .withExecutionStatus(STARTED)
                    .build());
        }
    }

    /** The event's reason code for a parked stage. */
    public static String reasonCodeFor(final FailedStage parkedStage) {
        return parkedStage == FailedStage.PUBLISH ? PUBLISH_PARKED : PROCESS_PARKED;
    }

    /** The event's failure kind for a park's kind: outcome unknown when the park has none. */
    public static FailureKind kindFor(final FailureKind kind) {
        return kind == null ? FailureKind.OUTCOME_UNKNOWN : kind;
    }

    public static UUID notificationIdOf(final JsonObject jobData) {
        return UUID.fromString(jobData.getString(NOTIFICATION_ID));
    }

    public static String reasonCodeOf(final JsonObject jobData) {
        return jobData.getString(REASON_CODE);
    }

    /** Whether the job data holds the park's failure kind (jobs queued before the kind was kept do not). */
    public static boolean keepsFailureKind(final JsonObject jobData) {
        return jobData.containsKey(FAILURE_KIND);
    }

    /** The park's failure kind; a job queued before the kind was kept defaults to outcome unknown. */
    public static FailureKind failureKindOf(final JsonObject jobData) {
        return FailureKind.valueOf(jobData.getString(FAILURE_KIND, FailureKind.OUTCOME_UNKNOWN.name()));
    }
}
