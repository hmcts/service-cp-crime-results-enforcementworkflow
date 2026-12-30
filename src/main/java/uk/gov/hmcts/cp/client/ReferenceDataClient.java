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
import java.util.concurrent.atomic.AtomicReference;

/**
 * Looks up a result's definition in reference data: {@code GET /result-definitions/{id}?on=} with the
 * vendor Accept header and CJSCPPUID (service-cp-crime-results-pcr's ReferenceDataClient convention;
 * contracts/reference-data-result-definition.md). Iteration 1 caches found definitions per
 * {@code (id, on)} in memory. A 404 is not cached, so a definition added later is picked up. Any
 * other failure throws {@link ReferenceDataUnavailableException}. The bulk {@code cacheable} load
 * comes later (research.md R4b).
 * <p>
 * It also finds the accounting division code of an enforcement area ({@code GET /enforcement-area}, CIMD-4640), by a
 * postcode or by an LJA's national court code, as the NOWS functions do. Those lookups are not cached and never log the
 * url, the query or the reply: the query carries the defendant's postcode (FR-017).
 * <p>
 * {@link #findEnforcementAreaDetails} resolves the same {@code enforcement_area} by {@code accountDivisionCode} instead
 * (the vendor's {@code .v2} media type, CIMD-4831): the enforcement area's email, phone, address and payment-queries
 * address, used both to complete the NOWS GOB-data event and to resolve the feature 005 (CIMD-4543) enforcement-team
 * inbox - there is no separate team-inbox lookup or {@code teamEmail} field; both read this one response.
 * <p>
 * CIMD-4256: {@link #findResultDefinition} exposes the whole result definition (not just {@code shortCode}), so
 * {@code resultDefinitionGroup}, a direct {@code enforcerCode} and {@code prompts} can be read from the same cached
 * call; {@link #findFixedListCode} resolves a prompt's captured label to its fixed-list {@code code} via
 * {@code GET /fixed-list?on=}, cached per date (the endpoint returns every list, there is no by-id filter).
 * <p>
 * CIMD-4254: {@link #findLjaCodeByCourtHouseDetails} resolves a TFOOUT result's destination court's {@code lja} code
 * (GOB's {@code enforcement.transferLjaCode}) via {@code GET /organisationunits} - that endpoint only filters
 * server-side by oucode (cpp-context-reference-data's own query view takes no name/address/postcode parameter), so,
 * exactly like {@link #findFixedListCode}, the whole collection is fetched once and matched client-side; unlike
 * {@code /fixed-list} it carries no {@code on} date, so it is cached as a single list, not per date.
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
    private static final String ACCEPT_ENFORCEMENT_AREA_V2 = "application/vnd.referencedata.query.enforcement-area.v2+json";
    private static final String BY_POSTCODE = "postcode";
    private static final String BY_LJA_CODE = "localJusticeAreaNationalCourtCode";
    private static final String BY_ACCOUNT_DIVISION_CODE = "accountDivisionCode";

    /* default */ static final String COURTROOM_MAPPINGS_PATH = "/referencedata-query-api/query/api/rest/referencedata/police-opt-courtroom-mappings";
    private static final String ACCEPT_COURTROOM_OU_CODE = "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json";

    /* default */ static final String COURTROOMS_PATH = "/referencedata-query-api/query/api/rest/referencedata/courtrooms";
    private static final String ACCEPT_COURT_CENTRE_BY_NAME = "application/vnd.referencedata.ou.courtrooms.ou-courtroom-name+json";
    private static final String ACCEPT_COURT_CENTRE_ROOMS = "application/vnd.referencedata.ou-courtrooms+json";

    // CIMD-4256: the fixed-list lookup an enforcerCode prompt's fixedListId points at. The endpoint returns every
    // fixed list (no by-id filter server-side, cpp-context-reference-data's own query view), so the whole
    // collection is cached per "on" date.
    /* default */ static final String FIXED_LIST_PATH = "/referencedata-query-api/query/api/rest/referencedata/fixed-list";
    private static final String ACCEPT_FIXED_LIST = "application/vnd.referencedata.get-all-fixed-list+json";

    // CIMD-4254: the organisation-unit-by-courthouse-details lookup for TFOOUT's transferLjaCode. The endpoint returns
    // every organisation unit (no name/address/postcode filter server-side), so the whole collection is cached, once.
    /* default */ static final String ORGANISATION_UNITS_PATH = "/referencedata-query-api/query/api/rest/referencedata/organisationunits";
    private static final String ACCEPT_ORGANISATION_UNITS = "application/vnd.referencedata.query.organisationunits+json";
    /** Never guessed between several candidates (constitution IX): a courthouse-details match must be exactly this many. */
    private static final int SINGLE_MATCH = 1;

    private final RestClient restClient;
    private final String cjscppuid;
    // TEMP DIAGNOSTICS: kept only to log the url on failures
    private final String baseUrl;
    private final Map<CacheKey, Optional<ResultDefinition>> cache = new ConcurrentHashMap<>();
    private final Map<String, CourtCentre> courtCentres = new ConcurrentHashMap<>();
    private final Map<LocalDate, List<FixedListEntry>> fixedLists = new ConcurrentHashMap<>();
    private final AtomicReference<List<OrganisationUnit>> organisationUnits = new AtomicReference<>();

    public ReferenceDataClient(@Qualifier("referenceDataRestClientBuilder") final RestClient.Builder restClientBuilder,
                               final ClientProperties properties) {
        final String baseUrl = properties.getReferenceData().getBaseUrl();
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.cjscppuid = properties.getReferenceData().getCjscppuid();
        this.baseUrl = baseUrl;
    }

    /**
     * The result definition in full (CIMD-4256: {@code resultDefinitionGroup}, a direct {@code enforcerCode} and its
     * {@code prompts}, alongside {@code shortCode}), or empty when reference data has none (404). Cached per
     * {@code (id, on)}; a 404 is not cached, so a definition added later is picked up.
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<ResultDefinition> findResultDefinition(final UUID resultDefinitionId, final LocalDate on) {
        final CacheKey key = new CacheKey(resultDefinitionId, on);
        final Optional<ResultDefinition> cached = cache.get(key);
        final Optional<ResultDefinition> definition = cached != null ? cached : fetch(resultDefinitionId, on);
        definition.ifPresent(found -> cache.putIfAbsent(key, definition));
        return definition;
    }

    /**
     * The {@code code} of the fixed list's element whose label ({@code value}) matches the captured prompt value, in
     * the fixed list identified by {@code fixedListId} (an {@code enforcerCode} prompt's own {@code fixedListId},
     * CIMD-4256/CIMD-4456) — or empty when the list itself, or that value within it, is not found. The endpoint
     * returns every fixed list; the whole collection is cached per {@code on} date.
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<String> findFixedListCode(final UUID fixedListId, final LocalDate on, final String value) {
        final String wanted = value.strip();
        return fixedListsOn(on).stream()
                .filter(entry -> fixedListId.equals(entry.id()))
                .findFirst()
                .flatMap(entry -> entry.elements().stream()
                        .filter(element -> element.value() != null && wanted.equals(element.value().strip()))
                        .map(FixedListElement::code)
                        .findFirst());
    }

    /**
     * The {@code lja} code of the single organisation unit whose name, address lines 1-2 and postcode all match
     * (case-insensitively, stripped) - CIMD-4254, GOB's {@code enforcement.transferLjaCode} for a TFOOUT result.
     * Empty when none match, or more than one does: never guessed between candidates (constitution IX). Values are
     * never logged (they can carry an address). The whole organisation-unit collection is fetched once and cached
     * (no by-name/address filter server-side).
     *
     * @throws ReferenceDataUnavailableException when reference data fails or can't be reached
     */
    public Optional<String> findLjaCodeByCourtHouseDetails(final String name, final String address1, final String address2,
                                                           final String postcode) {
        final List<OrganisationUnit> matches = cachedOrganisationUnits().stream()
                .filter(unit -> same(unit.oucodeL3Name(), name) && same(unit.address1(), address1)
                        && same(unit.address2(), address2) && same(unit.postcode(), postcode))
                .toList();
        if (matches.size() != SINGLE_MATCH) {
            log.info("Organisation unit lookup by courthouse details matched {} organisation unit(s): no transferLjaCode",
                    matches.size());
        }
        return matches.size() == SINGLE_MATCH ? Optional.ofNullable(matches.getFirst().lja()) : Optional.empty();
    }

    private static boolean same(final String fieldValue, final String wanted) {
        return fieldValue != null && wanted != null && fieldValue.strip().equalsIgnoreCase(wanted.strip());
    }

    private List<OrganisationUnit> cachedOrganisationUnits() {
        List<OrganisationUnit> units = organisationUnits.get();
        if (units == null) {
            units = fetchOrganisationUnits();
            organisationUnits.set(units);
        }
        return units;
    }

    private List<OrganisationUnit> fetchOrganisationUnits() {
        List<OrganisationUnit> units;
        try {
            final OrganisationUnitCollection collection = restClient.get()
                    .uri(uri -> uri.path(ORGANISATION_UNITS_PATH).build())
                    .header(ACCEPT_HEADER, ACCEPT_ORGANISATION_UNITS)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(OrganisationUnitCollection.class);
            units = Optional.ofNullable(collection).map(OrganisationUnitCollection::organisationunits).orElse(List.of());
        } catch (HttpClientErrorException.NotFound e) {
            log.info("No organisation units in reference data");
            units = List.of();
        } catch (RestClientException e) {
            log.warn("Organisation unit lookup failed ({})", e.getClass().getSimpleName());
            throw new ReferenceDataUnavailableException("Organisation unit lookup failed: " + e.getClass().getSimpleName(), e);
        }
        return units;
    }

    private List<FixedListEntry> fixedListsOn(final LocalDate on) {
        final List<FixedListEntry> cached = fixedLists.get(on);
        final List<FixedListEntry> entries = cached != null ? cached : fetchFixedLists(on);
        fixedLists.putIfAbsent(on, entries);
        return entries;
    }

    private List<FixedListEntry> fetchFixedLists(final LocalDate on) {
        List<FixedListEntry> entries;
        try {
            final FixedListCollection collection = restClient.get()
                    .uri(uri -> uri.path(FIXED_LIST_PATH).queryParam("on", on).build())
                    .header(ACCEPT_HEADER, ACCEPT_FIXED_LIST)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(FixedListCollection.class);
            entries = Optional.ofNullable(collection).map(FixedListCollection::fixedListCollection).orElse(List.of());
        } catch (HttpClientErrorException.NotFound e) {
            log.info("No fixed lists in reference data on {}", on);
            entries = List.of();
        } catch (RestClientException e) {
            log.warn("Fixed-list lookup failed on {} ({})", on, e.getClass().getSimpleName());
            throw new ReferenceDataUnavailableException("Fixed-list lookup failed on " + on + ": " + e.getClass().getSimpleName(), e);
        }
        return entries;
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
     * The enforcement area's details (email, phone, address, payment-queries address) by its {@code accountDivisionCode}
     * (CIMD-4831), the vendor's {@code .v2} media type - or empty when reference data has none for it (404, or 400 for a
     * division code it does not accept). Also used to resolve the feature 005 (CIMD-4543) enforcement-team inbox
     * ({@link EnforcementAreaDetails#email()}); not cached (the result-definition cache pattern does not fit a lookup
     * this infrequent).
     *
     * @throws EnforcementAreaUnavailableException when reference data fails or can't be reached
     */
    public Optional<EnforcementAreaDetails> findEnforcementAreaDetails(final int accountDivisionCode) {
        Optional<EnforcementAreaDetails> details;
        try {
            final EnforcementAreaDetails area = restClient.get()
                    .uri(uri -> uri.path(ENFORCEMENT_AREA_PATH).queryParam(BY_ACCOUNT_DIVISION_CODE, "{value}").build(accountDivisionCode))
                    .header(ACCEPT_HEADER, ACCEPT_ENFORCEMENT_AREA_V2)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(EnforcementAreaDetails.class);
            details = Optional.ofNullable(area);
        } catch (HttpClientErrorException.NotFound | HttpClientErrorException.BadRequest e) {
            log.info("No enforcement area in reference data by accountDivisionCode (HTTP {})", e.getStatusCode().value());
            details = Optional.empty();
        } catch (RestClientException e) {
            // the exception class only: its message can quote the url, which carries the division code
            log.warn("Enforcement area lookup by accountDivisionCode failed ({})", e.getClass().getSimpleName());
            throw new EnforcementAreaUnavailableException(BY_ACCOUNT_DIVISION_CODE, e);
        }
        return details;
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

    /** Drops every cached result definition, court centre, fixed list and organisation unit. Used by the scenario
     * integration tests, and the hook for T081's scheduled refresh. */
    public void clearCache() {
        cache.clear();
        courtCentres.clear();
        fixedLists.clear();
        organisationUnits.set(null);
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

    private Optional<ResultDefinition> fetch(final UUID resultDefinitionId, final LocalDate on) {
        Optional<ResultDefinition> definition;
        try {
            final ResultDefinition fetched = restClient.get()
                    .uri(uri -> uri.path(RESULT_DEFINITION_PATH).queryParam("on", on).build(resultDefinitionId))
                    .header(ACCEPT_HEADER, ACCEPT_RESULT_DEFINITION)
                    .header(CJSCPPUID_HEADER, cjscppuid)
                    .retrieve()
                    .body(ResultDefinition.class);
            definition = Optional.ofNullable(fetched);
            // TEMP DIAGNOSTICS: request and answer
            TempPayloadLog.info("Reference data GET {} (CJSCPPUID={}): shortCode={}, libraCode={}", urlOf(resultDefinitionId, on), cjscppuid,
                    definition.map(ResultDefinition::shortCode).orElse(null), definition.map(ResultDefinition::libraCode).orElse(null));
        } catch (HttpClientErrorException.NotFound e) {
            // TEMP DIAGNOSTICS: url added
            log.warn("No reference-data result definition {} on {} (url={})", resultDefinitionId, on, urlOf(resultDefinitionId, on));
            definition = Optional.empty();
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
        return definition;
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

    // CIMD-4256: the /fixed-list response shape (cpp-context-reference-data's referencedata.get-all-fixed-list schema)
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FixedListCollection(List<FixedListEntry> fixedListCollection) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FixedListEntry(UUID id, List<FixedListElement> elements) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FixedListElement(String code, String value) {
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

    // CIMD-4254: the /organisationunits response shape (cpp-context-reference-data's referencedata.query.organisationunits
    // schema) - only the fields the courthouse-details match needs.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record OrganisationUnit(String oucodeL3Name, String address1, String address2, String postcode, String lja) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record OrganisationUnitCollection(List<OrganisationUnit> organisationunits) {
    }
}
