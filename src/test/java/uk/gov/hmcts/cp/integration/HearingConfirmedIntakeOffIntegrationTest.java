package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.jms.TextMessage;
import org.apache.activemq.artemis.api.core.SimpleString;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.listener.DefaultMessageListenerContainer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 007 (spec FR-015): a passive deployment, the workflow's JMS listeners switched off
 * ({@code ARTEMIS_LISTENER_ENABLED=false}, i.e. {@code spring.jms.listener.auto-startup=false}). Ported from the
 * enforcement gateway's {@code PassiveDeploymentIntegrationTest}: the intake container does not run, no subscription with
 * the shared name exists on {@code public.event}, and an Enforcement-shaped hearing-confirmed event causes no Progression,
 * Reference Data or gateway call. (The umbrella enforcement feature flag is planned with feature 008.)
 *
 * <p>Own context and own embedded broker (a different server id), separate from {@link EmbeddedBrokerIntegrationTestBase}.
 */
@ActiveProfiles({"docker", "paymentterms-test"})
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
    "spring.artemis.mode=embedded",
    "spring.artemis.embedded.server-id=7",
    "spring.artemis.embedded.persistent=false",
    "spring.artemis.embedded.topics=public.event",
    "spring.jms.listener.auto-startup=false"
})
@Import(ResultNotificationTestFakesConfig.class)
class HearingConfirmedIntakeOffIntegrationTest extends IntegrationTestBase {

    private static final WireMockServer STUBS = new WireMockServer(wireMockConfig().dynamicPort());
    private static final String PUBLIC_EVENT = "public.event";
    // ids generated per run, so none is held in source
    private static final String CONFIRMED_EVENT = """
            {"confirmedHearing":{"courtCentre":{"code":"B01LY00","roomId":"%s"},\
            "hearingDays":[{"sittingDay":"2026-07-15T09:30:00.000Z"}],\
            "prosecutionCases":[{"id":"%s"}]}}""".formatted(UUID.randomUUID(), UUID.randomUUID());

    static {
        STUBS.start();
    }

    @Autowired
    private JmsListenerEndpointRegistry listenerRegistry;

    @Autowired
    private EmbeddedActiveMQ broker;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Value("${cp.hearing-confirmed.client-id}")
    private String intakeClientId;

    @Value("${cp.hearing-confirmed.subscription-name}")
    private String intakeSubscriptionName;

    @DynamicPropertySource
    static void stubProperties(final DynamicPropertyRegistry registry) {
        registry.add("cp.reference-data.base-url", STUBS::baseUrl);
        registry.add("cp.enforcement-gateway.base-url", STUBS::baseUrl);
        registry.add("cp.progression.base-url", STUBS::baseUrl);
        registry.add("cp.results.base-url", STUBS::baseUrl);
    }

    @AfterAll
    static void stopStubs() {
        STUBS.stop();
    }

    @Test
    void theIntakeShouldNotRunNorSubscribe(final CapturedOutput output) {
        assertThat(listenerRegistry.getListenerContainers())
                .filteredOn(container -> intakeClientId.equals(((DefaultMessageListenerContainer) container).getClientId()))
                .singleElement().satisfies(container -> assertThat(container.isRunning()).isFalse());
        assertThat(subscriptionsOnPublicEvent()).noneSatisfy(name -> assertThat(name.toString()).contains(intakeSubscriptionName));
        assertThat(output.getAll()).contains("hearingConfirmedIntake=stopped");
    }

    @Test
    void aHearingConfirmedEventShouldCauseNoCalls() {
        jmsTemplate.send(PUBLIC_EVENT, session -> {
            final TextMessage message = session.createTextMessage(CONFIRMED_EVENT);
            message.setStringProperty("CPPNAME", "public.listing.hearing-confirmed");
            return message;
        });

        // nothing should happen for a while: no Progression lookup, no Reference Data lookup, no gateway call
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
                .until(() -> STUBS.getAllServeEvents().isEmpty());
        assertThat(subscriptionsOnPublicEvent()).noneSatisfy(name -> assertThat(name.toString()).contains(intakeSubscriptionName));
    }

    private List<SimpleString> subscriptionsOnPublicEvent() {
        try {
            return broker.getActiveMQServer().bindingQuery(SimpleString.of(PUBLIC_EVENT)).getQueueNames();
        } catch (Exception e) {
            throw new IllegalStateException("could not query the embedded broker", e);
        }
    }
}
