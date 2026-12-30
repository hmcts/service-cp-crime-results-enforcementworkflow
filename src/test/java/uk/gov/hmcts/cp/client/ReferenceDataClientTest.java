package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.ClientProperties;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;

@ExtendWith(OutputCaptureExtension.class)
class ReferenceDataClientTest {

    private static final String BASE_URL = "http://refdata.test";
    private static final String CJSCPPUID = "11111111-2222-3333-4444-555555555555";
    private static final UUID DEFINITION_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final LocalDate ON = LocalDate.parse("2026-05-03");
    private static final String URL = BASE_URL
            + "/referencedata-query-api/query/api/rest/referencedata/result-definitions/" + DEFINITION_ID + "?on=2026-05-03";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final ReferenceDataClient client = new ReferenceDataClient(builder, properties());

    private static ClientProperties properties() {
        final ClientProperties properties = new ClientProperties();
        properties.getReferenceData().setBaseUrl(BASE_URL);
        properties.getReferenceData().setCjscppuid(CJSCPPUID);
        return properties;
    }

    @Test
    void should_return_the_result_definition_with_vendor_accept_and_cjscppuid_headers() {
        server.expect(once(), requestTo(URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.get-result-definition+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess("{\"id\":\"" + DEFINITION_ID + "\",\"label\":\"Committal warrant\",\"shortCode\":\"WC\",\"rank\":5}",
                        MediaType.valueOf("application/vnd.referencedata.get-result-definition+json")));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(
                definition -> assertThat(definition.shortCode()).isEqualTo("WC"));
        server.verify();
    }

    // R21: libraCode is read alongside shortCode (ResultCodeResolver prefers it, falling back to shortCode)
    @Test
    void should_return_the_libra_code_when_reference_data_has_one() {
        server.expect(once(), requestTo(URL))
                .andRespond(withSuccess("{\"shortCode\":\"WC\",\"libraCode\":\"DW\"}", MediaType.APPLICATION_JSON));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(
                definition -> assertThat(definition.resolvedCode()).isEqualTo("DW"));
    }

    // R21: a blank libraCode falls back to shortCode, same as a missing one
    @Test
    void blank_libra_code_should_fall_back_to_short_code() {
        server.expect(once(), requestTo(URL))
                .andRespond(withSuccess("{\"shortCode\":\"WC\",\"libraCode\":\"\"}", MediaType.APPLICATION_JSON));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(
                definition -> assertThat(definition.resolvedCode()).isEqualTo("WC"));
    }

    // CIMD-4667: courtroom OU code
    private static final UUID ROOM_ID = UUID.fromString("76ed7dea-2897-4f63-b1cb-67272423c382");
    private static final String COURTROOM_URL = BASE_URL
            + "/referencedata-query-api/query/api/rest/referencedata/police-opt-courtroom-mappings?courtRoomUuid=" + ROOM_ID;

    @Test
    void should_return_the_first_courtroom_ou_code_with_vendor_accept_and_cjscppuid_headers() {
        server.expect(once(), requestTo(COURTROOM_URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[\"\",\"B01LY01\",\"B01LY02\"]}", MediaType.APPLICATION_JSON));

        assertThat(client.findCourtroomOuCode(ROOM_ID)).contains("B01LY01");
        server.verify();
    }

    @Test
    void courtroom_without_codes_should_return_empty() {
        server.expect(requestTo(COURTROOM_URL)).andRespond(withSuccess("{\"ouCourtRoomCodes\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.findCourtroomOuCode(ROOM_ID)).isEmpty();
    }

    @Test
    void courtroom_not_found_should_return_empty() {
        server.expect(requestTo(COURTROOM_URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findCourtroomOuCode(ROOM_ID)).isEmpty();
    }

    @Test
    void courtroom_lookup_server_error_should_throw_reference_data_unavailable() {
        server.expect(requestTo(COURTROOM_URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.findCourtroomOuCode(ROOM_ID)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void courtroom_lookup_transport_failure_should_throw_reference_data_unavailable() {
        server.expect(requestTo(COURTROOM_URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findCourtroomOuCode(ROOM_ID)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void not_found_should_return_empty() {
        server.expect(requestTo(URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).isEmpty();
    }

    @Test
    void repeated_lookup_should_be_served_from_cache() {
        server.expect(once(), requestTo(URL))
                .andRespond(withSuccess("{\"shortCode\":\"WC\"}", MediaType.APPLICATION_JSON));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(
                definition -> assertThat(definition.shortCode()).isEqualTo("WC"));
        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(
                definition -> assertThat(definition.shortCode()).isEqualTo("WC"));
        server.verify(); // exactly one HTTP call
    }

    @Test
    void server_error_should_throw_reference_data_unavailable() {
        server.expect(requestTo(URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.findResultDefinition(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void transport_failure_should_throw_reference_data_unavailable() {
        server.expect(requestTo(URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findResultDefinition(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void not_found_should_not_be_cached() {
        server.expect(times(2), requestTo(URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).isEmpty();
        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).isEmpty();
        server.verify(); // both calls reached reference data
    }

    // CIMD-4256: the full result definition - resultDefinitionGroup, a direct enforcerCode and its prompts.
    // Shape checked against the CRA-435 static-data patch (cpp.static-data.patches), BWTD's real definition
    // (result-definitions/1000.create-6069e7b4-4fb1-4109-ad82-fc62bcd7d329.json): resultDefinitionGroup is
    // "Enforcement,bulkResulting" (comma-separated), the enforcerCode prompt's id is 08943860-6bc3-4a15-8774-21a76d58fc97.
    @Test
    void should_return_the_full_result_definition() {
        server.expect(once(), requestTo(URL)).andRespond(withSuccess(
                "{\"shortCode\":\"BWTD\",\"resultDefinitionGroup\":\"Enforcement,bulkResulting\","
                        + "\"prompts\":[{\"id\":\"08943860-6bc3-4a15-8774-21a76d58fc97\",\"reference\":\"enforcerCode\","
                        + "\"fixedListId\":\"9977200c-deec-4155-bf36-230265965eb8\"}]}",
                MediaType.APPLICATION_JSON));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(definition -> {
            assertThat(definition.shortCode()).isEqualTo("BWTD");
            assertThat(definition.resultDefinitionGroup()).isEqualTo("Enforcement,bulkResulting");
            assertThat(definition.enforcerCode()).isNull();
            assertThat(definition.prompts()).containsExactly(
                    new ResultDefinition.Prompt("enforcerCode", UUID.fromString("9977200c-deec-4155-bf36-230265965eb8")));
        });
    }

    // CIMD-4256: ENFABDC's real definition (result-definitions/463.create-f7dfefd2-...json) has a blank enforcerCode
    // ("", not a real value yet - CIMD-4335/CIMD-4592 is Withdrawn and cpp-context-reference-data's command/domain/event
    // classes have no enforcerCode field at all today) and no enforcerCode-referenced prompt.
    @Test
    void a_blank_direct_enforcer_code_should_deserialize_as_blank_not_null() {
        server.expect(once(), requestTo(URL))
                .andRespond(withSuccess("{\"shortCode\":\"ENFABDC\",\"resultDefinitionGroup\":\"Enforcement\",\"enforcerCode\":\"\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findResultDefinition(DEFINITION_ID, ON)).hasValueSatisfying(definition -> {
            assertThat(definition.enforcerCode()).isEmpty();
            assertThat(definition.prompts()).isEmpty();
        });
    }

    // CIMD-4256/CIMD-4456: the fixed-list lookup an enforcerCode prompt's fixedListId points at. The full 15-element
    // body is the real content of the CRA-435 static-data patch (cpp.static-data.patches,
    // fixed-list/121.create-9977200c-deec-4155-bf36-230265965eb8.json): six of its labels are genuine duplicates
    // (600/806/906 aside, 801/901, 802/902, 803/903, 804/904, 805/905, 806/906 share the same value) - a real data
    // quality issue, not a test artefact (see spec.md OQ-2).
    private static final UUID FIXED_LIST_ID = UUID.fromString("9977200c-deec-4155-bf36-230265965eb8");
    private static final String FIXED_LIST_URL = BASE_URL + "/referencedata-query-api/query/api/rest/referencedata/fixed-list?on=2026-05-03";
    private static final String FIXED_LIST_BODY = "{\"fixedListCollection\":[{\"id\":\"" + FIXED_LIST_ID + "\",\"elements\":["
            + "{\"code\":\"600\",\"value\":\"Committal Warrant \\u2013 Forthwith\"},"
            + "{\"code\":\"801\",\"value\":\"No Bail Warrant\"},"
            + "{\"code\":\"802\",\"value\":\"NBWT \\u2013 Suspended Committal\"},"
            + "{\"code\":\"803\",\"value\":\"Warrant of Control \\u2013 Primary\"},"
            + "{\"code\":\"804\",\"value\":\"Warrant of Control \\u2013 Secondary\"},"
            + "{\"code\":\"805\",\"value\":\"Committal Warrant \\u2013 For Arrest\"},"
            + "{\"code\":\"806\",\"value\":\"Bail Warrant \\u2013 Dated\"},"
            + "{\"code\":\"900\",\"value\":\"Overnight Detention \\u2013 Police\"},"
            + "{\"code\":\"901\",\"value\":\"No Bail Warrant\"},"
            + "{\"code\":\"902\",\"value\":\"NBWT \\u2013 Suspended Committal\"},"
            + "{\"code\":\"903\",\"value\":\"Warrant of Control \\u2013 Primary\"},"
            + "{\"code\":\"904\",\"value\":\"Warrant of Control \\u2013 Secondary\"},"
            + "{\"code\":\"905\",\"value\":\"Committal Warrant \\u2013 For Arrest\"},"
            + "{\"code\":\"906\",\"value\":\"Bail Warrant \\u2013 Dated\"},"
            + "{\"code\":\"907\",\"value\":\"Bail Warrant \\u2013 Undated\"}]}]}";

    // Real data has duplicate labels (OQ-2): "No Bail Warrant" is both 801 and 901. Documents today's behaviour -
    // the first matching element in list order wins - as a visible, asserted fact rather than an untested ambiguity.
    @Test
    void a_duplicate_fixed_list_label_should_resolve_to_its_first_element_in_list_order() {
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withSuccess(FIXED_LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "No Bail Warrant")).contains("801");
        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Warrant of Control – Primary")).contains("803");
        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Committal Warrant – For Arrest")).contains("805");
    }

    @Test
    void should_find_the_fixed_list_element_code_by_its_label() {
        server.expect(once(), requestTo(FIXED_LIST_URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.get-all-fixed-list+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess(FIXED_LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Bail Warrant – Undated")).contains("907");
        server.verify();
    }

    @Test
    void fixed_list_lookup_should_be_cached_across_calls_on_the_same_date() {
        server.expect(once(), requestTo(FIXED_LIST_URL)).andRespond(withSuccess(FIXED_LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Bail Warrant – Undated")).contains("907");
        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Overnight Detention – Police")).contains("900");
        server.verify(); // exactly one HTTP call for both lookups
    }

    @Test
    void unknown_fixed_list_id_should_give_no_code() {
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withSuccess(FIXED_LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(UUID.randomUUID(), ON, "Bail Warrant – Undated")).isEmpty();
    }

    @Test
    void unmatched_fixed_list_value_should_give_no_code() {
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withSuccess(FIXED_LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Not In The List")).isEmpty();
    }

    @Test
    void fixed_list_lookup_server_error_should_throw_reference_data_unavailable() {
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.findFixedListCode(FIXED_LIST_ID, ON, "Bail Warrant – Dated"))
                .isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void no_fixed_lists_on_the_date_should_give_no_code_not_throw() {
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Bail Warrant – Undated")).isEmpty();
    }

    @Test
    void a_fixed_list_element_with_a_null_value_should_be_skipped_not_throw() {
        final String bodyWithNullValue = "{\"fixedListCollection\":[{\"id\":\"" + FIXED_LIST_ID + "\",\"elements\":["
                + "{\"code\":\"999\",\"value\":null},{\"code\":\"907\",\"value\":\"Bail Warrant \\u2013 Undated\"}]}]}";
        server.expect(requestTo(FIXED_LIST_URL)).andRespond(withSuccess(bodyWithNullValue, MediaType.APPLICATION_JSON));

        assertThat(client.findFixedListCode(FIXED_LIST_ID, ON, "Bail Warrant – Undated")).contains("907");
    }

    // TEMP DIAGNOSTICS: an error response logs the status, url and a stack trace without the response body
    @Test
    void server_error_should_log_status_and_url_without_body(final CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(SERVICE_UNAVAILABLE).body("defendant Edward Harrison"));

        assertThatThrownBy(() -> client.findResultDefinition(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
        assertThat(withoutTempDiagnostics(output.getAll()))
                .contains("HTTP 503 Service Unavailable (url=" + URL)
                .contains("at uk.gov.hmcts.cp.client.ReferenceDataClient")
                .doesNotContain("Edward");
    }

    // TEMP DIAGNOSTICS: a transport failure logs the url, the root cause and a stack trace
    @Test
    void transport_failure_should_log_url_and_root_cause(final CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findResultDefinition(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
        assertThat(withoutTempDiagnostics(output.getAll()))
                .contains("url=" + URL)
                .contains("ResourceAccessException")
                .contains("rootCause=java.net.SocketTimeoutException: Read timed out")
                .contains("at uk.gov.hmcts.cp.client.ReferenceDataClient");
    }

    // CIMD-4640: the enforcement area's accounting division code, by postcode (encoded) or by an LJA's national court code
    private static final String ENFORCEMENT_AREA_URL = BASE_URL + "/referencedata-query-api/query/api/rest/referencedata/enforcement-area";
    private static final String BY_POSTCODE_URL = ENFORCEMENT_AREA_URL + "?postcode=XX1%201XX";

    @Test
    void enforcement_area_should_give_its_account_division_code_by_postcode() {
        server.expect(once(), requestTo(BY_POSTCODE_URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.query.enforcement-area+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess("{\"enforcingCourtCode\":2222,\"accountDivisionCode\":26,\"localJusticeArea\":{\"nationalCourtCode\":\"9999\"}}",
                        MediaType.valueOf("application/vnd.referencedata.query.enforcement-area+json")));

        assertThat(client.findAccountDivisionCodeByPostcode("XX1 1XX")).contains(26);
        server.verify();
    }

    @Test
    void enforcement_area_should_give_its_account_division_code_by_lja_code() {
        server.expect(once(), requestTo(ENFORCEMENT_AREA_URL + "?localJusticeAreaNationalCourtCode=9999"))
                .andRespond(withSuccess("{\"accountDivisionCode\":31}", MediaType.APPLICATION_JSON));

        assertThat(client.findAccountDivisionCodeByLjaCode("9999")).contains(31);
    }

    @Test
    void enforcement_area_without_a_division_code_should_give_none() {
        server.expect(requestTo(BY_POSTCODE_URL)).andRespond(withSuccess("{\"enforcingCourtCode\":2222}", MediaType.APPLICATION_JSON));

        assertThat(client.findAccountDivisionCodeByPostcode("XX1 1XX")).isEmpty();
    }

    // no enforcement area (404), or a postcode reference data does not accept (400)
    @Test
    void unknown_or_rejected_postcode_should_give_no_division_code() {
        server.expect(requestTo(BY_POSTCODE_URL)).andRespond(withStatus(NOT_FOUND));
        server.expect(requestTo(BY_POSTCODE_URL)).andRespond(withStatus(BAD_REQUEST));

        assertThat(client.findAccountDivisionCodeByPostcode("XX1 1XX")).isEmpty();
        assertThat(client.findAccountDivisionCodeByPostcode("XX1 1XX")).isEmpty();
    }

    // FR-017: the postcode is in the url, so neither the logs nor the exception carry the url or the failure's message
    @Test
    void failed_enforcement_area_lookup_should_throw_without_the_postcode(final CapturedOutput output) {
        server.expect(requestTo(BY_POSTCODE_URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));
        server.expect(requestTo(BY_POSTCODE_URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findAccountDivisionCodeByPostcode("XX1 1XX"))
                .isInstanceOf(EnforcementAreaUnavailableException.class)
                .hasMessage("Enforcement area lookup by postcode failed: ServiceUnavailable")
                .hasNoCause();
        assertThatThrownBy(() -> client.findAccountDivisionCodeByPostcode("XX1 1XX"))
                .isInstanceOf(EnforcementAreaUnavailableException.class)
                .hasMessage("Enforcement area lookup by postcode failed: ResourceAccessException");
        assertThat(output.getAll()).contains("Enforcement area lookup by postcode failed").doesNotContain("XX1", "enforcement-area?");
    }

    // CIMD-4668: the next hearing's court centre and courtrooms, by the courthouse name a BWTD holds in its prompts
    private static final String COURTHOUSE = "Test Magistrates' Court";
    private static final UUID CENTRE_ID = UUID.fromString("f8254db1-1683-483e-afb3-b87fde5a0a26");
    private static final String COURTROOMS = BASE_URL + "/referencedata-query-api/query/api/rest/referencedata/courtrooms";
    // the name is sent fully encoded, the apostrophe too
    private static final String CENTRE_BY_NAME_URL = COURTROOMS + "?ouCourtRoomName=Test%20Magistrates%27%20Court";
    private static final String CENTRE_BY_NAME = "{\"id\":\"" + CENTRE_ID + "\",\"oucode\":\"B01LY00\",\"oucodeL3Name\":\"Test Magistrates' Court\"}";
    private static final String CENTRE_ROOMS = "{\"organisationunits\":[{\"id\":\"" + CENTRE_ID + "\",\"oucode\":\"B01LY00\",\"courtrooms\":["
            + "{\"id\":\"" + ROOM_ID + "\",\"courtroomId\":1,\"courtroomName\":\"Courtroom 01\",\"venueName\":\"V\"}]}]}";

    private void expectCentreByName() {
        server.expect(once(), requestTo(CENTRE_BY_NAME_URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.ou.courtrooms.ou-courtroom-name+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess(CENTRE_BY_NAME, MediaType.APPLICATION_JSON));
    }

    @Test
    void should_find_the_court_centre_and_its_courtrooms_by_courthouse_name() {
        expectCentreByName();
        server.expect(once(), requestTo(COURTROOMS + "?courtCentreId=" + CENTRE_ID))
                .andExpect(header("Accept", "application/vnd.referencedata.ou-courtrooms+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess(CENTRE_ROOMS, MediaType.APPLICATION_JSON));

        assertThat(client.findCourtCentreByName(" " + COURTHOUSE + " ")).hasValueSatisfying(centre -> {
            assertThat(centre.id()).isEqualTo(CENTRE_ID);
            assertThat(centre.oucode()).isEqualTo("B01LY00");
            assertThat(centre.courtrooms()).containsExactly(new ReferenceDataClient.Courtroom(ROOM_ID, "Courtroom 01"));
        });
        // cached per name, ignoring case: no further HTTP call
        assertThat(client.findCourtCentreByName(COURTHOUSE.toUpperCase(java.util.Locale.ROOT))).isPresent();
        server.verify();
    }

    @Test
    void court_centre_without_courtrooms_should_have_none() {
        expectCentreByName();
        server.expect(once(), requestTo(COURTROOMS + "?courtCentreId=" + CENTRE_ID)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findCourtCentreByName(COURTHOUSE)).hasValueSatisfying(centre -> assertThat(centre.courtrooms()).isEmpty());
    }

    // an unknown name is not cached, so a court centre added later is found
    @Test
    void unknown_courthouse_name_should_give_no_court_centre_and_not_be_cached() {
        server.expect(times(2), requestTo(CENTRE_BY_NAME_URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findCourtCentreByName(COURTHOUSE)).isEmpty();
        assertThat(client.findCourtCentreByName(COURTHOUSE)).isEmpty();
        server.verify();
    }

    @Test
    void failed_court_centre_lookup_should_throw_reference_data_unavailable(final CapturedOutput output) {
        server.expect(requestTo(CENTRE_BY_NAME_URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));
        expectCentreByName();
        server.expect(requestTo(COURTROOMS + "?courtCentreId=" + CENTRE_ID))
                .andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findCourtCentreByName(COURTHOUSE)).isInstanceOf(ReferenceDataUnavailableException.class);
        assertThatThrownBy(() -> client.findCourtCentreByName(COURTHOUSE)).isInstanceOf(ReferenceDataUnavailableException.class);
        assertThat(output.getAll()).contains("Court centre lookup by courthouse name failed").doesNotContain("Test Magistrates");
    }

    // CIMD-4254: transferLjaCode's destination-court lookup. Body is the ticket's own worked example
    // (South Western (Lavender Hill), lja 2577), matching cpp-context-reference-data's real /organisationunits sample.
    private static final String ORGANISATION_UNITS_URL = BASE_URL + "/referencedata-query-api/query/api/rest/referencedata/organisationunits";
    private static final String LAVENDER_HILL = "{\"organisationunits\":[{\"id\":\"f8254db1-1683-483e-afb3-b87fde5a0a26\","
            + "\"oucode\":\"B01LY00\",\"oucodeL3Name\":\"South Western (Lavender Hill)\",\"lja\":\"2577\","
            + "\"address1\":\"176a Lavender Hill\",\"address2\":\"London\",\"postcode\":\"SW11 1JU\"}]}";

    @Test
    void should_find_the_lja_code_by_court_house_details_with_vendor_accept_and_cjscppuid_headers() {
        server.expect(once(), requestTo(ORGANISATION_UNITS_URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.query.organisationunits+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess(LAVENDER_HILL, MediaType.APPLICATION_JSON));

        // matched case-insensitively and stripped
        assertThat(client.findLjaCodeByCourtHouseDetails(" south western (lavender hill) ", "176A Lavender Hill", "LONDON", "sw11 1ju"))
                .contains("2577");
        server.verify();
    }

    @Test
    void court_house_lookup_should_be_cached_across_calls() {
        server.expect(once(), requestTo(ORGANISATION_UNITS_URL)).andRespond(withSuccess(LAVENDER_HILL, MediaType.APPLICATION_JSON));

        assertThat(client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .contains("2577");
        assertThat(client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .contains("2577");
        server.verify(); // exactly one HTTP call for both lookups
    }

    @Test
    void unmatched_court_house_details_should_give_no_lja_code() {
        server.expect(requestTo(ORGANISATION_UNITS_URL)).andRespond(withSuccess(LAVENDER_HILL, MediaType.APPLICATION_JSON));

        assertThat(client.findLjaCodeByCourtHouseDetails("Not A Real Court", "176a Lavender Hill", "London", "SW11 1JU")).isEmpty();
    }

    // never guessed between several candidates (constitution IX)
    @Test
    void several_matching_court_houses_should_give_no_lja_code() {
        final String twoMatches = "{\"organisationunits\":["
                + "{\"oucodeL3Name\":\"South Western (Lavender Hill)\",\"lja\":\"2577\",\"address1\":\"176a Lavender Hill\","
                + "\"address2\":\"London\",\"postcode\":\"SW11 1JU\"},"
                + "{\"oucodeL3Name\":\"South Western (Lavender Hill)\",\"lja\":\"9999\",\"address1\":\"176a Lavender Hill\","
                + "\"address2\":\"London\",\"postcode\":\"SW11 1JU\"}]}";
        server.expect(requestTo(ORGANISATION_UNITS_URL)).andRespond(withSuccess(twoMatches, MediaType.APPLICATION_JSON));

        assertThat(client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .isEmpty();
    }

    @Test
    void no_organisation_units_should_give_no_lja_code_not_throw() {
        server.expect(requestTo(ORGANISATION_UNITS_URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .isEmpty();
    }

    @Test
    void court_house_lookup_server_error_should_throw_reference_data_unavailable() {
        server.expect(requestTo(ORGANISATION_UNITS_URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void court_house_lookup_transport_failure_should_throw_reference_data_unavailable() {
        server.expect(requestTo(ORGANISATION_UNITS_URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findLjaCodeByCourtHouseDetails("South Western (Lavender Hill)", "176a Lavender Hill", "London", "SW11 1JU"))
                .isInstanceOf(ReferenceDataUnavailableException.class);
    }
}
