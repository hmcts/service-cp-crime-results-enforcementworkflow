package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.support.Fixtures;

import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 008 (spec Edge Cases, FR-010, FR-011; test review 2026-12-22): a support restart of a parked share, end to end,
 * in the cases the spec lists that no other test covers:
 * <ul>
 *   <li>a share parked for a mapping failure is mapped and sent once the data is fixed in CP and it is restarted;</li>
 *   <li>a parked job restarted twice by mistake: the second restart finds nothing, nothing is sent twice;</li>
 *   <li>a parked share whose offences a later share sent meanwhile: the restart sends none of them again.</li>
 * </ul>
 */
class ParkedShareRestartIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String RESTART = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL, worker_lock_time = NULL"
            + " WHERE assigned_task_name = 'PROCESS_ENFORCEMENT_NOTIFICATION' AND job_data::jsonb ->> 'notificationId' = ?"
            + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'";
    private static final String NOT_DELIVERED = "{\"error\":\"LIBRA_NOT_DELIVERED\",\"message\":\"Libra hearing-result call failed (no response)\","
            + "\"details\":{\"libraStatus\":null,\"errorCode\":null,\"errorDescription\":null}}";

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aMappingFailureFixedInCpShouldBeSentOnceAfterARestart() {
        publishedGobDataEvents();
        final UUID id = notifyShare("events/hearing-resulted-missing-account-number.json", "restart-mapping");
        awaitParked(id);
        assertThat(notification(id).getFailureKind()).isEqualTo(FailureKind.REJECTED);
        assertThat(gatewayPosts()).isZero();

        // the account number is fixed in CP: the Results query now answers with it; support restarts the share
        stubResults(hearingIdOf("events/hearing-resulted-enforcement.json"), Fixtures.json("events/hearing-resulted-enforcement.json"));
        assertThat(jdbc.update(RESTART, id.toString())).isEqualTo(1);

        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.PUBLISHED);
        assertThat(gatewayPosts()).isEqualTo(1);
        // the mapping-failed row was reopened and reused: one row for the share
        assertThat(repository.findByCorrelationId(id)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED));
        assertThat(publishedGobDataEvents()).hasSize(1);
    }

    @Test
    void aParkedJobRestartedTwiceByMistakeShouldBeSentOnce() {
        publishedGobDataEvents();
        stubGatewayStatus(422, "{\"error\":\"LIBRA_REJECTED\",\"details\":{\"libraStatus\":400,\"errorCode\":\"E400\",\"errorDescription\":null}}");
        final UUID id = notifyShare("events/hearing-resulted-enforcement.json", "restart-twice");
        awaitParked(id);
        stubGateway(GATEWAY_RESPONSE);

        assertThat(jdbc.update(RESTART, id.toString())).isEqualTo(1);
        // the second restart (a mistake, e.g. run twice) finds no parked job: the first has already moved it
        assertThat(jdbc.update(RESTART, id.toString())).isZero();

        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.PUBLISHED);
        assertThat(jdbc.update(RESTART, id.toString())).isZero();
        assertThat(gatewayPosts()).isEqualTo(2);
        assertThat(publishedGobDataEvents()).hasSize(1);
    }

    @Test
    void aRestartShouldNotResendOffencesALaterShareSentMeanwhile() {
        publishedGobDataEvents();
        // the first share cannot be delivered on any attempt: retried, then parked; its offence is released (R3)
        stubGatewayStatus(503, NOT_DELIVERED);
        final UUID first = notifyShare("events/hearing-resulted-day1-offence1-only.json", "restart-first");
        awaitParked(first);
        assertThat(notification(first).getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
        final int postsWhileDown = gatewayPosts();

        // a later share of the same offence is sent and accepted meanwhile
        stubGateway(GATEWAY_RESPONSE);
        final UUID later = notifyShare("events/hearing-resulted-day2-offence1-repeated-only.json", "restart-later");
        awaitFinal(later);
        assertThat(gatewayPosts()).isEqualTo(postsWhileDown + 1);

        // support restarts the first share: the offence is not sent again
        assertThat(jdbc.update(RESTART, first.toString())).isEqualTo(1);
        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(first).getStatus() != NotificationStatus.STORED_FAILURE
                && notification(first).getStatus().isFinal());
        assertThat(gatewayPosts()).isEqualTo(postsWhileDown + 1);
        assertThat(repository.findByCorrelationId(first)).extracting(HearingResultSubmissionEntity::getStatus)
                .doesNotContain(SubmissionStatus.SUCCEEDED, SubmissionStatus.FAILED);
    }

    private void awaitParked(final UUID id) {
        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.STORED_FAILURE);
        await().atMost(PROCESSING_TIMEOUT).until(() -> jdbc.queryForObject("SELECT count(*) FROM jobs WHERE job_data::jsonb ->> 'notificationId' = ?"
                + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'", Integer.class, id.toString()) == 1);
    }

    private static int gatewayPosts() {
        return STUBS.findAll(postRequestedFor(urlEqualTo(GATEWAY_PATH))).size();
    }

    private static UUID hearingIdOf(final String fixture) {
        return UUID.fromString(Fixtures.MAPPER.readTree(Fixtures.json(fixture)).path("hearing").path("id").asString());
    }
}
