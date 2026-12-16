package uk.gov.hmcts.cp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import uk.gov.hmcts.cp.config.ClientProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import uk.gov.hmcts.cp.diagnostics.TempPayloadLog;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Looks up a result's shortCode in reference data: {@code GET /result-definitions/{id}?on=} with the
 * vendor Accept header and CJSCPPUID (service-cp-crime-results-pcr's ReferenceDataClient convention;
 * contracts/reference-data-result-definition.md). Iteration 1 caches found shortCodes per
 * {@code (id, on)} in memory. A 404 is not cached, so a definition added later is picked up. Any
 * other failure throws {@link ReferenceDataUnavailableException}. The bulk {@code cacheable} load
 * comes later (research.md R4b).
 * <p>
 * It also finds the accounting division code of an enforcement area ({@code GET /enforcement-area}, CIMD-4640), by a
 * postcode or by an LJA's national court code, as the NOWS functions do. Those lookups are not cached and never log the
 * url, the query or the reply: the query carries the defendant's postcode (FR-017).
 */
@Slf4j
@Component
public class ReferenceDataClient {

    private static final String ACCEPT_HEADER = "Accept";
    private static final String CJSCPPUID_HEADER = "CJSCPPUID";
    /* default */ static final String RESULT_DEFINITION_PATH = "/referencedata-query-api/query/api/rest/referencedata/result-definitions/{id}";
    private static final String ACCEPT_RESULT_DEFINITION = "application/vnd.referencedata.get-result-definition+json";
    /* default */ static final String ENFORCEMENT_AREA_PATH = "/referencedata-query-api/query/api/rest/referencedata/enforcement-area";
    private static final String ACCEPT_ENFORCEMENT_AREA = "application/vnd.referencedata.query.enforcement-area+json";
    private static final String BY_POSTCODE = "postcode";
    private static final String BY_LJA_CODE = "localJusticeAreaNationalCourtCode";

    /* default */ static final String COURTROOM_MAPPINGS_PATH = "/referencedata-query-api/query/api/rest/referencedata/police-opt-courtroom-mappings";
    private static final String ACCEPT_COURTROOM_OU_CODE = "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json";

    /* default */ static final String COURTROOMS_PATH = "/referencedata-query-api/query/api/rest/referencedata/courtrooms";
    private static final String ACCEPT_COURT_CENTRE_BY_NAME = "application/vnd.referencedata.ou.courtrooms.ou-courtroom-name+json";
    private static final String ACCEPT_COURT_CENTRE_ROOMS = "application/vnd.referencedata.ou-courtrooms+json";

    private final RestClient restClient;
    private final String cjscppuid;
    // TEMP DIAGNOSTICS: kept only to log the url on failures
    private final String baseUrl;
    private final Map<CacheKey, Optional<String>> cache = new ConcurrentHashMap<>();
    private final Map<String, CourtCentre> courtCentres = new ConcurrentHashMap<>();

    public ReferenceDataClient(@Qualifier("referenceDataRestClientBuilder") final RestClient.Builder restClientBuilder,
                               final ClientProperties properties) {
        final String baseUrl = properties.getReferenceData().getBaseUrl();
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.cjscppuid = properties.getReferenceData().getCjscppuid();
        this.baseUrl = baseUrl;
    }

    /**
     * The result definition's shortCode on the given date, or empty when reference data has no such definition (404).
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<String> findShortCode(final UUID resultDefinitionId, final LocalDate on) {
        final CacheKey key = new CacheKey(resultDefinitionId, on);
        final Optional<String> cached = cache.get(key);
        final Optional<String> shortCode = cached != null ? cached : fetch(resultDefinitionId, on);
        shortCode.ifPresent(code -> cache.putIfAbsent(key, shortCode));
        return shortCode;
    }

    /**
     * The accounting division code ({@code accountDivisionCode}) of the postcode's enforcement area, or empty when
     * reference data has none for it (404, or 400 for a postcode it does not accept).
     *
     * @throws EnforcementAreaUnavailableException when reference data fails or can't be reached
     */
    public Optional<Integer> findAccountDivisionCodeByPostcode(final String postcode) {
        return findAccountDivisionCode(BY_POSTCODE, postcode);
    }

    /** As {@link #findAccountDivisionCodeByPostcode}, by the national court code of a local justice area. */
    public Optional<Integer> findAccountDivisionCodeByLjaCode(final String ljaCode) {
        return findAccountDivisionCode(BY_LJA_CODE, ljaCode);
    }

    private Optional<Integer> findAccountDivisionCode(final String parameter, final String value) {
        Optional<Integer> code;
        try {
            final EnforcementArea area = restClient.get()
                    .uri(uri -> uri.path(ENFORCEMENT_AREA_PATH).queryParam(parameter, "{value}").build(value))
                    .header(ACCEPT_HEADER, ACCEPT_ENFORCEMENT_AREA)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(EnforcementArea.class);
            code = Optional.ofNullable(area).map(EnforcementArea::accountDivisionCode);
        } catch (HttpClientErrorException.NotFound | HttpClientErrorException.BadRequest e) {
            log.info("No enforcement area in reference data by {} (HTTP {})", parameter, e.getStatusCode().value());
            code = Optional.empty();
        } catch (RestClientException e) {
            // the exception class only: its message can quote the url, which carries the postcode
            log.warn("Enforcement area lookup by {} failed ({})", parameter, e.getClass().getSimpleName());
            throw new EnforcementAreaUnavailableException(parameter, e);
        }
        return code;
    }

    /**
     * The courtroom's OU code (e.g. {@code B01LY01}): the first one reference data maps the courtroom to, as Progression,
     * Results and the enforcement gateway do (CIMD-4667). Empty when reference data has no mapping for it (404, or none in
     * the reply).
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<String> findCourtroomOuCode(final UUID courtRoomId) {
        Optional<String> ouCode;
        try {
            final CourtroomOuCodes codes = restClient.get()
                    .uri(uri -> uri.path(COURTROOM_MAPPINGS_PATH).queryParam("courtRoomUuid", courtRoomId).build())
                    .header(ACCEPT_HEADER, ACCEPT_COURTROOM_OU_CODE)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(CourtroomOuCodes.class);
            ouCode = Optional.ofNullable(codes).map(CourtroomOuCodes::ouCourtRoomCodes)
                    .flatMap(list -> list.stream().filter(code -> code != null && !code.isBlank()).findFirst());
        } catch (HttpClientErrorException.NotFound e) {
            log.info("No courtroom OU code mapping in reference data for courtroom {}", courtRoomId);
            ouCode = Optional.empty();
        } catch (RestClientException e) {
            log.warn("Courtroom OU code lookup failed for courtroom {} ({})", courtRoomId, e.getClass().getSimpleName());
            throw new ReferenceDataUnavailableException("Courtroom OU code lookup failed for courtroom " + courtRoomId + ": "
                    + e.getClass().getSimpleName(), e);
        }
        return ouCode;
    }

    /**
     * The court centre (organisation unit) with this courthouse name, and its courtrooms (CIMD-4668: a warrant result such as
     * BWTD holds its next hearing's courthouse as a name prompt only). The name is matched as CP's hearing context does
     * ({@code CourtHouseReverseLookup.getCourtCentreByName}): exactly, ignoring case, against reference data's
     * {@code oucodeL3Name}. Found centres are cached per name; an unknown name (404) is not, so one added later is found.
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<CourtCentre> findCourtCentreByName(final String courthouseName) {
        final String key = courthouseName.strip().toLowerCase(Locale.ROOT);
        final CourtCentre cached = courtCentres.get(key);
        final Optional<CourtCentre> centre = cached != null ? Optional.of(cached) : fetchCourtCentre(courthouseName.strip());
        centre.ifPresent(found -> courtCentres.putIfAbsent(key, found));
        return centre;
    }

    /** Drops every cached shortCode and court centre. Used by the scenario integration tests, and the hook for T081's scheduled refresh. */
    public void clearCache() {
        cache.clear();
        courtCentres.clear();
    }

    private Optional<CourtCentre> fetchCourtCentre(final String courthouseName) {
        Optional<CourtCentre> centre;
        try {
            final CourtCentreUnit unit = restClient.get()
                    .uri(uri -> uri.path(COURTROOMS_PATH).queryParam("ouCourtRoomName", "{name}").build(courthouseName))
                    .header(ACCEPT_HEADER, ACCEPT_COURT_CENTRE_BY_NAME)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(CourtCentreUnit.class);
            centre = Optional.ofNullable(unit).filter(found -> found.id() != null && found.oucode() != null && !found.oucode().isBlank())
                    .map(found -> new CourtCentre(found.id(), found.oucode(), courtroomsOf(found.id())));
        } catch (HttpClientErrorException.NotFound e) {
            log.info("No court centre in reference data for the next hearing's courthouse name");
            centre = Optional.empty();
        } catch (RestClientException e) {
            log.warn("Court centre lookup by courthouse name failed ({})", e.getClass().getSimpleName());
            throw new ReferenceDataUnavailableException("Court centre lookup by courthouse name failed: " + e.getClass().getSimpleName(), e);
        }
        return centre;
    }

    // the court centre's own courtrooms; a centre reference data lists without rooms (404) has none
    private List<Courtroom> courtroomsOf(final UUID courtCentreId) {
        List<Courtroom> rooms;
        try {
            final CourtCentreUnits units = restClient.get()
                    .uri(uri -> uri.path(COURTROOMS_PATH).queryParam("courtCentreId", courtCentreId).build())
                    .header(ACCEPT_HEADER, ACCEPT_COURT_CENTRE_ROOMS)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(CourtCentreUnits.class);
            rooms = Optional.ofNullable(units).map(CourtCentreUnits::organisationunits).orElse(List.of()).stream()
                    .filter(unit -> courtCentreId.equals(unit.id()))
                    .flatMap(unit -> Optional.ofNullable(unit.courtrooms()).orElse(List.of()).stream())
                    .filter(room -> room != null && room.id() != null && room.courtroomName() != null)
                    .toList();
        } catch (HttpClientErrorException.NotFound e) {
            log.info("No courtrooms in reference data for court centre {}", courtCentreId);
            rooms = List.of();
        } catch (RestClientException e) {
            log.warn("Courtroom lookup failed for court centre {} ({})", courtCentreId, e.getClass().getSimpleName());
            throw new ReferenceDataUnavailableException("Courtroom lookup failed for court centre " + courtCentreId + ": "
                    + e.getClass().getSimpleName(), e);
        }
        return rooms;
    }

    private Optional<String> fetch(final UUID resultDefinitionId, final LocalDate on) {
        Optional<String> shortCode;
        try {
            final ResultDefinition definition = restClient.get()
                    .uri(uri -> uri.path(RESULT_DEFINITION_PATH).queryParam("on", on).build(resultDefinitionId))
                    .header(ACCEPT_HEADER, ACCEPT_RESULT_DEFINITION)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(ResultDefinition.class);
            shortCode = Optional.ofNullable(definition).map(ResultDefinition::shortCode);
            // TEMP DIAGNOSTICS: request and answer
            TempPayloadLog.info("Reference data GET {} (CJSCPPUID={}): shortCode={}", urlOf(resultDefinitionId, on), cjscppuid,
                    shortCode.orElse(null));
        } catch (HttpClientErrorException.NotFound e) {
            // TEMP DIAGNOSTICS: url added
            log.warn("No reference-data result definition {} on {} (url={})", resultDefinitionId, on, urlOf(resultDefinitionId, on));
            shortCode = Optional.empty();
        } catch (RestClientResponseException e) {
            // TEMP DIAGNOSTICS: status, url, content type and a stack trace without the response body
            log.warn("Reference data lookup failed for result definition {} on {}: HTTP {} {} (url={}, contentType={})",
                    resultDefinitionId, on, e.getStatusCode().value(), e.getStatusText(), urlOf(resultDefinitionId, on),
                    TempDiagnostics.contentType(e), TempDiagnostics.withoutResponseBody(e));
            throw new ReferenceDataUnavailableException("Reference data lookup failed for result definition "
                    + resultDefinitionId + ": " + e.getClass().getSimpleName(), e);
        } catch (RestClientException e) {
            // TEMP DIAGNOSTICS: no HTTP response, or it couldn't be read - url, message, root cause and stack trace
            final Throwable rootCause = TempDiagnostics.rootCause(e);
            log.warn("Reference data lookup failed for result definition {} on {}: {} - {} (url={}, rootCause={}: {})",
                    resultDefinitionId, on, e.getClass().getSimpleName(), e.getMessage(), urlOf(resultDefinitionId, on),
                    rootCause.getClass().getName(), rootCause.getMessage(), e);
            throw new ReferenceDataUnavailableException("Reference data lookup failed for result definition "
                    + resultDefinitionId + ": " + e.getClass().getSimpleName(), e);
        }
        return shortCode;
    }

    // TEMP DIAGNOSTICS
    private String urlOf(final UUID resultDefinitionId, final LocalDate on) {
        return baseUrl + RESULT_DEFINITION_PATH.replace("{id}", String.valueOf(resultDefinitionId)) + "?on=" + on;
    }

    private record CacheKey(UUID id, LocalDate on) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CourtroomOuCodes(List<String> ouCourtRoomCodes) {
    }

    /** A court centre: its id, its own OU code (e.g. {@code B01LY00}) and its courtrooms. */
    public record CourtCentre(UUID id, String oucode, List<Courtroom> courtrooms) {
        public CourtCentre {
            courtrooms = courtrooms == null ? List.of() : List.copyOf(courtrooms);
        }
    }

    /** A courtroom of a court centre: its id (for {@link #findCourtroomOuCode}) and its name. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Courtroom(UUID id, String courtroomName) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CourtCentreUnit(UUID id, String oucode, List<Courtroom> courtrooms) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CourtCentreUnits(List<CourtCentreUnit> organisationunits) {
    }
}
