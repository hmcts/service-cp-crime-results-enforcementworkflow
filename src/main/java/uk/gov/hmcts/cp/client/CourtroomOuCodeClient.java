package uk.gov.hmcts.cp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Looks up a courtroom's OU code (e.g. {@code B01LY01}) from Reference Data's
 * {@code GET /police-opt-courtroom-mappings?courtRoomUuid=} query-api endpoint
 * ({@code referencedata.query.get.police-opt-courtroom-ou-courtroom-code}) - the same lookup
 * Progression's {@code ProgressionService.transformCourtCentre} and Results'
 * {@code BaseStructureConverter.getCourtHearingLocation} use to turn a hearing's
 * {@code courtCentre.roomId} into its {@code courtHearingLocation}.
 * <p>
 * Feature 007: the enforcement gateway's {@code ReferenceDataClient}, copied unchanged and renamed because the workflow
 * already has a {@code ReferenceDataClient}. Only other differences: the settings are the workflow's
 * {@code cp.reference-data.*} (the same REFERENCEDATA_URL and REFERENCEDATA_CJSCPPUID), and the client builder is
 * {@code hearingConfirmedRestClientBuilder} (the gateway's builder: same timeouts and HTTP settings).
 */
@Slf4j
@Component
public class CourtroomOuCodeClient {

    private static final MediaType COURTROOM_OU_CODE_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json");
    private static final String CJSCPPUID_HEADER = "CJSCPPUID";
    // the configured base url is the Reference Data context's host only (REFERENCEDATA_URL); the query-api path is ours
    /* default */ static final String COURTROOM_MAPPINGS_PATH = "/referencedata-query-api/query/api/rest/referencedata/police-opt-courtroom-mappings";

    private final RestClient restClient;
    private final String cjscppuid;
    private final String baseUrl;

    public CourtroomOuCodeClient(@Qualifier("hearingConfirmedRestClientBuilder") final RestClient.Builder restClientBuilder,
                               @Value("${cp.reference-data.base-url}") final String baseUrl,
                               @Value("${cp.reference-data.cjscppuid}") final String cjscppuid) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.cjscppuid = cjscppuid;
        this.baseUrl = baseUrl;
    }

    /**
     * Returns the first OU code Reference Data maps the courtroom to, as Progression does; empty when there is no mapping
     * (404 or no OU code), and callers fall back to the court centre's own OU code. Since feature 008 (FR-003, research
     * R6) any other failure throws {@link ReferenceDataUnavailableException}: an outage is retried, not read as "no
     * mapping".
     */
    public Optional<String> findCourtroomOuCode(final UUID courtRoomId) {
        Optional<String> result = Optional.empty();
        try {
            final CourtroomOuCodes response = restClient.get()
                    .uri(COURTROOM_MAPPINGS_PATH + "?courtRoomUuid={courtRoomId}", courtRoomId)
                    .accept(COURTROOM_OU_CODE_MEDIA_TYPE)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(CourtroomOuCodes.class);
            result = Optional.ofNullable(response)
                    .map(CourtroomOuCodes::ouCourtRoomCodes)
                    .flatMap(codes -> codes.stream().filter(code -> code != null && !code.isBlank()).findFirst());
        } catch (final RestClientResponseException e) {
            // status only, as for the Progression lookup: never the error body
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                log.info("Courtroom {} has no OU code mapping in Reference Data (HTTP 404)", courtRoomId);
            } else {
                log.error("Failed to look up courtroom {} OU code from Reference Data: HTTP {} (url={}" + COURTROOM_MAPPINGS_PATH + ")",
                        courtRoomId, e.getStatusCode().value(), baseUrl);
                throw new ReferenceDataUnavailableException("Courtroom OU code lookup failed: HTTP " + e.getStatusCode().value(), e);
            }
        } catch (final RestClientException e) {
            final Throwable rootCause = NestedExceptionUtils.getMostSpecificCause(e);
            log.error("Failed to look up courtroom {} OU code from Reference Data: {} (url={}" + COURTROOM_MAPPINGS_PATH + ", rootCause={})",
                    courtRoomId, e.getClass().getSimpleName(), baseUrl, rootCause.getClass().getName());
            throw new ReferenceDataUnavailableException("Courtroom OU code lookup failed: " + e.getClass().getSimpleName(), e);
        }
        return result;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CourtroomOuCodes(List<String> ouCourtRoomCodes) {
    }
}
