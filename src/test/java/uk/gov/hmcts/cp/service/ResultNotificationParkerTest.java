package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.repository.EnforcementResultNotificationRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (FR-023, design gap 012; tasks T049, T050): a step that fails outside a job is failed and given a parked
 * job only while its row still waits; otherwise nothing changes, so one row never has two parked jobs.
 */
class ResultNotificationParkerTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private final EnforcementResultNotificationRepository repository = mock(EnforcementResultNotificationRepository.class);
    private final ResultNotificationTasks tasks = mock(ResultNotificationTasks.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ResultNotificationParker parker = new ResultNotificationParker(repository, tasks, new JobParking(meters),
            mock(PlatformTransactionManager.class), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void a_waiting_document_should_fail_and_get_a_parked_match_job() {
        when(repository.failIfWaiting(ID, ResultNotificationStatus.DOC_REQUESTED, ResultNotificationStatus.DOC_FAILED,
                FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_TIMEOUT, NOW)).thenReturn(1);

        assertThat(parker.failDocument(ID, FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_TIMEOUT)).isTrue();

        verify(tasks).queueParked(ResultNotificationTasks.MATCH_RESULT_NOTIFICATION, ID);
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "RESULT_NOTIFICATION").counter().count()).isEqualTo(1);
    }

    @Test
    void a_waiting_email_not_delivered_should_fail_and_get_a_parked_dispatch_job() {
        when(repository.failIfWaiting(ID, ResultNotificationStatus.EMAIL_REQUESTED, ResultNotificationStatus.EMAIL_FAILED,
                FailureKind.NOT_DELIVERED, ResultNotificationParker.EMAIL_NOT_DELIVERED, NOW)).thenReturn(1);

        assertThat(parker.failEmail(ID, FailureKind.NOT_DELIVERED, ResultNotificationParker.EMAIL_NOT_DELIVERED)).isTrue();

        verify(tasks).queueParked(ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL, ID);
    }

    // feature 008 review: a rejected email (e.g. a bad inbox in reference data) restarts from MATCH, which reads the
    // inbox again, instead of sending to the same address
    @Test
    void a_rejected_email_should_get_a_parked_match_job() {
        when(repository.failIfWaiting(ID, ResultNotificationStatus.EMAIL_REQUESTED, ResultNotificationStatus.EMAIL_FAILED,
                FailureKind.REJECTED, ResultNotificationParker.EMAIL_REJECTED, NOW)).thenReturn(1);

        assertThat(parker.failEmail(ID, FailureKind.REJECTED, ResultNotificationParker.EMAIL_REJECTED)).isTrue();

        verify(tasks).queueParked(ResultNotificationTasks.MATCH_RESULT_NOTIFICATION, ID);
    }

    @Test
    void a_row_no_longer_waiting_should_get_no_job_and_no_park() {
        when(repository.failIfWaiting(any(), any(), any(), any(), any(), any())).thenReturn(0);

        assertThat(parker.failEmail(ID, FailureKind.NOT_DELIVERED, ResultNotificationParker.EMAIL_NOT_DELIVERED)).isFalse();

        verify(tasks, never()).queueParked(any(), any());
        assertThat(meters.find(JobParking.PARKED_COUNTER).counter()).isNull();
    }
}
