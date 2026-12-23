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
 * The default listener container factory, used by {@link PublicEventLoggingListener} (results and document generator
 * events on the service's own durable subscription). It is Spring Boot's own factory, configured the same way (this
 * bean takes the name Boot would give it, so Boot does not create its own), with one difference: it starts only while
 * the umbrella enforcement feature flag is on as well as {@code spring.jms.listener.auto-startup}
 * ({@code ARTEMIS_LISTENER_ENABLED}). Feature 008, FR-028.
 */
@Configuration
@Profile("docker")
public class PublicEventJmsConfig {

    /** The bean name Spring Boot's {@code JmsAnnotationDrivenConfiguration} backs off for. */
    public static final String CONTAINER_FACTORY = "jmsListenerContainerFactory";

    @Bean(name = CONTAINER_FACTORY)
    public DefaultJmsListenerContainerFactory jmsListenerContainerFactory(
            final DefaultJmsListenerContainerFactoryConfigurer configurer,
            final ConnectionFactory connectionFactory,
            final EnforcementFlag enforcement,
            @Value("${spring.jms.listener.auto-startup:true}") final boolean listenerAutoStartup) {
        final DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
        configurer.configure(factory, ConnectionFactoryUnwrapper.unwrapCaching(connectionFactory));
        factory.setAutoStartup(listenerAutoStartup && enforcement.isEnabled());
        return factory;
    }
}
