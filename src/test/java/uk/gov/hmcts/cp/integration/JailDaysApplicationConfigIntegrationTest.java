package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.hmcts.cp.entity.SubmissionStatus;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * CIMD-4695/CIMD-4253 with the jail-days configuration of {@code application.yaml} (no {@code paymentterms-test}
 * profile), so {@code cp.hearing-result.jail-days-prompt-references} is the real, confirmed CP reference ("for").
 * The fixture is shaped like the real CW payload from CIMD-4695's comment (2026-12-10, judicialResultPromptTypeId
 * e88c5759-c917-41a1-8cdd-e22ecb9cf5ae): the "for" prompt's value is "{@code <N> Days|Weeks|Months|Years}" (e.g.
 * "20 Days"), and SC carries the same prompt shape.
 */
class JailDaysApplicationConfigIntegrationTest extends WorkflowStubsIntegrationTestBase {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void cw_and_sc_each_with_a_for_prompt_should_be_sent_with_jail_days() {
        processWithFreshDefinitionIds("hearing-resulted-enforcement-cw-sc-jail-days.json");

        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).as(row::getErrorDetail).isEqualTo(SubmissionStatus.SUCCEEDED);
            final JsonNode payload = JSON.readTree(row.getRequestPayload());
            final JsonNode results = payload.path("results");
            assertThat(results.valueStream().map(r -> r.path("resultCode").asString())).containsExactly("CW", "SC");
            assertThat(results.valueStream().map(r -> r.path("jailDays").asInt())).containsExactly(20, 150);
            assertThat(payload.path("enforcement").path("prisonSentenceIndicator").asString()).isEqualTo("Y");
        });
        STUBS.verify(1, postRequestedFor(urlEqualTo(GATEWAY_PATH)));
    }
}
