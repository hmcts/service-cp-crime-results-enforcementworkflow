package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import jakarta.jms.Topic;
import org.apache.activemq.artemis.api.core.SimpleString;
import org.apache.activemq.artemis.core.server.Queue;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jms.ConnectionFactoryUnwrapper;
import org.springframework.context.annotation.Import;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 008 (FR-028, ADR-007): enforcement switched <b>off after it was on</b>. In a real environment the durable
 * subscriptions the service created while the flag was on stay on the broker (they are broker state, not the
 * service's). This test creates them first, as an earlier run with the flag on would have, then starts the service
 * with the flag off: no listener connects to them, so an event published now stays in its subscription, unconsumed,
 * and nothing is called; it is delivered once the flag is turned on again. The broker does not stop queueing for an
 * existing subscription: removing it for good is a broker operation (ADR-007, quickstart).
 *
 * <p>Own context and own embedded broker (a different server id).
 */
@ActiveProfiles({"docker", "paymentterms-test"})
@TestPropertySource(properties = {
    "spring.artemis.mode=embedded",
    "spring.artemis.embedded.server-id=9",
    "spring.artemis.embedded.persistent=false",
    "spring.artemis.embedded.topics=public.event",
    "spring.jms.listener.auto-startup=true",
    "cp.enforcement.enabled=false",
    "cp.progression.cjscppuid="
})
@Import(ResultNotificationTestFakesConfig.class)
class EnforcementSwitchedOffAfterOnIntegrationTest extends IntegrationTestBase {

    private static final WireMockServer STUBS = new WireMockServer(wireMockConfig().dynamicPort());
    private static final String PUBLIC_EVENT = "public.event";

    static {
        STUBS.start();
    }

    @Autowired
    private EmbeddedActiveMQ broker;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Autowired
    private JmsListenerEndpointRegistry listenerRegistry;

    @Value("${spring.jms.client-id}")
    private String clientId;

    @Value("${cp.messaging.subscription-name}")
    private String subscriptionName;

    @Value("${cp.messaging.selector}")
    private String selector;

    @Value("${cp.hearing-confirmed.client-id}")
    private String intakeClientId;

    @Value("${cp.hearing-confirmed.subscription-name}")
    private String intakeSubscriptionName;

    @Value("${cp.hearing-confirmed.selector}")
    private String intakeSelector;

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
    void eventsForSubscriptionsLeftFromWhenEnforcementWasOnShouldStayUnconsumed() throws Exception {
        // as the service left them when the flag was on: both durable subscriptions exist on the broker
        createDurableSubscription(clientId, subscriptionName, selector);
        createDurableSubscription(intakeClientId, intakeSubscriptionName, intakeSelector);

        publish("public.listing.hearing-confirmed", "{\"confirmedHearing\":{\"id\":\"" + UUID.randomUUID() + "\","
                + "\"courtCentre\":{\"code\":\"B01LY00\"},\"hearingDays\":[{\"sittingDay\":\"2026-07-15T09:30:00.000Z\"}],"
                + "\"prosecutionCases\":[{\"id\":\"" + UUID.randomUUID() + "\"}]}}");
        publish("public.systemdocgenerator.events.document-available", "{\"sourceCorrelationId\":\"" + UUID.randomUUID()
                + "\",\"originatingSource\":\"service-cp-crime-results-enforcementworkflow\"}");

        // the flag is off: no listener runs, nothing takes the events from their subscriptions and nothing is called
        await().pollDelay(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).until(() -> true);
        assertThat(broker.getActiveMQServer().bindingQuery(SimpleString.of(PUBLIC_EVENT)).getQueueNames()).as("subscriptions")
                .extracting(Object::toString)
                .contains(queueName(intakeClientId, intakeSubscriptionName), queueName(clientId, subscriptionName));
        assertThat(messagesWaitingFor(intakeClientId, intakeSubscriptionName)).as("hearing confirmed waiting").isEqualTo(1);
        assertThat(messagesWaitingFor(clientId, subscriptionName)).as("doc generator event waiting").isEqualTo(1);
        assertThat(STUBS.getAllServeEvents()).as("calls").isEmpty();
        assertThat(listenerRegistry.getListenerContainers()).allSatisfy(container -> assertThat(container.isRunning()).isFalse());
    }

    /** A durable subscription as a listener with this client id and name creates it; closed again at once. */
    private void createDurableSubscription(final String id, final String name, final String messageSelector) throws JMSException {
        final ConnectionFactory plain = ConnectionFactoryUnwrapper.unwrapCaching(connectionFactory);
        try (Connection connection = plain.createConnection()) {
            connection.setClientID(id);
            final Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            final Topic topic = session.createTopic(PUBLIC_EVENT);
            session.createDurableSubscriber(topic, name, messageSelector, false).close();
        }
    }

    private void publish(final String cppName, final String body) {
        jmsTemplate.send(PUBLIC_EVENT, session -> {
            final TextMessage message = session.createTextMessage(body);
            message.setStringProperty("CPPNAME", cppName);
            return message;
        });
    }

    private long messagesWaitingFor(final String id, final String name) {
        final Queue queue = broker.getActiveMQServer().locateQueue(SimpleString.of(queueName(id, name)));
        return queue == null ? -1 : queue.getMessageCount();
    }

    /** Artemis names a durable subscription's queue {@code <client id>.<subscription name>}, dots inside each escaped. */
    private static String queueName(final String id, final String name) {
        return id.replace(".", "\\.") + "." + name.replace(".", "\\.");
    }
}
