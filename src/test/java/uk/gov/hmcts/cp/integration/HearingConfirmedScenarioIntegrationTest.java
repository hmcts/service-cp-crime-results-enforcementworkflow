package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;
import uk.gov.hmcts.cp.support.GatewayContract;
import uk.gov.hmcts.cp.support.HearingConfirmedScenarios;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 008: each scenario's hearing has an id (Listing's schema requires it); the confirmations are sent by jobs, so
 * the callbacks are matched in any order, and a scenario can state the row each case must end in ({@code confirmations}).
 * Five scenarios have new expectations from this feature's rules (renamed to match): 10, 14, 17, 18 and 21.
 * <p>
 * Feature 007: runs every folder under {@code src/test/resources/hearing-confirmed-scenarios/} (copied unchanged from
 * the enforcement gateway's {@code scenarios/hearing-confirmed/}) through the workflow's hearing confirmed intake: the
 * event is published on {@code public.event}, Progression and Reference Data answer as the scenario says, and the
 * confirmations the gateway stub receives must be exactly the expected ones, each valid against the contract's
 * {@code ConfirmedHearing}. Ported from the gateway's {@code HearingConfirmedScenarioIntegrationTest}; the expectations
 * are the gateway's. Differences (research R1, R9): the scenario's {@code apim} reply is the stubbed gateway's reply to
 * {@code POST /confirmedHearing}, because the workflow calls the gateway, not APIM; and the APIM subscription key is
 * not asserted here, because the gateway adds it (asserted in the gateway's {@code ConfirmedHearingGatewayIntegrationTest}).
 */
@ExtendWith(OutputCaptureExtension.class)
class HearingConfirmedScenarioIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String REFERENCEDATA_PATH = "/referencedata-query-api/query/api/rest/referencedata";

    static Stream<Named<Path>> scenarios() {
        return HearingConfirmedScenarios.folders("hearing-confirmed-scenarios");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void scenario(final Path folder, final CapturedOutput output) {
        final Scenario scenario = HearingConfirmedScenarios.read(folder.resolve("scenario.json"), Scenario.class);
        scenario.progression().forEach(HearingConfirmedScenarioIntegrationTest::stubProgression);
        scenario.referenceData().forEach(HearingConfirmedScenarioIntegrationTest::stubCourtroomOuCode);
        if (scenario.apim().body() != null && scenario.apim().status() / 100 != 2) {
            // feature 008: a failure answer is the gateway's ErrorResponse, with its code and message
            assertThat(GatewayContract.errorResponseViolations(scenario.apim().body())).as("stubbed error violates the gateway contract").isEmpty();
            assertThat(scenario.apim().body()).as("stubbed error has its code and message").contains("\"error\"", "\"message\"");
        }
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(5)
                .willReturn(withOptionalBody(aResponse().withStatus(scenario.apim().status()).withFixedDelay(scenario.apim().delayMs()),
                        scenario.apim().body())));

        publishPublicEvent(scenario.cppName(), scenario.event().toString());
        awaitHearingConfirmedProcessed();

        // feature 008: each case is confirmed by its own job, in parallel: callbacks are matched in any order
        final List<LoggedRequest> callbacks = confirmedHearingCallbacks();
        assertThat(callbacks).as("confirmedHearing callbacks").hasSize(scenario.expected().callbacks().size());
        final List<String> unmatched = new java.util.ArrayList<>(scenario.expected().callbacks().stream().map(JsonNode::toString).toList());
        for (final LoggedRequest callback : callbacks) {
            final String body = callback.getBodyAsString();
            final java.util.Optional<String> match = unmatched.stream()
                    .filter(expected -> equalToJson(expected).match(body).isExactMatch()).findFirst();
            assertThat(match).as("an expected callback for %s (left: %s)", body, unmatched).isPresent();
            unmatched.remove(match.get());
            assertThat(GatewayContract.confirmedHearingViolations(body)).as("ConfirmedHearing contract violations").isEmpty();
        }
        scenario.expected().confirmations().forEach((caseId, expected) -> {
            final HearingConfirmationEntity row = confirmations.findByCaseIdAndHearingId(UUID.fromString(caseId), hearingIdOf(scenario))
                    .orElseThrow(() -> new AssertionError("no hearing confirmation for case " + caseId));
            assertThat(row.getStatus().name()).as("status of case %s", caseId).isEqualTo(expected.status());
            assertThat(row.getFailureKind() == null ? null : row.getFailureKind().name()).as("failure kind of case %s", caseId)
                    .isEqualTo(expected.failureKind());
            assertThat(row.getLastError()).as("code of case %s", caseId).isEqualTo(expected.lastError());
        });
        scenario.expected().logMustNotContain().forEach(text -> assertThat(output.getAll()).as("log").doesNotContain(text));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private HearingConfirmationRepository confirmations;

    private static UUID hearingIdOf(final Scenario scenario) {
        final JsonNode hearing = scenario.event().has("confirmedHearing") ? scenario.event().get("confirmedHearing")
                : scenario.event().get("updatedHearing");
        return UUID.fromString(hearing.path("id").asString());
    }

    /** {@code {"ouCode": ..., "caseUrn": ...}} answers 200; {@code {"status": N}} answers with that status. */
    private static void stubProgression(final String caseId, final JsonNode answer) {
        if (answer.has("status")) {
            STUBS.stubFor(get(urlEqualTo(PROGRESSION_CASES_PATH + caseId)).atPriority(1)
                    .withHeader("Accept", equalTo("application/vnd.progression.query.case+json"))
                    .willReturn(withOptionalBody(aResponse().withStatus(answer.path("status").asInt()),
                            answer.has("body") ? answer.path("body").asString() : null)));
        } else {
            stubProgressionCase(caseId, answer.path("ouCode").asString(), answer.path("caseUrn").asString());
        }
    }

    /** {@code {"status": N}} answers with that status; anything else is the 200 body, e.g. {@code {"ouCourtRoomCodes": [...]}}. */
    private static void stubCourtroomOuCode(final String roomId, final JsonNode answer) {
        final String mediaType = "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json";
        STUBS.stubFor(get(urlEqualTo(REFERENCEDATA_PATH + "/police-opt-courtroom-mappings?courtRoomUuid=" + roomId)).atPriority(1)
                .withHeader("Accept", equalTo(mediaType))
                .willReturn(answer.has("status") ? aResponse().withStatus(answer.path("status").asInt())
                        : aResponse().withStatus(200).withHeader("Content-Type", mediaType).withBody(answer.toString())));
    }

    private static ResponseDefinitionBuilder withOptionalBody(final ResponseDefinitionBuilder response, final String body) {
        return body == null ? response : response.withHeader("Content-Type", "application/json").withBody(body);
    }

    /**
     * One scenario.json (the gateway's format, unchanged).
     *
     * @param cppName     the {@code CPPNAME}; defaults to {@code public.listing.hearing-confirmed}
     * @param event       the message body, as Listing publishes it
     * @param progression case id → {@code {"ouCode", "caseUrn"}} or {@code {"status": N, "body"?}}; unlisted ids answer 404
     * @param referenceData courtroom id → the {@code ouCourtRoomCodes} response or {@code {"status": N}}; unlisted ids answer 404
     * @param apim        here: the gateway's reply to every confirmation ({@code status}, optional {@code delayMs} and {@code body}); default 200
     */
    private record Scenario(String description, String cppName, JsonNode event, Map<String, JsonNode> progression,
                            Map<String, JsonNode> referenceData, ApimReply apim, Expected expected) {
        Scenario {
            cppName = cppName == null ? HEARING_CONFIRMED : cppName;
            progression = progression == null ? Map.of() : progression;
            referenceData = referenceData == null ? Map.of() : referenceData;
            apim = apim == null ? new ApimReply(200, 0, null) : apim;
        }
    }

    private record ApimReply(int status, Integer delayMs, String body) {
        ApimReply {
            delayMs = delayMs == null ? 0 : delayMs;
        }
    }

    /**
     * The exact confirmations the gateway must receive, in any order (an empty list means none); feature 008: the state
     * each listed case's hearing confirmation row must end in.
     */
    private record Expected(List<JsonNode> callbacks, List<String> logMustNotContain, Map<String, Confirmation> confirmations) {
        Expected {
            callbacks = callbacks == null ? List.of() : callbacks;
            logMustNotContain = logMustNotContain == null ? List.of() : logMustNotContain;
            confirmations = confirmations == null ? Map.of() : confirmations;
        }
    }

    /** Feature 008: a row's final status, failure kind and code (null when none). */
    private record Confirmation(String status, String failureKind, String lastError) {
    }
}
