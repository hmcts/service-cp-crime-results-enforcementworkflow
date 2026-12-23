package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Startup refuses missing or placeholder system user ids, and states where the pod is pointed (hosts only). */
@ExtendWith(OutputCaptureExtension.class)
class StartupPropertiesValidatorTest {

    private static final String RESULTS_USER = "5f1a6c2e-0000-4000-8000-00000000aa01";
    private static final String REFDATA_USER = "5f1a6c2e-0000-4000-8000-00000000aa02";

    private final ResultsProperties results = new ResultsProperties();
    private final ClientProperties clients = new ClientProperties();

    private static final String PROGRESSION_USER = "5f1a6c2e-0000-4000-8000-00000000aa03";

    /** The umbrella enforcement feature flag (feature 008, FR-028); on unless a test turns it off. */
    private boolean enforcementOn = true;

    private StartupPropertiesValidator validator(final String resultsUser, final String refdataUser) {
        return validator(resultsUser, refdataUser, false, true, "tcp://artemis-artemis-activemq:61616", "public.event");
    }

    private StartupPropertiesValidator validator(final String resultsUser, final String refdataUser, final boolean listenersOn,
                                                 final boolean dockerProfile, final String brokerUrl, final String topic) {
        results.getResults().setCjscppuid(resultsUser);
        results.getResults().setBaseUrl("http://ste01-internal.ingress01.ste.nl.example/path?token=secret");
        clients.getReferenceData().setCjscppuid(refdataUser);
        clients.getEnforcementGateway().setBaseUrl("http://resultsenforcementgateway-service:8082");
        clients.getProgression().setBaseUrl("http://ste01-internal.ingress01.ste.nl.example");
        final MockEnvironment environment = new MockEnvironment();
        if (dockerProfile) {
            environment.setActiveProfiles("docker");
        }
        return new StartupPropertiesValidator(results, clients, environment, new EnforcementFlag(enforcementOn), listenersOn,
                topic, brokerUrl,
                "jdbc:postgresql://psf-ste-ccm01-results.postgres.example:5432/enforcementworkflowdb");
    }

    // ---- Feature 007: the hearing confirmed intake (research R3), as the gateway checked its listener. It runs with the
    // workflow's JMS listeners (docker profile and spring.jms.listener.auto-startup / ARTEMIS_LISTENER_ENABLED) ----

    @Test
    void listeners_off_should_not_need_the_progression_user_and_should_say_stopped(final CapturedOutput output) {
        assertThatCode(() -> validator(RESULTS_USER, REFDATA_USER).afterPropertiesSet()).doesNotThrowAnyException();
        assertThat(output).contains("hearingConfirmedIntake=stopped");
    }

    @Test
    void listeners_on_without_the_progression_user_should_not_start() {
        clients.getProgression().setCjscppuid("");
        assertThatThrownBy(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", "public.event").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PROGRESSION_CJSCPPUID");
    }

    @Test
    void listeners_on_with_the_placeholder_progression_user_should_not_start() {
        clients.getProgression().setCjscppuid("00000000-0000-0000-0000-000000000000");
        assertThatThrownBy(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", "public.event").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PROGRESSION_CJSCPPUID");
    }

    @Test
    void listeners_on_without_a_broker_url_should_not_start() {
        clients.getProgression().setCjscppuid(PROGRESSION_USER);
        assertThatThrownBy(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "", "public.event").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("spring.artemis.broker-url");
    }

    @Test
    void listeners_on_without_a_public_event_topic_should_not_start() {
        clients.getProgression().setCjscppuid(PROGRESSION_USER);
        assertThatThrownBy(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", " ").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("cp.messaging.public-event-topic");
    }

    @Test
    void listeners_on_with_the_intake_settings_should_start_and_say_running(final CapturedOutput output) {
        clients.getProgression().setCjscppuid(PROGRESSION_USER);
        assertThatCode(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", "public.event").afterPropertiesSet())
                .doesNotThrowAnyException();
        assertThat(output).contains("hearingConfirmedIntake=running").contains("progressionHost=ste01-internal.ingress01.ste.nl.example")
                .doesNotContain(PROGRESSION_USER);
    }

    // ---- Feature 008 (FR-028): the umbrella enforcement feature flag joins the intake's start conditions ----

    @Test
    void enforcement_off_should_stop_the_intake_without_needing_the_progression_user(final CapturedOutput output) {
        enforcementOn = false;
        clients.getProgression().setCjscppuid("");
        assertThatCode(() -> validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", "public.event").afterPropertiesSet())
                .doesNotThrowAnyException();
        assertThat(output).contains("enforcement=off").contains("hearingConfirmedIntake=stopped");
    }

    @Test
    void enforcement_on_should_be_stated(final CapturedOutput output) {
        clients.getProgression().setCjscppuid(PROGRESSION_USER);
        validator(RESULTS_USER, REFDATA_USER, true, true, "tcp://artemis:61616", "public.event").afterPropertiesSet();
        assertThat(output).contains("enforcement=on").contains("hearingConfirmedIntake=running");
    }

    // without the docker profile the intake listener is not loaded, so nothing is checked and it says off
    @Test
    void listeners_on_without_the_docker_profile_should_say_stopped(final CapturedOutput output) {
        clients.getProgression().setCjscppuid("");
        assertThatCode(() -> validator(RESULTS_USER, REFDATA_USER, true, false, "tcp://artemis:61616", "public.event").afterPropertiesSet())
                .doesNotThrowAnyException();
        assertThat(output).contains("hearingConfirmedIntake=stopped");
    }

    @Test
    void real_system_user_ids_should_start() {
        assertThatCode(() -> validator(RESULTS_USER, REFDATA_USER).afterPropertiesSet()).doesNotThrowAnyException();
    }

    @Test
    void missing_results_id_should_not_start() {
        assertThatThrownBy(() -> validator("", REFDATA_USER).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("RESULTS_CJSCPPUID");
    }

    @Test
    void placeholder_reference_data_id_should_not_start() {
        assertThatThrownBy(() -> validator(RESULTS_USER, "00000000-0000-0000-0000-000000000000").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("REFERENCEDATA_CJSCPPUID")
                .hasMessageContaining("placeholder");
    }

    @Test
    void malformed_id_should_not_start_and_should_not_be_echoed() {
        assertThatThrownBy(() -> validator("not-a-uuid", REFDATA_USER).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("RESULTS_CJSCPPUID")
                .hasMessageNotContaining("not-a-uuid");
    }

    @Test
    void startup_line_should_carry_hosts_only(final CapturedOutput output) {
        validator(RESULTS_USER, REFDATA_USER).afterPropertiesSet();

        assertThat(output).contains("Effective configuration.")
                .contains("resultsHost=ste01-internal.ingress01.ste.nl.example")
                .contains("enforcementGatewayHost=resultsenforcementgateway-service")
                .contains("brokerHost=artemis-artemis-activemq")
                .contains("databaseHost=psf-ste-ccm01-results.postgres.example")
                .contains("resultsCacheEnabled=false")
                .doesNotContain("token=secret")
                .doesNotContain(RESULTS_USER).doesNotContain(REFDATA_USER);
    }

    @Test
    void unreadable_url_should_show_as_unknown_host() {
        assertThat(StartupPropertiesValidator.hostOf("")).isEqualTo("?");
        assertThat(StartupPropertiesValidator.hostOf("not a url")).isEqualTo("?");
    }

    // a datasource URL without the jdbc: prefix still shows its host only
    @Test
    void startup_line_should_show_the_database_host_without_a_jdbc_prefix(final CapturedOutput output) {
        results.getResults().setCjscppuid(RESULTS_USER);
        clients.getReferenceData().setCjscppuid(REFDATA_USER);
        new StartupPropertiesValidator(results, clients, new MockEnvironment(), new EnforcementFlag(true), false, "public.event",
                "tcp://artemis:61616",
                "postgresql://db.example:5432/enforcementworkflowdb").afterPropertiesSet();

        assertThat(output).contains("databaseHost=db.example").contains("hearingConfirmedIntake=stopped");
    }
}
