package uk.gov.hmcts.cp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Optional;
import java.util.UUID;

/**
 * Looks up a case's prosecuting-authority code and case URN from Progression's existing
 * {@code GET /prosecutioncases/{caseId}} query-api endpoint - the case UUID is the same one
 * carried on Listing's {@code hearing-confirmed}/{@code hearing-updated} public event.
 * <p>
 * Feature 007: copied unchanged from the enforcement gateway. Only differences: the settings are the workflow's
 * {@code cp.progression.*} (the same PROGRESSION_URL and PROGRESSION_CJSCPPUID), and the client builder is
 * {@code hearingConfirmedRestClientBuilder} (the gateway's builder: same timeouts and HTTP settings).
 */
@Slf4j
@Component
public class ProsecutionCaseClient {

    private static final MediaType PROGRESSION_QUERY_CASE_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.progression.query.case+json");
    private static final String CJSCPPUID_HEADER = "CJSCPPUID";
    // the configured base url is the Progression context's host only (PROGRESSION_URL); the query-api path is ours
    /* default */ static final String PROSECUTION_CASES_PATH = "/progression-query-api/query/api/rest/progression/prosecutioncases";

    private final RestClient restClient;
    private final String cjscppuid;

    public ProsecutionCaseClient(@Qualifier("hearingConfirmedRestClientBuilder") final RestClient.Builder restClientBuilder,
                                  @Value("${cp.progression.base-url}") final String baseUrl,
                                  @Value("${cp.progression.cjscppuid}") final String cjscppuid) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.cjscppuid = cjscppuid;
    }

    /**
     * Empty only when Progression answers 404 (no such case: not an enforcement case). Since feature 008 (FR-020, research
     * R6) any other failure throws {@link ProgressionUnavailableException}, so the confirmation is retried, never read as
     * "not an enforcement case".
     */
    public Optional<ProsecutionCaseDetails> findByCaseId(final UUID caseId) {
        Optional<ProsecutionCaseDetails> result = Optional.empty();
        try {
            final ProsecutionCaseResponse response = restClient.get()
                    .uri(PROSECUTION_CASES_PATH + "/{caseId}", caseId)
                    .accept(PROGRESSION_QUERY_CASE_MEDIA_TYPE)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(ProsecutionCaseResponse.class);
            result = Optional.ofNullable(response)
                    .map(ProsecutionCaseResponse::prosecutionCase)
                    .map(ProsecutionCase::prosecutionCaseIdentifier)
                    .map(identifier -> new ProsecutionCaseDetails(identifier.prosecutionAuthorityOUCode(), identifier.caseUrn()));
        } catch (final RestClientResponseException e) {
            // status only: the error body can echo case data (constitution IV)
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                log.info("Prosecution case {} not found in Progression", caseId);
            } else {
                log.error("Failed to look up prosecution case {} from Progression: HTTP {}", caseId, e.getStatusCode().value());
                throw new ProgressionUnavailableException("Progression case lookup failed: HTTP " + e.getStatusCode().value(), e);
            }
        } catch (final RestClientException e) {
            log.error("Failed to look up prosecution case {} from Progression: {}", caseId, e.getClass().getSimpleName());
            throw new ProgressionUnavailableException("Progression case lookup failed: " + e.getClass().getSimpleName(), e);
        }
        return result;
    }

    // Progression's progression.query.case response wraps the case under a "prosecutionCase" key
    // (see ProsecutionCaseQuery.getCase / PROSECUTION_CASE constant in cpp-context-progression) -
    // the identifier itself is nested one level further inside that.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProsecutionCaseResponse(ProsecutionCase prosecutionCase) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProsecutionCase(ProsecutionCaseIdentifier prosecutionCaseIdentifier) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProsecutionCaseIdentifier(String prosecutionAuthorityOUCode,
                                              @JsonProperty("caseURN") String caseUrn) {
    }
}
