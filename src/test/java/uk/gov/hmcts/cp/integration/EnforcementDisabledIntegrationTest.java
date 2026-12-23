package uk.gov.hmcts.cp.integration;

import com.azure.messaging.servicebus.ServiceBusProcessorClient;
import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.jms.TextMessage;
import org.apache.activemq.artemis.api.core.SimpleString;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import uk.gov.hmcts.cp.config.PausedJobExecutor;
import uk.gov.hmcts.cp.repository.EnforcementNotificationRepository;
import uk.gov.hmcts.cp.taskmanager.domain.executor.JobExecutor;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Feature 008 (FR-028, tasks T004): the umbrella enforcement feature flag off, with everything else as deployed (the
 * {@code docker} profile, the JMS listeners switched on, a broker) and no Progression system user. Nothing enforcement
 * runs: no listener container, no subscription on {@code public.event}, no Notify reply processor, the notification
 * endpoint answers 503 {@code ENFORCEMENT_DISABLED} and stores nothing, cp-task-manager's executor is the paused one,
 * nothing is called, and the startup line says {@code enforcement=off}.
 *
 * <p>Own context and own embedded broker (a different server id), separate from {@link EmbeddedBrokerIntegrationTestBase}.
 */
@ActiveProfiles({"docker", "paymentterms-test"})
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
    "spring.artemis.mode=embedded",
    "spring.artemis.embedded.server-id=8",
    "spring.artemis.embedded.persistent=false",
    "spring.artemis.embedded.topics=public.event",
    "spring.jms.listener.auto-startup=true",
    "cp.enforcement.enabled=false",
    "cp.progression.cjscppuid=",
    "cp.notification.allowed-system-users=" + EnforcementDisabledIntegrationTest.FUNCTION_APP_USER
})
@Import(ResultNotificationTestFakesConfig.class)
class EnforcementDisabledIntegrationTest extends IntegrationTestBase {

    static final String FUNCTION_APP_USER = "5f1a6c2e-0000-4000-8000-00000000fa01";
    private static final WireMockServer STUBS = new WireMockServer(wireMockConfig().dynamicPort());
    private static final String PUBLIC_EVENT = "public.event";

    static {
        STUBS.start();
    }

    @Autowired
    private JmsListenerEndpointRegistry listenerRegistry;

    @Autowired
    private EmbeddedActiveMQ broker;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private EnforcementNotificationRepository notifications;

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
    void noListenerShouldRunNorSubscribe(final CapturedOutput output) {
        assertThat(listenerRegistry.getListenerContainers()).isNotEmpty()
                .allSatisfy(container -> assertThat(container.isRunning()).isFalse());
        assertThat(subscriptionsOnPublicEvent()).isEmpty();
        assertThat(context.getBeansOfType(ServiceBusProcessorClient.class)).isEmpty();
        assertThat(output.getAll()).contains("enforcement=off").contains("hearingConfirmedIntake=stopped");
    }

    @Test
    void theJobExecutorShouldBeThePausedOne() {
        assertThat(context.getBean(JobExecutor.class)).isInstanceOf(PausedJobExecutor.class);
    }

    @Test
    void aNotificationShouldBeAnswered503AndNotStored() throws Exception {
        final UUID hearingId = UUID.randomUUID();
        final String body = "{\"hearingId\":\"" + hearingId + "\",\"hearingDate\":\"2026-10-19\",\"isReshare\":false,"
                + "\"nows\":[{\"requestId\":\"" + UUID.randomUUID() + "\",\"masterDefendantId\":\"" + UUID.randomUUID() + "\"}]}";

        mockMvc.perform(post("/enforcement-notifications").contentType(MediaType.APPLICATION_JSON)
                        .header("CJSCPPUID", FUNCTION_APP_USER).content(body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ENFORCEMENT_DISABLED"));

        assertThat(notifications.findAll()).noneSatisfy(n -> assertThat(n.getHearingId()).isEqualTo(hearingId));
    }

    @Test
    void publicEventsShouldCauseNoCalls() {
        publish("public.listing.hearing-confirmed", """
                {"confirmedHearing":{"courtCentre":{"code":"B01LY00","roomId":"%s"},\
                "hearingDays":[{"sittingDay":"2026-07-15T09:30:00.000Z"}],\
                "prosecutionCases":[{"id":"%s"}]}}""".formatted(UUID.randomUUID(), UUID.randomUUID()));
        publish("public.systemdocgenerator.events.document-available", "{\"documentFileServiceId\":\"" + UUID.randomUUID() + "\"}");

        // nothing should happen for a while: no Progression, Reference Data, Results or gateway call
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5)).until(() -> STUBS.getAllServeEvents().isEmpty());
        assertThat(subscriptionsOnPublicEvent()).isEmpty();
    }

    private void publish(final String cppName, final String body) {
        jmsTemplate.send(PUBLIC_EVENT, session -> {
            final TextMessage message = session.createTextMessage(body);
            message.setStringProperty("CPPNAME", cppName);
            return message;
        });
    }

    private List<SimpleString> subscriptionsOnPublicEvent() {
        try {
            return broker.getActiveMQServer().bindingQuery(SimpleString.of(PUBLIC_EVENT)).getQueueNames();
        } catch (Exception e) {
            throw new IllegalStateException("could not query the embedded broker", e);
        }
    }
}
