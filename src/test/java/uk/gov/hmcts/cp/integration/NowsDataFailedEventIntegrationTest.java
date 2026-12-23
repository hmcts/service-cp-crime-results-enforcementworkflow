package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import uk.gov.hmcts.cp.config.NotificationProperties;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.support.Fixtures;
import uk.gov.hmcts.cp.support.NowsDataFailedEventContract;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 008 (US5, FR-017, research R11; tasks T074): when a share is parked and the event is switched on, hearing-nows
 * is told its held NOWs will get no GOB data: one {@code public.enforcementworkflow.enforcement-nows-data-failed} event,
 * with its {@code CPPNAME}, valid against hearing-nows' schema, published by the outbox job saved with the parked status.
 * Switched off (the default), nothing is published and no outbox job is saved.
 */
@ExtendWith(OutputCaptureExtension.class)
class NowsDataFailedEventIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String ENFORCEMENT = "events/hearing-resulted-enforcement.json";
    private static final String REJECTED = "{\"error\":\"LIBRA_REJECTED\",\"message\":\"defendant Edward Harrison\","
            + "\"details\":{\"libraStatus\":400,\"errorCode\":\"E400\",\"errorDescription\":null}}";

    @Autowired
    private NotificationProperties properties;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void switchOff() {
        properties.setNowsDataFailedEventEnabled(false);
    }

    @Test
    void aParkedShareShouldTellHearingNowsOnceWhenSwitchedOn(final CapturedOutput output) throws Exception {
        properties.setNowsDataFailedEventEnabled(true);
        publishedNowsDataFailedEvents();
        stubGatewayStatus(422, REJECTED);

        final UUID id = notifyShare(ENFORCEMENT, "nows-failed-on");
        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.STORED_FAILURE);

        final List<String> events = awaitEvents(1);
        final JsonNode event = Fixtures.MAPPER.readTree(events.getFirst());
        assertThat(event.path("_metadata").path("name").asString()).isEqualTo(NOWS_DATA_FAILED_EVENT);
        assertThat(event.path("hearingId").asString()).isEqualTo(notification(id).getHearingId().toString());
        assertThat(event.path("reasonCode").asString()).isEqualTo("PROCESS_PARKED");
        assertThat(event.path("failureKind").asString()).isEqualTo("REJECTED");
        assertThat(event.path("nows")).isNotEmpty();
        assertThat(NowsDataFailedEventContract.violations(events.getFirst())).isEmpty();
        // ids and codes only (constitution IV): neither the gateway's text nor the request's data
        assertThat(events.getFirst()).doesNotContain("Edward", "Harrison");
        assertThat(output.getAll()).contains("held NOWs told GOB data will not come (PROCESS_PARKED");
        // the outbox job is done; the share stays parked
        await().atMost(PROCESSING_TIMEOUT).until(() -> outboxJobs(id) == 0);
        assertThat(notification(id).getStatus()).isEqualTo(NotificationStatus.STORED_FAILURE);
    }

    @Test
    void switchedOffNothingShouldBePublishedNorQueued() {
        publishedNowsDataFailedEvents();
        stubGatewayStatus(422, REJECTED);

        final UUID id = notifyShare(ENFORCEMENT, "nows-failed-off");
        await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() == NotificationStatus.STORED_FAILURE);

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(4)).until(() -> publishedNowsDataFailedEvents().isEmpty());
        assertThat(outboxJobs(id)).isZero();
    }

    private List<String> awaitEvents(final int count) {
        final List<String> events = new java.util.ArrayList<>();
        await().atMost(PROCESSING_TIMEOUT).until(() -> {
            events.addAll(publishedNowsDataFailedEvents());
            return events.size() >= count;
        });
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).until(() -> {
            events.addAll(publishedNowsDataFailedEvents());
            return true;
        });
        assertThat(events).hasSize(count);
        return events;
    }

    private int outboxJobs(final UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM jobs WHERE assigned_task_name = 'PUBLISH_NOWS_DATA_FAILED'"
                + " AND job_data::jsonb ->> 'notificationId' = ?", Integer.class, id.toString());
    }
}
