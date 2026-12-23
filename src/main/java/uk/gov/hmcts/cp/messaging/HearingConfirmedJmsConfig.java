package uk.gov.hmcts.cp.messaging;

import jakarta.jms.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jms.ConnectionFactoryUnwrapper;
import org.springframework.boot.jms.autoconfigure.DefaultJmsListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import uk.gov.hmcts.cp.config.EnforcementFlag;

/**
 * Listener container factory for {@link HearingConfirmedEventListener}, with its own JMS client id.
 * Each listener container opens its own connection, and a broker accepts one connection per client
 * id. When a second durable listener (the connectivity logger, since removed) shared {@code spring.jms.client-id},
 * the second to start failed with "clientID ... was already set into another connection" and retried
 * forever, so the confirmedHearing flow received no events (workflow research.md open item 11, same fix
 * as the workflow's R23). The durable subscription is identified by this client id plus
 * {@code cp.hearing-confirmed.subscription-name}. It uses the plain, not the caching,
 * connection factory, as Spring Boot does for its own listener factory.
 * <p>
 * Feature 007: copied from the enforcement gateway's {@code HearingAllocationJmsConfig} (renamed for the workflow's
 * "hearing confirmed" naming). The client id comes from {@code cp.hearing-confirmed.client-id} (the intake's own,
 * research R2). As in the gateway, the container starts with Spring Boot's {@code spring.jms.listener.auto-startup}
 * ({@code ARTEMIS_LISTENER_ENABLED}; default true in the workflow), like the workflow's other listener, and, since
 * feature 008 (FR-028), only while the umbrella enforcement feature flag ({@link EnforcementFlag}) is on.
 */
@Configuration
@Profile("docker")
public class HearingConfirmedJmsConfig {

    public static final String CONTAINER_FACTORY = "hearingConfirmedListenerContainerFactory";

    @Bean(name = CONTAINER_FACTORY)
    public DefaultJmsListenerContainerFactory hearingConfirmedListenerContainerFactory(
            final DefaultJmsListenerContainerFactoryConfigurer configurer,
            final ConnectionFactory connectionFactory,
            @Value("${cp.hearing-confirmed.client-id}") final String clientId,
            final EnforcementFlag enforcement,
            @Value("${spring.jms.listener.auto-startup:true}") final boolean listenerAutoStartup) {
        final DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
        configurer.configure(factory, ConnectionFactoryUnwrapper.unwrapCaching(connectionFactory));
        factory.setClientId(clientId);
        factory.setAutoStartup(listenerAutoStartup && enforcement.isEnabled());
        return factory;
    }
}
