package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tech Lead review (2026-12-23): {@link EnforcementEnabledCondition}, which decides whether the GOV.UK Notify reply
 * processor is created, agrees with {@link EnforcementFlag} for every way of writing the flag. Before, the processor's
 * condition matched only the text {@code true}, so {@code ENFORCEMENT_ENABLED=1} ran enforcement without reading the
 * Notify replies.
 */
class EnforcementEnabledConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Probe.class)
            .withBean(EnforcementFlag.class);

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", "True", "1", "yes", "on", "ON"})
    void a_value_the_flag_reads_as_on_should_create_the_bean(final String value) {
        runner.withPropertyValues(EnforcementFlag.PROPERTY + "=" + value).run(context -> {
            assertThat(context.getBean(EnforcementFlag.class).isEnabled()).isTrue();
            assertThat(context).hasSingleBean(ProbeBean.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "FALSE", "0", "no", "off"})
    void a_value_the_flag_reads_as_off_should_not_create_the_bean(final String value) {
        runner.withPropertyValues(EnforcementFlag.PROPERTY + "=" + value).run(context -> {
            assertThat(context.getBean(EnforcementFlag.class).isEnabled()).isFalse();
            assertThat(context).doesNotHaveBean(ProbeBean.class);
        });
    }

    @Test
    void no_value_should_mean_off() {
        runner.run(context -> {
            assertThat(context.getBean(EnforcementFlag.class).isEnabled()).isFalse();
            assertThat(context).doesNotHaveBean(ProbeBean.class);
        });
    }

    @Test
    void a_value_that_is_not_a_boolean_should_fail_startup() {
        runner.withPropertyValues(EnforcementFlag.PROPERTY + "=maybe").run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    static class Probe {
        @Bean
        @Conditional(EnforcementEnabledCondition.class)
        ProbeBean probeBean() {
            return new ProbeBean();
        }
    }

    static class ProbeBean {
    }
}
