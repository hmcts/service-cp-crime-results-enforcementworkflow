package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jms.UncategorizedJmsException;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.EnforcementNotificationNowEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.messaging.GobDataEventPublisher;
import uk.gov.hmcts.cp.support.NowsDataFailedEventContract;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (US5, FR-017, research R11; tasks T074): the held-NOWs failure event built and published by its own job:
 * valid against hearing-nows' schema, ids and codes only; a broker outage retried 5/10/20 s then parked.
 */
@ExtendWith(OutputCaptureExtension.class)
class PublishNowsDataFailedTaskTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID HEARING_ID = UUID.randomUUID();
    private static final UUID DEFENDANT = UUID.randomUUID();
    private static final UUID OTHER_DEFENDANT = UUID.randomUUID();
    private static final UUID REQUEST = UUID.randomUUID();
    private static final UUID OTHER_REQUEST = UUID.randomUUID();
    private static final Instant SHARED = Instant.parse("2026-05-03T14:30:00Z");

    private final NotificationStore store = mock(NotificationStore.class);
    private final GobDataEventPublisher publisher = mock(GobDataEventPublisher.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final JobParking parking = new JobParking(meters);
    private final NotificationRetries retries = new NotificationRetries(new NotificationProperties(), store, parking);
    private final PublishNowsDataFailedTask task = new PublishNowsDataFailedTask(store, publisher, retries, parking);

    @Test
    void the_event_should_list_the_shares_now_requests_with_the_reason_and_kind() {
        givenShare(null, FailureKind.REJECTED);

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        final ObjectNode event = published();
        assertThat(event.path("hearingId").asString()).isEqualTo(HEARING_ID.toString());
        assertThat(event.path("nows")).hasSize(2);
        assertThat(event.path("reasonCode").asString()).isEqualTo("PROCESS_PARKED");
        assertThat(event.path("failureKind").asString()).isEqualTo("REJECTED");
        assertThat(event.path("sharedTime").asString()).isEqualTo(SHARED.toString());
        assertThat(NowsDataFailedEventContract.violations(event.toString())).isEmpty();
    }

    // as for the GOB data event: the defendant's NOW requests only, once the share's defendant is known
    @Test
    void the_event_should_list_only_the_defendants_requests_when_known() {
        givenShare(DEFENDANT, FailureKind.REJECTED);
        when(store.find(ID)).thenReturn(Optional.of(parkedAt(DEFENDANT, uk.gov.hmcts.cp.entity.FailedStage.PUBLISH, FailureKind.REJECTED)));

        task.execute(info("PUBLISH_PARKED", 4));

        assertThat(published().path("nows")).singleElement()
                .satisfies(now -> assertThat(now.path("requestId").asString()).isEqualTo(REQUEST.toString()));
    }

    @Test
    void a_share_without_now_requests_should_publish_nothing(final CapturedOutput output) {
        final EnforcementNotificationEntity notification = notification(null, FailureKind.REJECTED);
        when(store.find(ID)).thenReturn(Optional.of(notification));
        when(store.nowsOf(ID)).thenReturn(List.of());

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        verify(publisher, never()).publishNowsDataFailed(any());
        assertThat(output.getAll()).contains("nothing to tell hearing-nows (PROCESS_PARKED, REJECTED)");
    }

    // feature 008 review: restarted (and perhaps published) before this job ran: telling hearing-nows now would fail NOWs
    // that are getting their data
    @Test
    void a_share_no_longer_parked_should_publish_nothing() {
        givenShare(null, FailureKind.REJECTED);
        final EnforcementNotificationEntity restarted = notification(null, null);
        restarted.setStatus(uk.gov.hmcts.cp.entity.NotificationStatus.PUBLISHED);
        when(store.find(ID)).thenReturn(Optional.of(restarted));

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(publisher, never()).publishNowsDataFailed(any());
    }

    @Test
    void a_share_that_is_gone_should_publish_nothing() {
        when(store.find(ID)).thenReturn(Optional.empty());

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(publisher, never()).publishNowsDataFailed(any());
    }

    // the share's park is never undone: only this job retries, then parks
    @Test
    void a_broker_outage_should_be_retried_then_parked() {
        givenShare(null, FailureKind.REJECTED);
        when(publisher.publishNowsDataFailed(any())).thenThrow(new UncategorizedJmsException("broker down"));

        assertThat(task.execute(info("PROCESS_PARKED", 2)).isShouldRetry()).isTrue();
        ParkedAssertions.assertParked(task.execute(info("PROCESS_PARKED", 1)));

        verify(store, never()).markStoredFailure(any(), any(), any(), any());
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "GOB_DATA").counter().count()).isEqualTo(1);
    }

    @Test
    void retries_should_be_those_of_task_2() {
        assertThat(task.getRetryDurationsInSecs()).contains(List.of(5L, 10L, 20L, 20L));
    }

    // feature 008 review: the kind is the park's, from the job data (a restart clears the share's own); a job queued
    // before the kind was kept reports outcome unknown
    @Test
    void a_job_without_a_kind_should_be_reported_as_outcome_unknown() {
        givenShare(null, FailureKind.REJECTED);

        task.execute(info(jakarta.json.Json.createObjectBuilder().add("notificationId", ID.toString()).add("reasonCode", "PROCESS_PARKED")
                .build(), 4));

        assertThat(published().path("failureKind").asString()).isEqualTo("OUTCOME_UNKNOWN");
    }

    // Tech Lead review (2026-12-23): parked, restarted and parked again differently before this job ran. This job's
    // reason is stale; the later park's own job tells hearing-nows the current one
    @Test
    void a_share_parked_again_at_another_stage_should_publish_nothing(final CapturedOutput output) {
        givenShare(null, FailureKind.REJECTED);
        when(store.find(ID)).thenReturn(Optional.of(parkedAt(null, uk.gov.hmcts.cp.entity.FailedStage.PUBLISH, FailureKind.REJECTED)));

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        verify(publisher, never()).publishNowsDataFailed(any());
        assertThat(output.getAll()).contains("no longer parked by this park");
    }

    @Test
    void a_share_parked_again_with_another_kind_should_publish_nothing() {
        givenShare(null, FailureKind.NOT_DELIVERED);

        assertThat(task.execute(info("PROCESS_PARKED", 4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        verify(publisher, never()).publishNowsDataFailed(any());
    }

    // the later park's job: matches the share's current park and publishes it
    @Test
    void the_job_of_the_current_park_should_publish_it() {
        givenShare(null, FailureKind.NOT_DELIVERED);
        when(store.find(ID)).thenReturn(Optional.of(parkedAt(null, uk.gov.hmcts.cp.entity.FailedStage.PUBLISH, FailureKind.NOT_DELIVERED)));

        task.execute(info(jakarta.json.Json.createObjectBuilder().add("notificationId", ID.toString()).add("reasonCode", "PUBLISH_PARKED")
                .add("failureKind", "NOT_DELIVERED").build(), 4));

        final ObjectNode event = published();
        assertThat(event.path("reasonCode").asString()).isEqualTo("PUBLISH_PARKED");
        assertThat(event.path("failureKind").asString()).isEqualTo("NOT_DELIVERED");
    }

    // a job queued before the kind was kept is matched on its stage only
    @Test
    void a_job_without_a_kind_should_not_publish_for_another_stage() {
        givenShare(null, FailureKind.REJECTED);
        when(store.find(ID)).thenReturn(Optional.of(parkedAt(null, uk.gov.hmcts.cp.entity.FailedStage.PUBLISH, FailureKind.REJECTED)));

        task.execute(info(jakarta.json.Json.createObjectBuilder().add("notificationId", ID.toString()).add("reasonCode", "PROCESS_PARKED")
                .build(), 4));

        verify(publisher, never()).publishNowsDataFailed(any());
    }

    private static EnforcementNotificationEntity parkedAt(final UUID masterDefendantId, final uk.gov.hmcts.cp.entity.FailedStage stage,
                                                          final FailureKind kind) {
        final EnforcementNotificationEntity notification = notification(masterDefendantId, kind);
        notification.setFailedStage(stage);
        return notification;
    }

    private void givenShare(final UUID masterDefendantId, final FailureKind kind) {
        when(store.find(ID)).thenReturn(Optional.of(notification(masterDefendantId, kind)));
        when(store.nowsOf(ID)).thenReturn(List.of(new EnforcementNotificationNowEntity(REQUEST, ID, DEFENDANT),
                new EnforcementNotificationNowEntity(OTHER_REQUEST, ID, OTHER_DEFENDANT)));
        final HearingResultSubmissionEntity submission = new HearingResultSubmissionEntity();
        submission.setSharedTime(SHARED);
        when(store.submissionsOf(ID)).thenReturn(List.of(submission));
        when(publisher.publishNowsDataFailed(any())).thenReturn(UUID.randomUUID());
    }

    private static EnforcementNotificationEntity notification(final UUID masterDefendantId, final FailureKind kind) {
        final EnforcementNotificationEntity notification = new EnforcementNotificationEntity();
        notification.setId(ID);
        notification.setHearingId(HEARING_ID);
        notification.setMasterDefendantId(masterDefendantId);
        notification.setFailureKind(kind);
        notification.setStatus(uk.gov.hmcts.cp.entity.NotificationStatus.STORED_FAILURE);
        return notification;
    }

    private ObjectNode published() {
        final ArgumentCaptor<ObjectNode> captor = ArgumentCaptor.forClass(ObjectNode.class);
        verify(publisher).publishNowsDataFailed(captor.capture());
        return captor.getValue();
    }

    /** The outbox job as queued at the park, with the park's kind (REJECTED). */
    private static ExecutionInfo info(final String reasonCode, final int retriesRemaining) {
        return info(jakarta.json.Json.createObjectBuilder().add("notificationId", ID.toString()).add("reasonCode", reasonCode)
                .add("failureKind", "REJECTED").build(), retriesRemaining);
    }

    private static ExecutionInfo info(final jakarta.json.JsonObject jobData, final int retriesRemaining) {
        return ExecutionInfo.executionInfo()
                .withJobData(jobData)
                .withAssignedTaskName(NowsDataFailedOutbox.PUBLISH_NOWS_DATA_FAILED).withAssignedTaskStartTime(ZonedDateTime.now())
                .withExecutionStatus(ExecutionStatus.STARTED).withRetryAttemptsRemaining(retriesRemaining).build();
    }
}
