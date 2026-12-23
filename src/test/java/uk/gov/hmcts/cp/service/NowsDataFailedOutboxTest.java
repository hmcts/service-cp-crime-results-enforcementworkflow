package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Feature 008 (US5, R11; tasks T074, T077): the outbox job of the held-NOWs failure event, only while it is on. */
class NowsDataFailedOutboxTest {

    private static final UUID ID = UUID.randomUUID();

    private final ExecutionService executionService = mock(ExecutionService.class);
    private final NotificationProperties properties = new NotificationProperties();
    private final NowsDataFailedOutbox outbox = new NowsDataFailedOutbox(executionService, properties,
            Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC));

    @Test
    void off_by_default_no_job_should_be_saved() {
        outbox.queue(ID, FailedStage.PROCESS, uk.gov.hmcts.cp.entity.FailureKind.REJECTED);

        verify(executionService, never()).executeWith(any());
    }

    @Test
    void on_the_job_should_hold_the_notification_id_and_the_reason_code_only() {
        properties.setNowsDataFailedEventEnabled(true);

        outbox.queue(ID, FailedStage.PROCESS, uk.gov.hmcts.cp.entity.FailureKind.REJECTED);
        outbox.queue(ID, FailedStage.PUBLISH, null);

        final ArgumentCaptor<ExecutionInfo> jobs = ArgumentCaptor.forClass(ExecutionInfo.class);
        verify(executionService, org.mockito.Mockito.times(2)).executeWith(jobs.capture());
        assertThat(jobs.getAllValues()).extracting(ExecutionInfo::getAssignedTaskName).containsOnly(NowsDataFailedOutbox.PUBLISH_NOWS_DATA_FAILED);
        assertThat(jobs.getAllValues()).extracting(job -> job.getJobData().toString()).containsExactly(
                "{\"notificationId\":\"" + ID + "\",\"reasonCode\":\"PROCESS_PARKED\",\"failureKind\":\"REJECTED\"}",
                "{\"notificationId\":\"" + ID + "\",\"reasonCode\":\"PUBLISH_PARKED\",\"failureKind\":\"OUTCOME_UNKNOWN\"}");
        assertThat(NowsDataFailedOutbox.notificationIdOf(jobs.getValue().getJobData())).isEqualTo(ID);
        assertThat(NowsDataFailedOutbox.reasonCodeOf(jobs.getValue().getJobData())).isEqualTo("PUBLISH_PARKED");
        assertThat(NowsDataFailedOutbox.failureKindOf(jobs.getAllValues().getFirst().getJobData()))
                .isEqualTo(uk.gov.hmcts.cp.entity.FailureKind.REJECTED);
        // a job queued before the kind was kept
        assertThat(NowsDataFailedOutbox.failureKindOf(jakarta.json.Json.createObjectBuilder().add("notificationId", ID.toString())
                .add("reasonCode", "PROCESS_PARKED").build())).isEqualTo(uk.gov.hmcts.cp.entity.FailureKind.OUTCOME_UNKNOWN);
    }
}
