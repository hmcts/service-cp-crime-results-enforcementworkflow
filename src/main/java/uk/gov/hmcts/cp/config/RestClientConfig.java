package uk.gov.hmcts.cp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * One named {@link RestClient.Builder} per outbound target, each with its own connect/read timeouts, read from
 * {@link ClientProperties} and {@link ResultsProperties}.
 * The timeout budget (research.md R20, constitution Principle V) requires every hop to give up
 * before its caller. The workflow → gateway read timeout (50s) must therefore exceed the gateway's
 * own total towards APIM (5s + 40s). Reference data is a separate, shorter call.
 *
 * <p>Prototype-scoped: {@link RestClient.Builder} is mutable ({@code baseUrl(...)} mutates in place),
 * so each client needs its own instance.
 */
@Configuration
public class RestClientConfig {

    private static final String PROTOTYPE = "prototype";

    @Bean(name = "referenceDataRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder referenceDataRestClientBuilder(final ClientProperties properties) {
        final ClientProperties.ReferenceData referenceData = properties.getReferenceData();
        return builderWithTimeouts(referenceData.getConnectTimeout(), referenceData.getReadTimeout());
    }

    @Bean(name = "enforcementGatewayRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder enforcementGatewayRestClientBuilder(final ClientProperties properties) {
        final ClientProperties.EnforcementGateway gateway = properties.getEnforcementGateway();
        return builderWithTimeouts(gateway.getConnectTimeout(), gateway.getReadTimeout());
    }

    /** Results query (feature 003, research R17): stage 1 reads the share's results. */
    @Bean(name = "resultsRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder resultsRestClientBuilder(final ResultsProperties properties) {
        final ResultsProperties.Results results = properties.getResults();
        return builderWithTimeouts(results.getConnectTimeout(), results.getReadTimeout());
    }

    /**
     * Feature 005: System Doc Generator BYO-FS {@code generate-document} command (contracts/system-doc-generator-byo-fs.md).
     * HTTP/1.1, like {@link #progressionRestClientBuilder}: found in feature 008 that every call was reset
     * ({@code RST_STREAM}) over H2 against the test HTTP/2 server. Until then a failed call went unseen, because the retry
     * took the row's {@code DOC_REQUESTED} as done; the command-api is servlet-based, as Progression's is.
     */
    @Bean(name = "docGeneratorRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder docGeneratorRestClientBuilder(final ClientProperties properties) {
        final ClientProperties.DocGenerator docGenerator = properties.getDocGenerator();
        return http11BuilderWithTimeouts(docGenerator.getConnectTimeout(), docGenerator.getReadTimeout());
    }

    /**
     * Feature 005 FR-020: Case Material attachment via {@code cpp-context-progression}'s command-api. Forces
     * HTTP/1.1 (unlike {@link #builderWithTimeouts}'s default H2 negotiation) - the multipart upload call was found
     * to intermittently receive an {@code RST_STREAM} reset over H2 against a test HTTP/2 server; HTTP/1.1 is also
     * the better match for a traditional servlet-based command-api, so this is scoped to this one client only, not
     * a blanket change to every other client sharing {@link #builderWithTimeouts}.
     */
    @Bean(name = "progressionRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder progressionRestClientBuilder(final ClientProperties properties) {
        final ClientProperties.Progression progression = properties.getProgression();
        return http11BuilderWithTimeouts(progression.getConnectTimeout(), progression.getReadTimeout());
    }

    /* default */ static RestClient.Builder http11BuilderWithTimeouts(final Duration connectTimeout, final Duration readTimeout) {
        @SuppressWarnings("PMD.CloseResource") // wrapped into requestFactory below and kept open for the bean's lifetime, not closed here
        final HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        final JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requestFactory);
    }

    /**
     * Feature 007: the enforcement gateway's own {@code restClientBuilder}, copied unchanged, for the hearing confirmed
     * flow's Progression case query ({@code ProsecutionCaseClient}) and courtroom lookup ({@code CourtroomOuCodeClient}):
     * the gateway's timeouts (connect and read 10s by default, {@code HEARING_CONFIRMED_CONNECT_TIMEOUT_MS} /
     * {@code HEARING_CONFIRMED_READ_TIMEOUT_MS}) and HTTP client settings, so the moved calls behave exactly as they did
     * in the gateway. Called from inside the JMS listener thread: a hung call must not stall it.
     */
    @Bean(name = "hearingConfirmedRestClientBuilder")
    @Scope(PROTOTYPE)
    public RestClient.Builder hearingConfirmedRestClientBuilder(
            @Value("${cp.hearing-confirmed.http-client.connect-timeout-ms:10000}") final long connectTimeoutMs,
            @Value("${cp.hearing-confirmed.http-client.read-timeout-ms:10000}") final long readTimeoutMs) {
        return builderWithTimeouts(Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs));
    }

    /* default */ static RestClient.Builder builderWithTimeouts(final Duration connectTimeout, final Duration readTimeout) {
        @SuppressWarnings("PMD.CloseResource") // wrapped into requestFactory below and kept open for the bean's lifetime, not closed here
        final HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        final JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requestFactory);
    }
}
