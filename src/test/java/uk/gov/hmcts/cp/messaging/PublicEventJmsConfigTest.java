package uk.gov.hmcts.cp.messaging;

import jakarta.jms.ConnectionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jms.autoconfigure.DefaultJmsListenerContainerFactoryConfigurer;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import org.springframework.jms.config.SimpleJmsListenerEndpoint;
import org.springframework.jms.listener.DefaultMessageListenerContainer;
import uk.gov.hmcts.cp.config.EnforcementFlag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Feature 008 (FR-028): the default listener container factory (results and document generator events) is Spring
 * Boot's, configured by Boot's configurer, and starts only while enforcement is on as well as
 * {@code spring.jms.listener.auto-startup}.
 */
class PublicEventJmsConfigTest {

    private static DefaultMessageListenerContainer container(final boolean bootAutoStartup, final boolean enforcementOn) {
        final DefaultJmsListenerContainerFactoryConfigurer configurer = mock(DefaultJmsListenerContainerFactoryConfigurer.class);
        doAnswer(invocation -> {
            ((DefaultJmsListenerContainerFactory) invocation.getArgument(0)).setAutoStartup(bootAutoStartup);
            return null;
        }).when(configurer).configure(any(), any());
        final DefaultJmsListenerContainerFactory factory = new PublicEventJmsConfig()
                .jmsListenerContainerFactory(configurer, mock(ConnectionFactory.class), new EnforcementFlag(enforcementOn),
                        bootAutoStartup);
        verify(configurer).configure(any(), any());
        final SimpleJmsListenerEndpoint endpoint = new SimpleJmsListenerEndpoint();
        endpoint.setId("public-event");
        endpoint.setDestination("public.event");
        endpoint.setMessageListener(message -> { });
        return factory.createListenerContainer(endpoint);
    }

    @Test
    void the_listener_should_start_with_enforcement_and_the_listeners_on() {
        assertThat(container(true, true).isAutoStartup()).isTrue();
    }

    @Test
    void the_listener_should_not_start_while_enforcement_is_off() {
        assertThat(container(true, false).isAutoStartup()).isFalse();
    }

    @Test
    void the_listener_should_not_start_when_the_listeners_are_off() {
        assertThat(container(false, true).isAutoStartup()).isFalse();
    }
}
