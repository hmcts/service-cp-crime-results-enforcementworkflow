package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.cp.entity.FailedStage;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.service.JobParking;
import uk.gov.hmcts.cp.service.StaleSubmissionSweeper;

import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 008 (FR-005, research R5; tasks T039, T040): a share whose pod stopped mid-call (its submission left SENDING
 * and its job locked by the stopped worker) is parked by the stale sweeper as "outcome unknown" with its job, and a
 * restart by support then sends it once. A job whose lock is still fresh is left to its own run.
 *
 * <p>The interrupted state is set up from a real share: it is first parked as not delivered (gateway 503), then its rows
 * are set back as a stopped pod would leave them.
 */
class StaleSendingParkedIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String ENFORCEMENT = "events/hearing-resulted-enforcement.json";
    private static final String RESTART_SQL = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL,"
            + " worker_lock_time = NULL WHERE job_data::jsonb ->> 'notificationId' = ? AND assigned_task_start_time = '2050-01-01T00:00:00Z'";

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StaleSubmissionSweeper sweeper;

    @Autowired
    private uk.gov.hmcts.cp.service.StaleSendingParker parker;

    @Test
    void aShareInterruptedMidSendShouldBeParkedAndSentOnceAfterARestart() {
        final UUID id = interruptedShare("flow-it-stale", "10 minutes");

        sweeper.sweep();

        assertThat(repository.findByCorrelationId(id)).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
            assertThat(row.getFailureKind()).isEqualTo(FailureKind.OUTCOME_UNKNOWN);
            assertThat(row.getErrorDetail()).isEqualTo("INTERRUPTED – outcome at GOB unknown");
        });
        assertThat(notification(id)).satisfies(n -> {
            assertThat(n.getStatus()).isEqualTo(NotificationStatus.STORED_FAILURE);
            assertThat(n.getFailedStage()).isEqualTo(FailedStage.PROCESS);
            assertThat(n.getFailureKind()).isEqualTo(FailureKind.OUTCOME_UNKNOWN);
            assertThat(n.getLastError()).isEqualTo("INTERRUPTED");
        });
        assertThat(job(id)).satisfies(job -> {
            assertThat(((java.sql.Timestamp) job.get("assigned_task_start_time")).toInstant())
                    .isEqualTo(JobParking.PARKED_UNTIL.withZoneSameInstant(ZoneOffset.UTC).toInstant());
            assertThat(job.get("worker_id")).isNull();
            assertThat(job.get("worker_lock_time")).isNull();
            assertThat(((Number) job.get("retry_attempts_remaining")).intValue()).isEqualTo(1);
        });

        // support checked GOB (runbook) and restarts it: the share is sent once more and published
        final int postsBefore = STUBS.findAll(postRequestedFor(urlEqualTo(GATEWAY_PATH))).size();
        stubGateway(GATEWAY_RESPONSE);
        assertThat(jdbc.update(RESTART_SQL, id.toString())).isEqualTo(1);

        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.PUBLISHED);
        assertThat(STUBS.findAll(postRequestedFor(urlEqualTo(GATEWAY_PATH)))).hasSize(postsBefore + 1);
        assertThat(repository.findByCorrelationId(id)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED));
        assertThat(publishedGobDataEvents()).hasSize(1);
    }

    @Test
    void aShareWhoseJobIsStillRunningShouldBeLeftAlone() {
        final UUID id = interruptedShare("flow-it-stale-fresh", "0 minutes");

        sweeper.sweep();

        assertThat(repository.findByCorrelationId(id)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SENDING));
        assertThat(notification(id).getStatus()).isEqualTo(NotificationStatus.PROCESSING);
        assertThat(job(id).get("worker_id")).isNotNull();
    }

    // feature 008 review: two sweeps of the same stale row (e.g. two pods): only the one that moves the row parks it
    @Test
    void aSecondSweepOfTheSameRowShouldParkNothing() {
        final UUID id = interruptedShare("flow-it-stale-twice", "10 minutes");
        final UUID submissionId = repository.findByCorrelationId(id).getFirst().getId();
        final java.time.Instant now = java.time.Instant.now();

        assertThat(parker.park(submissionId, now.minusSeconds(300), now)).contains(id);
        assertThat(parker.park(submissionId, now.minusSeconds(300), now)).isEmpty();
    }

    // a row that completed meanwhile is never overwritten: the parker changes nothing
    @Test
    void aRowThatIsNoLongerSendingShouldBeLeftAlone() {
        final UUID id = interruptedShare("flow-it-stale-done", "10 minutes");
        jdbc.update("UPDATE hearing_result_submission SET status = 'SUCCEEDED' WHERE correlation_id = ?", id);
        final UUID submissionId = repository.findByCorrelationId(id).getFirst().getId();

        assertThat(parker.park(submissionId, java.time.Instant.now().minusSeconds(300), java.time.Instant.now())).isEmpty();
        assertThat(notification(id).getStatus()).isEqualTo(NotificationStatus.PROCESSING);
    }

    /** A real share, set back to the state a pod stopping mid-call leaves: SENDING 10 minutes ago, job locked. */
    private UUID interruptedShare(final String requestKey, final String lockAge) {
        publishedGobDataEvents();
        stubGatewayStatus(503, "{\"error\":\"LIBRA_NOT_DELIVERED\"}");
        final UUID id = notifyShare(ENFORCEMENT, requestKey);
        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.STORED_FAILURE);

        jdbc.update("UPDATE hearing_result_submission SET status = 'SENDING', failure_kind = NULL, error_detail = NULL,"
                + " updated_at = now() - interval '10 minutes' WHERE correlation_id = ?", id);
        jdbc.update("UPDATE enforcement_notification SET status = 'PROCESSING' WHERE id = ?", id);
        jdbc.update("UPDATE jobs SET worker_id = ?, worker_lock_time = now() - CAST(? AS interval),"
                + " assigned_task_start_time = now() - interval '10 minutes' WHERE job_data::jsonb ->> 'notificationId' = ?",
                UUID.randomUUID(), lockAge, id.toString());
        return id;
    }

    private Map<String, Object> job(final UUID notificationId) {
        return jdbc.queryForMap("SELECT assigned_task_start_time, worker_id, worker_lock_time, retry_attempts_remaining FROM jobs"
                + " WHERE job_data::jsonb ->> 'notificationId' = ?", notificationId.toString());
    }
}
