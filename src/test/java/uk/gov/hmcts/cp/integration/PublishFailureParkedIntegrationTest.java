package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.messaging.GobDataEventPublisher;
import uk.gov.hmcts.cp.service.JobParking;
import uk.gov.hmcts.cp.service.NotificationStore;
import uk.gov.hmcts.cp.service.NotificationTasks;
import uk.gov.hmcts.cp.service.PublishGobDataTask;
import uk.gov.hmcts.cp.service.SendingRecord;
import uk.gov.hmcts.cp.service.SubmissionKey;
import uk.gov.hmcts.cp.service.SubmissionStore;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (Q4, Q5; tasks T041): publishing a share's GOB data fails on every attempt (the broker is down: the
 * publisher is replaced by a mock that throws), so Task 2 is retried and then parked at stage PUBLISH; once the broker is
 * back, the restarted job publishes once and the share is never sent to GOB again.
 *
 * <p>The task, the stores and the parking run for real against Postgres; the runs are made by the test, with the attempts
 * cp-task-manager would give them, because every cached test context polls the same jobs table (the executor itself is
 * covered by {@code JobParkingIntegrationTest} and scenarios 67 and 68).
 */
class PublishFailureParkedIntegrationTest extends WorkflowStubsIntegrationTestBase {

    private static final String REQUEST = "{\"defendantDetails\":{\"prosecutorDefendantId\":\"1234567890\"}}";

    @MockitoBean
    private GobDataEventPublisher publisher;

    @Autowired
    private PublishGobDataTask task;

    @Autowired
    private NotificationStore notificationStore;

    @Autowired
    private SubmissionStore submissionStore;

    @Test
    void publishingThatFailsUntilParkedShouldBePublishedOnceAfterARestart() {
        final UUID id = readyToPublish();
        when(publisher.publish(any())).thenThrow(new UncategorizedJmsException("broker down"));

        assertThat(task.execute(run(id, 4)).isShouldRetry()).isTrue();
        assertThat(task.execute(run(id, 3)).isShouldRetry()).isTrue();
        assertThat(task.execute(run(id, 2)).isShouldRetry()).isTrue();
        final ExecutionInfo last = task.execute(run(id, 1));

        assertThat(last.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(last.isShouldRetry()).isFalse();
        assertThat(last.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
        assertThat(notification(id)).satisfies(n -> {
            assertThat(n.getStatus()).isEqualTo(NotificationStatus.STORED_FAILURE);
            assertThat(n.getFailedStage()).isEqualTo(FailedStage.PUBLISH);
            assertThat(n.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
            assertThat(n.getLastError()).isEqualTo("UncategorizedJmsException");
        });

        // the broker is back and support restarts the job: it publishes once; GOB is not contacted again
        reset(publisher);
        when(publisher.publish(any())).thenReturn(UUID.randomUUID());
        final ExecutionInfo restarted = task.execute(run(id, 1));

        assertThat(restarted.getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        assertThat(notification(id).getStatus()).isEqualTo(NotificationStatus.PUBLISHED);
        verify(publisher, times(1)).publish(any());
        assertThat(repository.findByCorrelationId(id)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED));
        STUBS.verify(0, anyRequestedFor(anyUrl()));
    }

    /** A share whose GOB data is ready: the submission GOB accepted, with an account number and NOWS data items. */
    private UUID readyToPublish() {
        final UUID id = newNotification(UUID.randomUUID(), LocalDate.parse("2026-05-03"));
        final SubmissionKey key = new SubmissionKey(id, UUID.randomUUID(), LocalDate.parse("2026-05-03"), UUID.randomUUID(),
                UUID.randomUUID(), "E012345678", Instant.parse("2026-05-03T14:30:00Z"));
        final UUID submissionId = ((SendingRecord.Recorded) submissionStore.recordSending(key, REQUEST, List.of())).submissionId();
        submissionStore.recordSucceeded(submissionId, GATEWAY_RESPONSE, 200);
        notificationStore.markReadyToPublish(id, submissionId, FIXTURE_MASTER_DEFENDANT_ID, false, null);
        return id;
    }

    /** A run of the share's PUBLISH_GOB_DATA job with the attempts cp-task-manager would give it. */
    private static ExecutionInfo run(final UUID id, final int attemptsRemaining) {
        return ExecutionInfo.executionInfo().withJobData(NotificationTasks.jobData(id)).withAssignedTaskName(NotificationTasks.PUBLISH_GOB_DATA)
                .withAssignedTaskStartTime(ZonedDateTime.now()).withExecutionStatus(ExecutionStatus.STARTED)
                .withRetryAttemptsRemaining(attemptsRemaining).build();
    }
}
