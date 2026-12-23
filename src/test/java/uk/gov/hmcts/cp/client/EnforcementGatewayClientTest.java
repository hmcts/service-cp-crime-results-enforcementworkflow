package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import uk.gov.hmcts.cp.config.ClientProperties;
import uk.gov.hmcts.cp.config.PayloadJson;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.openapi.api.EnforcementHearingApi;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.support.Fixtures;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.FOUND;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.onlyTempDiagnostics;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;

@ExtendWith(OutputCaptureExtension.class)
class EnforcementGatewayClientTest {

    private static final String BASE_URL = "http://gateway.test";
    private static final String RESPONSE = """
            {"caseUrn":"E012345678","timestamp":"2026-05-03T14:30:00Z","correlationId":"c-1","nowsDataItems":{"accountBalance":125.5}}""";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final EnforcementGatewayClient client = new EnforcementGatewayClient(builder, properties());

    private static ClientProperties properties() {
        final ClientProperties properties = new ClientProperties();
        properties.getEnforcementGateway().setBaseUrl(BASE_URL);
        return properties;
    }

    @Test
    void success_should_return_parsed_response_and_raw_body() {
        final String requestJson = Fixtures.json("expected/hearing-resulted-request-minimum.json");
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json(requestJson))
                .andExpect(content().string(not(containsString("null")))) // absent optional blocks are omitted
                .andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

        final GatewayResult result = client.submit(PayloadJson.MAPPER.readValue(requestJson, HearingResultedRequest.class));

        assertThat(result).isInstanceOfSatisfying(GatewayResult.Success.class, success -> {
            assertThat(success.httpStatus()).isEqualTo(200);
            assertThat(success.response().getCaseUrn()).isEqualTo("E012345678");
            assertThat(success.response().getCorrelationId()).isEqualTo("c-1");
            assertThat(success.rawResponse()).isEqualTo(RESPONSE);
        });
        server.verify();
    }

    @Test
    void gateway_400_should_be_a_failure_with_status_and_body() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"INVALID_PAYLOAD\"}"));

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Failure(400, "error=INVALID_PAYLOAD; libraStatus=; errorCode=", FailureKind.REJECTED));
    }

    @Test
    void gateway_502_should_be_a_failure_with_status_and_body() {
        final String body = "{\"error\":\"LIBRA_CALL_FAILED\",\"details\":{\"libraStatus\":404}}";
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON).body(body));

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Failure(502, "error=LIBRA_CALL_FAILED; libraStatus=404; errorCode=", FailureKind.OUTCOME_UNKNOWN));
    }

    @Test
    void read_timeout_should_be_a_failure_with_unknown_outcome() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(null, "TIMEOUT – outcome at GOB unknown", FailureKind.OUTCOME_UNKNOWN));
    }

    private static HearingResultedRequest minimumRequest() {
        return PayloadJson.MAPPER.readValue(Fixtures.json("expected/hearing-resulted-request-minimum.json"), HearingResultedRequest.class);
    }

    @Test
    void libra_error_description_should_not_be_kept() {
        final String body = "{\"error\":\"LIBRA_CALL_FAILED\",\"details\":{\"libraStatus\":400,\"errorCode\":\"E400\","
                + "\"errorDescription\":\"surname Harrison invalid\"}}";
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON).body(body));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(502, "error=LIBRA_CALL_FAILED; libraStatus=400; errorCode=E400", FailureKind.OUTCOME_UNKNOWN));
    }

    @Test
    void non_json_error_body_should_be_omitted() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(BAD_GATEWAY).body("<html>proxy error</html>"));

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Failure(502, "non-JSON error body omitted", FailureKind.OUTCOME_UNKNOWN));
    }

    // any other failure (here an exception that is not an I/O one) is recorded as outcome unknown, never thrown
    @Test
    void unexpected_failure_should_be_a_failure_with_unknown_outcome() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(request -> {
            throw new IllegalStateException("unexpected");
        });

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Failure(null,
                EnforcementGatewayClient.OUTCOME_UNKNOWN_ERROR + ": IllegalStateException", FailureKind.OUTCOME_UNKNOWN));
    }

    @Test
    void connection_refused_should_be_a_failure_that_was_not_sent() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withException(new ConnectException("Connection refused")));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(null, "NOT_SENT – enforcement gateway unreachable", FailureKind.NOT_DELIVERED));
    }

    @Test
    void unparsable_2xx_body_should_still_be_a_success_with_raw_body() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Success(null, "not json", 200));
    }

    @Test
    void empty_2xx_body_should_still_be_a_success() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess());

        assertThat(client.submit(minimumRequest())).isInstanceOfSatisfying(GatewayResult.Success.class,
                s -> assertThat(s.response()).isNull());
    }

    // only a 2xx is a success (contract, R24); the JDK client doesn't follow redirects, so a 3xx arrives here
    @Test
    void redirect_should_be_a_failure_with_unknown_outcome() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(FOUND).header("Location", "https://elsewhere/hearingResulted"));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(302, "ERROR – outcome at GOB unknown: HTTP 302", FailureKind.OUTCOME_UNKNOWN));
    }

    // TEMP DIAGNOSTICS: an error response logs the status, url, codes, the gateway's message and Libra's errorDescription,
    // and a stack trace whose message carries no response body; the stored detail still keeps the codes only
    @Test
    void error_response_should_log_url_message_and_error_description(final CapturedOutput output) {
        final String body = "{\"error\":\"LIBRA_CALL_FAILED\",\"message\":\"Libra hearing-result call failed with HTTP 404\","
                + "\"details\":{\"libraStatus\":404,\"errorCode\":\"E404\",\"errorDescription\":\"No GoB enforcement record\"}}";
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON).body(body));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(502, "error=LIBRA_CALL_FAILED; libraStatus=404; errorCode=E404", FailureKind.OUTCOME_UNKNOWN));
        assertThat(withoutTempDiagnostics(output.getAll()))
                .contains("HTTP 502 Bad Gateway (url=" + BASE_URL + "/hearingResulted")
                .contains("errorCode=E404")
                .contains("message=Libra hearing-result call failed with HTTP 404; errorDescription=No GoB enforcement record")
                .contains("at uk.gov.hmcts.cp.client.EnforcementGatewayClient.submit");
    }

    // TEMP DIAGNOSTICS: a transport failure logs the url, the root cause and a stack trace
    @Test
    void transport_failure_should_log_url_and_root_cause(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withException(new ConnectException("Connection refused")));

        client.submit(minimumRequest());

        assertThat(withoutTempDiagnostics(output.getAll()))
                .contains("url=" + BASE_URL + "/hearingResulted")
                .contains("ResourceAccessException")
                .contains("rootCause=java.net.ConnectException: Connection refused")
                .contains("at uk.gov.hmcts.cp.client.EnforcementGatewayClient.submit");
    }

    // TEMP DIAGNOSTICS: a 3xx logs the status and the Location it pointed to
    @Test
    void redirect_should_log_status_and_location(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(FOUND).header("Location", "https://elsewhere/hearingResulted"));

        client.submit(minimumRequest());

        assertThat(withoutTempDiagnostics(output.getAll())).contains("HTTP 302 (not followed; url=" + BASE_URL + "/hearingResulted, location=https://elsewhere/hearingResulted)");
    }

    // ---- Feature 007: confirmHearing (POST /confirmedHearing), research R9: never throws, logs caseUrn and status or
    // exception class only, never a body, and nothing through TEMP DIAGNOSTICS ----

    private static final String CONFIRMED_URL = BASE_URL + EnforcementHearingApi.PATH_POST_CONFIRMED_HEARING;

    private static ConfirmedHearing confirmation() {
        return new ConfirmedHearing().caseUrn("12GD3456789").courtHearingLocation("B01LY01")
                .dateOfHearing(LocalDate.of(2026, 7, 15)).timeOfHearing("10:00");
    }

    @Test
    void confirm_hearing_should_post_the_four_fields_as_json_and_succeed_on_200(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY01","dateOfHearing":"2026-07-15","timeOfHearing":"10:00"}""", org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withStatus(org.springframework.http.HttpStatus.OK));

        assertThat(client.confirmHearing(confirmation())).isInstanceOf(GatewayResult.Success.class);
        server.verify();
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing accepted for caseUrn 12GD3456789 (HTTP 200)");
        assertThat(onlyTempDiagnostics(output.getAll())).isEmpty();
    }

    @Test
    // feature 008 (T061): 502 (Libra's answer was not usable) is outcome unknown
    void confirm_hearing_should_be_outcome_unknown_on_502_and_log_the_status_not_the_body(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"LIBRA_CALL_FAILED\",\"message\":\"defendant Edward Harrison\"}"));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(502, "HTTP 502", FailureKind.OUTCOME_UNKNOWN));
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing failed for caseUrn 12GD3456789 with HTTP 502")
                .doesNotContain("Edward").doesNotContain("LIBRA_CALL_FAILED");
        assertThat(onlyTempDiagnostics(output.getAll())).isEmpty();
    }

    @Test
    void confirm_hearing_should_be_rejected_on_400(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(BAD_REQUEST).body("caseUrn E012345678 invalid"));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(400, "HTTP 400", FailureKind.REJECTED));
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing failed for caseUrn 12GD3456789 with HTTP 400")
                .doesNotContain("E012345678 invalid");
    }

    @Test
    // feature 008: never sent (connection refused) is not delivered
    void confirm_hearing_should_be_not_delivered_when_never_sent_and_log_the_exception_class_only(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withException(new ConnectException("Connection refused")));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(null,
                EnforcementGatewayClient.NOT_SENT_UNREACHABLE, FailureKind.NOT_DELIVERED));
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing gave no response for caseUrn 12GD3456789: "
                        + "ResourceAccessException (not sent)")
                .doesNotContain("Connection refused")
                .doesNotContain("at uk.gov.hmcts.cp.client.EnforcementGatewayClient.confirmHearing");
        assertThat(onlyTempDiagnostics(output.getAll())).isEmpty();
    }

    // a 3xx is not followed and is a failure, as the gateway's LibraClient treated it
    @Test
    void confirm_hearing_should_be_outcome_unknown_on_a_redirect(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(FOUND).header("Location", "https://elsewhere/confirmedHearing"));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(302, "HTTP 302", FailureKind.OUTCOME_UNKNOWN));
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing failed for caseUrn 12GD3456789 with HTTP 302");
    }

    // accepted on any 2xx, as the gateway's LibraClient (APIM may answer 202)
    @Test
    void confirm_hearing_should_succeed_on_202(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(org.springframework.http.HttpStatus.ACCEPTED));

        assertThat(client.confirmHearing(confirmation())).isInstanceOf(GatewayResult.Success.class);
        assertThat(output.getAll()).contains("Enforcement gateway confirmedHearing accepted for caseUrn 12GD3456789 (HTTP 202)");
    }

    // ---- Feature 008 (CIMD-4635, contracts/gateway-failure-responses.md; tasks T022): the kind of every answer ----

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"400, REJECTED", "422, REJECTED", "504, OUTCOME_UNKNOWN",
        "502, OUTCOME_UNKNOWN", "500, OUTCOME_UNKNOWN", "404, OUTCOME_UNKNOWN"})
    void each_gateway_status_should_have_its_failure_kind(final int status, final FailureKind kind) {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.valueOf(status)).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"X\"}"));

        assertThat(client.submit(minimumRequest())).isInstanceOfSatisfying(GatewayResult.Failure.class,
                failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    // ---- Feature 008 (CIMD-4635, research R8; tasks T061): the failure kind of a confirmation ----

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"422,REJECTED", "504,OUTCOME_UNKNOWN", "500,OUTCOME_UNKNOWN", "503,OUTCOME_UNKNOWN"})
    void confirm_hearing_failure_kind_should_follow_the_gateway_status(final int status, final FailureKind kind) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(org.springframework.http.HttpStatusCode.valueOf(status)));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(status, "HTTP " + status, kind));
    }

    // Tech Lead review (2026-12-23): a failed TLS handshake ends before any request byte is sent, as in the gateway's
    // LibraCallException; any other TLS failure can come after sending and stays outcome unknown
    @Test
    void a_failed_tls_handshake_should_be_not_delivered() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withException(new java.io.IOException(new javax.net.ssl.SSLHandshakeException("handshake failed"))));

        assertThat(client.submit(minimumRequest()))
                .isEqualTo(new GatewayResult.Failure(null, EnforcementGatewayClient.NOT_SENT_UNREACHABLE, FailureKind.NOT_DELIVERED));
    }

    @Test
    void confirm_hearing_should_be_not_delivered_when_the_tls_handshake_fails() {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withException(new javax.net.ssl.SSLHandshakeException("handshake failed")));

        assertThat(client.confirmHearing(confirmation()))
                .isEqualTo(new GatewayResult.Failure(null, EnforcementGatewayClient.NOT_SENT_UNREACHABLE, FailureKind.NOT_DELIVERED));
    }

    @Test
    void any_other_tls_failure_should_be_outcome_unknown() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withException(new javax.net.ssl.SSLException("connection closed while reading")));
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withException(new javax.net.ssl.SSLException("connection closed while reading")));

        assertThat(client.submit(minimumRequest())).isEqualTo(new GatewayResult.Failure(null,
                EnforcementGatewayClient.OUTCOME_UNKNOWN_TIMEOUT, FailureKind.OUTCOME_UNKNOWN));
        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(null,
                EnforcementGatewayClient.OUTCOME_UNKNOWN_TIMEOUT, FailureKind.OUTCOME_UNKNOWN));
    }

    // a timeout after sending: Libra may have it
    @Test
    void confirm_hearing_should_be_outcome_unknown_on_a_read_timeout() {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(null,
                EnforcementGatewayClient.OUTCOME_UNKNOWN_TIMEOUT, FailureKind.OUTCOME_UNKNOWN));
    }

    // anything unexpected (never thrown out of the client): outcome unknown, the class name only in the log
    @Test
    void confirm_hearing_should_be_outcome_unknown_on_an_unexpected_failure(final CapturedOutput output) {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(request -> {
            throw new IllegalStateException("defendant Edward Harrison");
        });

        assertThat(client.confirmHearing(confirmation())).isInstanceOfSatisfying(GatewayResult.Failure.class,
                failure -> assertThat(failure.kind()).isEqualTo(FailureKind.OUTCOME_UNKNOWN));
        assertThat(output.getAll()).contains("confirmedHearing failed for caseUrn 12GD3456789: IllegalStateException").doesNotContain("Edward");
    }

    // ---- feature 008 review (decision 2026-12-22): a 503 is "not delivered" only when nothing was forwarded ----

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"error\":\"LIBRA_NOT_DELIVERED\",\"details\":{\"libraStatus\":null}} | NOT_DELIVERED",
        "{\"error\":\"ENFORCEMENT_DISABLED\"}                                     | NOT_DELIVERED",
        "no healthy upstream                                                         | NOT_DELIVERED",
        "upstream connect error or disconnect/reset before headers. reset reason: connection termination | OUTCOME_UNKNOWN",
        "{\"error\":\"SOMETHING_ELSE\"}                                           | OUTCOME_UNKNOWN",
        "not json                                                                    | OUTCOME_UNKNOWN"})
    void a_503_should_be_not_delivered_only_when_nothing_was_forwarded(final String body, final FailureKind kind) {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE).body(body));

        assertThat(client.submit(minimumRequest())).isInstanceOfSatisfying(GatewayResult.Failure.class,
                failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    @Test
    void a_503_of_the_gateway_to_a_confirmation_should_be_not_delivered() {
        server.expect(requestTo(CONFIRMED_URL)).andRespond(withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"LIBRA_NOT_DELIVERED\"}"));

        assertThat(client.confirmHearing(confirmation())).isEqualTo(new GatewayResult.Failure(503, "HTTP 503", FailureKind.NOT_DELIVERED));
    }

    @Test
    void a_503_without_a_body_should_be_outcome_unknown() {
        assertThat(EnforcementGatewayClient.kindOf(503, null)).isEqualTo(FailureKind.OUTCOME_UNKNOWN);
        assertThat(EnforcementGatewayClient.kindOf(503, " ")).isEqualTo(FailureKind.OUTCOME_UNKNOWN);
    }
}
