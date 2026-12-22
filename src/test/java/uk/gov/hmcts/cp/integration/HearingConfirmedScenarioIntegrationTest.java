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
import uk.gov.hmcts.cp.support.GatewayContract;
import uk.gov.hmcts.cp.support.HearingConfirmedScenarios;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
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
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(5)
                .willReturn(withOptionalBody(aResponse().withStatus(scenario.apim().status()).withFixedDelay(scenario.apim().delayMs()),
                        scenario.apim().body())));

        publishPublicEvent(scenario.cppName(), scenario.event().toString());
        awaitHearingConfirmedProcessed();

        final List<LoggedRequest> callbacks = confirmedHearingCallbacks();
        assertThat(callbacks).as("confirmedHearing callbacks").hasSize(scenario.expected().callbacks().size());
        for (int i = 0; i < callbacks.size(); i++) {
            final String body = callbacks.get(i).getBodyAsString();
            final String expected = scenario.expected().callbacks().get(i).toString();
            assertThat(equalToJson(expected).match(body).isExactMatch()).as("callback %d: %s", i, body).isTrue();
            assertThat(GatewayContract.confirmedHearingViolations(body)).as("ConfirmedHearing contract violations").isEmpty();
        }
        scenario.expected().logMustNotContain().forEach(text -> assertThat(output.getAll()).as("log").doesNotContain(text));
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

    /** The exact confirmations the gateway must receive, in order (an empty list means none). */
    private record Expected(List<JsonNode> callbacks, List<String> logMustNotContain) {
        Expected {
            callbacks = callbacks == null ? List.of() : callbacks;
            logMustNotContain = logMustNotContain == null ? List.of() : logMustNotContain;
        }
    }
}
