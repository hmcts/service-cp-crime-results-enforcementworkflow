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
    void should_return_short_code_with_vendor_accept_and_cjscppuid_headers() {
        server.expect(once(), requestTo(URL))
                .andExpect(method(GET))
                .andExpect(header("Accept", "application/vnd.referencedata.get-result-definition+json"))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess("{\"id\":\"" + DEFINITION_ID + "\",\"label\":\"Committal warrant\",\"shortCode\":\"WC\",\"rank\":5}",
                        MediaType.valueOf("application/vnd.referencedata.get-result-definition+json")));

        assertThat(client.findShortCode(DEFINITION_ID, ON)).contains("WC");
        server.verify();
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

        assertThat(client.findShortCode(DEFINITION_ID, ON)).isEmpty();
    }

    @Test
    void repeated_lookup_should_be_served_from_cache() {
        server.expect(once(), requestTo(URL))
                .andRespond(withSuccess("{\"shortCode\":\"WC\"}", MediaType.APPLICATION_JSON));

        assertThat(client.findShortCode(DEFINITION_ID, ON)).contains("WC");
        assertThat(client.findShortCode(DEFINITION_ID, ON)).contains("WC");
        server.verify(); // exactly one HTTP call
    }

    @Test
    void server_error_should_throw_reference_data_unavailable() {
        server.expect(requestTo(URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.findShortCode(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void transport_failure_should_throw_reference_data_unavailable() {
        server.expect(requestTo(URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findShortCode(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
    }

    @Test
    void not_found_should_not_be_cached() {
        server.expect(times(2), requestTo(URL)).andRespond(withStatus(NOT_FOUND));

        assertThat(client.findShortCode(DEFINITION_ID, ON)).isEmpty();
        assertThat(client.findShortCode(DEFINITION_ID, ON)).isEmpty();
        server.verify(); // both calls reached reference data
    }

    // TEMP DIAGNOSTICS: an error response logs the status, url and a stack trace without the response body
    @Test
    void server_error_should_log_status_and_url_without_body(final CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(SERVICE_UNAVAILABLE).body("defendant Edward Harrison"));

        assertThatThrownBy(() -> client.findShortCode(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
        assertThat(withoutTempDiagnostics(output.getAll()))
                .contains("HTTP 503 Service Unavailable (url=" + URL)
                .contains("at uk.gov.hmcts.cp.client.ReferenceDataClient")
                .doesNotContain("Edward");
    }

    // TEMP DIAGNOSTICS: a transport failure logs the url, the root cause and a stack trace
    @Test
    void transport_failure_should_log_url_and_root_cause(final CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client.findShortCode(DEFINITION_ID, ON)).isInstanceOf(ReferenceDataUnavailableException.class);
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
}
