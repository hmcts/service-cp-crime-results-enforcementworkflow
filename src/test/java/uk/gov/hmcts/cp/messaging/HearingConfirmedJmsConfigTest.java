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

/**
 * Feature 007: the intake's container factory, as the gateway's: it uses the intake's own client id, and it starts with
 * Spring Boot's {@code spring.jms.listener.auto-startup} ({@code ARTEMIS_LISTENER_ENABLED}), which the configurer
 * applies, like the workflow's other listener; since feature 008 (FR-028), only while enforcement is on.
 */
class HearingConfirmedJmsConfigTest {

    private static final String CLIENT_ID = "service-cp-crime-results-enforcementworkflow.hearing-confirmed";

    private static DefaultMessageListenerContainer container(final boolean bootAutoStartup) {
        return container(bootAutoStartup, true);
    }

    private static DefaultMessageListenerContainer container(final boolean bootAutoStartup, final boolean enforcementOn) {
        final DefaultJmsListenerContainerFactoryConfigurer configurer = mock(DefaultJmsListenerContainerFactoryConfigurer.class);
        // what Spring Boot's configurer does with spring.jms.listener.auto-startup
        doAnswer(invocation -> {
            ((DefaultJmsListenerContainerFactory) invocation.getArgument(0)).setAutoStartup(bootAutoStartup);
            return null;
        }).when(configurer).configure(any(), any());
        final DefaultJmsListenerContainerFactory factory = new HearingConfirmedJmsConfig()
                .hearingConfirmedListenerContainerFactory(configurer, mock(ConnectionFactory.class), CLIENT_ID,
                        new EnforcementFlag(enforcementOn), bootAutoStartup);
        final SimpleJmsListenerEndpoint endpoint = new SimpleJmsListenerEndpoint();
        endpoint.setId("intake");
        endpoint.setDestination("public.event");
        endpoint.setMessageListener(message -> { });
        return factory.createListenerContainer(endpoint);
    }

    @Test
    void the_intake_should_start_with_the_workflows_listeners() {
        assertThat(container(true).isAutoStartup()).isTrue();
    }

    @Test
    void the_intake_should_not_start_when_the_workflows_listeners_are_off() {
        assertThat(container(false).isAutoStartup()).isFalse();
    }

    @Test
    void the_intake_should_not_start_while_enforcement_is_off() {
        assertThat(container(true, false).isAutoStartup()).isFalse();
    }

    @Test
    void the_intake_should_use_its_own_client_id() {
        assertThat(container(true).getClientId()).isEqualTo(CLIENT_ID);
    }
}
