package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.jms.ConnectionFactoryUnwrapper;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.listener.DefaultMessageListenerContainer;
import org.springframework.jms.listener.MessageListenerContainer;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.InvalidClientIDException;
import jakarta.jms.JMSException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Feature 007: the hearing confirmed intake end to end: a Listing public event on {@code public.event} → the shared
 * durable, selector-filtered subscription → the Progression lookup (WireMock) → the gateway's
 * {@code POST /confirmedHearing} (WireMock). Ported from the enforcement gateway's {@code JmsListenersIntegrationTest}
 * with its expectations, except the success log line, which names the gateway instead of APIM (research R9), and the
 * container count, which includes the workflow's own public event listener.
 */
@ExtendWith(OutputCaptureExtension.class)
class HearingConfirmedListenerIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String CASE_ID = "5b1f6c1e-1111-4a2b-9c3d-000000000001";
    private static final String REFERENCEDATA_PATH = "/referencedata-query-api/query/api/rest/referencedata";
    // feature 008: a hearing id of its own per test (one hearing confirmation row per case and hearing)
    private final String confirmedEvent = """
            {"confirmedHearing":{"id":"%s","courtCentre":{"code":"B01LY00"},"hearingDays":[{"sittingDay":"2026-07-15T09:30:00.000Z"}],\
            "prosecutionCases":[{"id":"%s"}]},"sendNotificationToParties":true}""".formatted(java.util.UUID.randomUUID(), CASE_ID);
    private static final String EXPECTED_CALLBACK = """
            {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY00","dateOfHearing":"2026-07-15","timeOfHearing":"10:30"}""";

    @Autowired
    private JmsListenerEndpointRegistry listenerRegistry;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Value("${cp.messaging.public-event-topic}")
    private String publicEventTopic;

    @Test
    void everyListenerShouldBeConnectedToTheBroker() {
        final Collection<MessageListenerContainer> containers = listenerRegistry.getListenerContainers();

        // the workflow's public event listener and the hearing confirmed intake
        assertThat(containers).hasSize(2);
        await().atMost(PROCESSING_TIMEOUT).untilAsserted(() -> assertThat(containers).allSatisfy(container ->
                assertThat(((DefaultMessageListenerContainer) container).isRegisteredWithDestination()).isTrue()));
    }

    // the intake connects with its own client id and durable subscription (research R2), not the workflow's other one
    @Test
    void theIntakeShouldUseItsOwnSubscriberIdentity(
            @Value("${cp.hearing-confirmed.client-id}") final String clientId,
            @Value("${cp.hearing-confirmed.subscription-name}") final String subscriptionName) {
        assertThat(clientId).isEqualTo("service-cp-crime-results-enforcementworkflow.hearing-confirmed");
        assertThat(subscriptionName).isEqualTo("service-cp-crime-results-enforcementworkflow.hearing-confirmed");
        assertThat(listenerRegistry.getListenerContainers()).anySatisfy(container -> {
            final DefaultMessageListenerContainer listener = (DefaultMessageListenerContainer) container;
            assertThat(listener.getClientId()).isEqualTo(clientId);
            assertThat(listener.getSubscriptionName()).isEqualTo(subscriptionName);
            assertThat(listener.isSubscriptionDurable()).isTrue();
        });
    }

    @Test
    void hearingConfirmedForAnEnforcementCaseShouldSendOneCallback(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(equalToJson(EXPECTED_CALLBACK).match(callback.getBodyAsString()).isExactMatch()).isTrue());
        // what QA looks for: the event arrived, and the gateway accepted the confirmation; never the event's data
        assertThat(output.getAll())
                .contains("Hearing confirmed event received: name=" + HEARING_CONFIRMED)
                .contains("Enforcement gateway confirmedHearing accepted for caseUrn 12GD3456789 (HTTP 200)")
                .doesNotContain("\"sittingDay\"", "B01LY00\"");
    }

    @Test
    void hearingListedShouldNotBeConsumedByTheAllocationListener() {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        publishPublicEvent("public.listing.hearing-listed", confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).isEmpty();
    }

    // Progression and Reference Data are called with their own configured system users (CJSCPPUID), never another header
    @Test
    void lookupsShouldCarryTheirConfiguredSystemUsers(
            @Value("${cp.progression.cjscppuid}") final String progressionUser,
            @Value("${cp.reference-data.cjscppuid}") final String refdataUser) {
        final String roomId = "5b1f6c1e-2222-4a2b-9c3d-000000000002";
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(get(urlPathEqualTo(REFERENCEDATA_PATH + "/police-opt-courtroom-mappings"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"ouCourtRoomCodes\":[\"B01LY01\"]}")));
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent.replace("{\"code\":\"B01LY00\"}", "{\"code\":\"B01LY00\",\"roomId\":\"" + roomId + "\"}"));
        awaitHearingConfirmedProcessed();

        assertThat(progressionUser).isNotEqualTo(refdataUser);
        assertThat(STUBS.findAll(getRequestedFor(urlEqualTo(PROGRESSION_CASES_PATH + CASE_ID))))
                .singleElement().satisfies(request -> assertThat(request.getHeader("CJSCPPUID")).isEqualTo(progressionUser));
        assertThat(STUBS.findAll(getRequestedFor(urlPathEqualTo(REFERENCEDATA_PATH + "/police-opt-courtroom-mappings"))
                        .withQueryParam("courtRoomUuid", equalTo(roomId))))
                .singleElement().satisfies(request -> assertThat(request.getHeader("CJSCPPUID")).isEqualTo(refdataUser));
        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(callback.getBodyAsString()).contains("\"courtHearingLocation\":\"B01LY01\""));
    }

    // ---- Feature 007 US2 (T018): failure behaviour; feature 008 changed it (FR-019, research R8, R16) ----

    // an unreadable event is still logged once (class name only) and acknowledged: a redelivery would log it again
    @Test
    void malformedMessageShouldNotStopTheNextEvent(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        publishPublicEvent(HEARING_CONFIRMED, "{\"confirmedHearing\": not-json");
        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll()).contains("Unreadable " + HEARING_CONFIRMED + " event acknowledged");
        assertThat(output.getAll().split("Unreadable " + HEARING_CONFIRMED + " event acknowledged", -1)).hasSize(2);
    }

    // a non-text message is logged and dropped, not rolled back and redelivered (constitution V)
    @Test
    void nonTextMessageShouldBeLoggedOnceAndNotStopTheNextEvent(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        jmsTemplate.send(publicEventTopic, session -> {
            final jakarta.jms.BytesMessage message = session.createBytesMessage();
            message.writeBytes(confirmedEvent.getBytes(StandardCharsets.UTF_8));
            message.setStringProperty("CPPNAME", HEARING_CONFIRMED);
            return message;
        });
        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll().split("Unreadable " + HEARING_CONFIRMED + " event acknowledged", -1)).hasSize(2);
        assertThat(output.getAll()).contains("MessageFormatException");
    }

    // a confirmation the gateway answers 502 (outcome unknown: Libra may have it) is logged and not retried: since
    // feature 008 it is parked at once (O-1)
    @Test
    void gatewayFailureShouldBeLoggedAndParkedNotRetried(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(1)
                .withRequestBody(equalToJson(EXPECTED_CALLBACK))
                .willReturn(aResponse().withStatus(502).withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":\"LIBRA_CALL_FAILED\"}")));

        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing failed for caseUrn 12GD3456789 with HTTP 502")
                .contains("kind=OUTCOME_UNKNOWN code=GATEWAY_OUTCOME_UNKNOWN_HTTP_502")
                .doesNotContain("LIBRA_CALL_FAILED");
    }

    // the new hop (feature 007): the gateway does not answer within the workflow's read timeout (1s in these tests). The
    // failure is logged with the class name only and not retried (feature 008: outcome unknown, parked at once), and the
    // next event is still handled
    @Test
    void gatewayTimeoutShouldBeLoggedNotRetriedAndNotStopTheNextEvent(final CapturedOutput output) {
        final String otherCaseId = "5b1f6c1e-1111-4a2b-9c3d-000000000003";
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        stubProgressionCase(otherCaseId, ENFORCEMENT_OU_CODE, "12GD0000003");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(1)
                .withRequestBody(equalToJson(EXPECTED_CALLBACK))
                .willReturn(aResponse().withStatus(200).withFixedDelay(3000)));
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(5).willReturn(aResponse().withStatus(200)));

        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent.replace(CASE_ID, otherCaseId));
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(2);
        assertThat(confirmedHearingCallbacks()).filteredOn(callback -> callback.getBodyAsString().contains("12GD3456789")).hasSize(1);
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing gave no response for caseUrn 12GD3456789: "
                        + "ResourceAccessException (outcome unknown)")
                .contains("Enforcement gateway confirmedHearing accepted for caseUrn 12GD0000003 (HTTP 200)");
    }

    // edge case (feature 007 defect fix): a null entry in the event's case list is skipped; the case after it is confirmed
    @Test
    void aNullCaseEntryShouldNotStopTheNextCase() {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent.replace("\"prosecutionCases\":[", "\"prosecutionCases\":[null,"));
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(equalToJson(EXPECTED_CALLBACK).match(callback.getBodyAsString()).isExactMatch()).isTrue());
    }

    // edge case: a null or non-object payload fails for that message only; it is logged once and the next event is handled
    @Test
    void aNullPayloadShouldBeLoggedAndNotStopTheNextEvent(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        publishPublicEvent(HEARING_CONFIRMED, "{\"confirmedHearing\":null}");
        publishPublicEvent(HEARING_CONFIRMED, "{\"confirmedHearing\":\"text\"}");
        publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll().split("Unreadable " + HEARING_CONFIRMED + " event acknowledged", -1)).hasSize(3);
    }

    // ---- US4 (T029): switch-over loses nothing and the broker allows one consumer (research R2, SC-003) ----

    @Autowired
    private ConnectionFactory connectionFactory;

    private DefaultMessageListenerContainer intakeContainer() {
        return listenerRegistry.getListenerContainers().stream()
                .map(DefaultMessageListenerContainer.class::cast)
                .filter(container -> "service-cp-crime-results-enforcementworkflow.hearing-confirmed".equals(container.getClientId()))
                .findFirst().orElseThrow();
    }

    // events published while the intake is stopped (for example during a restart) wait in its durable subscription and
    // are handled exactly once when it starts again
    @Test
    void anEventPublishedWhileTheIntakeIsStoppedShouldBeHandledOnceWhenItStarts() {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));
        final DefaultMessageListenerContainer intake = intakeContainer();
        intake.stop();
        try {
            await().atMost(PROCESSING_TIMEOUT).until(() -> !intake.isRunning() && intake.getActiveConsumerCount() == 0);
            publishPublicEvent(HEARING_CONFIRMED, confirmedEvent);
            await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(4)).until(() -> confirmedHearingCallbacks().isEmpty());
        } finally {
            intake.start();
        }
        awaitHearingConfirmedProcessed();

        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(equalToJson(EXPECTED_CALLBACK).match(callback.getBodyAsString()).isExactMatch()).isTrue());
    }

    // while the intake is connected, a second subscriber with the same client id (for example a second replica) is
    // refused by the broker, so it consumes nothing and nothing is sent twice
    @Test
    void aSecondConnectionWithTheSharedClientIdShouldBeRefused() throws JMSException {
        await().atMost(PROCESSING_TIMEOUT).until(() -> intakeContainer().isRegisteredWithDestination());
        final ConnectionFactory plain = ConnectionFactoryUnwrapper.unwrapCaching(connectionFactory);
        try (Connection second = plain.createConnection()) {
            assertThatThrownBy(() -> {
                second.setClientID("service-cp-crime-results-enforcementworkflow.hearing-confirmed");
                second.start();
            }).isInstanceOf(InvalidClientIDException.class);
        }
    }
}
