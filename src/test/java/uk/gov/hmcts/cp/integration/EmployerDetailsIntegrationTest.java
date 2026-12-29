package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import uk.gov.hmcts.cp.config.PayloadJson;
import uk.gov.hmcts.cp.support.LibraContract;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * CIMD-4836: resulted with ENFAEOC (libraCode AEOC, CIMD-4594-style clone), the real attached payload (2026-12-22)
 * showed neither {@code nowsDataRequest} nor {@code employerDetails} on the outbound hearingResultedRequest, although
 * the resulted judicial result carried the full employer prompt block.
 */
class EmployerDetailsIntegrationTest extends WorkflowStubsIntegrationTestBase {

    @Test
    void enfaeoc_should_request_nows_items_and_include_employer_details() {
        processWithFreshDefinitionIds("hearing-resulted-enforcement-enfaeoc.json");

        final String body = singlePost().getBodyAsString();
        final JsonNode root = PayloadJson.MAPPER.readTree(body);
        assertThat(root.path("results").get(0).path("resultCode").asString()).isEqualTo("AEOC");
        final JsonNode items = root.path("nowsDataRequest").path("nowsDataItems");
        assertThat(items.valueStream().map(item -> item.path("name").asString()).toList())
                .containsExactlyInAnyOrder("Account Number", "Account Balance", "Account Terms to Pay");
        final JsonNode employer = root.path("employerDetails");
        assertThat(employer.path("employerName").asString()).isEqualTo("test employer");
        assertThat(employer.path("employerReference").asString()).isEqualTo("EMO01");
        assertThat(employer.path("employerAddress1").asString()).isEqualTo("emp add1");
        assertThat(employer.path("employerAddress2").asString()).isEqualTo("emp add2");
        assertThat(employer.path("employerAddress3").asString()).isEqualTo("emp add3");
        assertThat(employer.path("employerAddress4").asString()).isEqualTo("emp add4");
        assertThat(employer.path("employerAddress5").asString()).isEqualTo("emp add5");
        assertThat(employer.path("employerPostcode").asString()).isEqualTo("TA1 1AT");
        assertThat(employer.has("employerEmailAddress")).isFalse();
        assertThat(employer.has("employerTelephone")).isFalse();
        assertThat(LibraContract.hearingResultedRequestViolations(body)).isEmpty();
    }

    private static LoggedRequest singlePost() {
        final List<LoggedRequest> posts = STUBS.findAll(postRequestedFor(urlEqualTo(GATEWAY_PATH)));
        assertThat(posts).hasSize(1);
        return posts.getFirst();
    }
}
