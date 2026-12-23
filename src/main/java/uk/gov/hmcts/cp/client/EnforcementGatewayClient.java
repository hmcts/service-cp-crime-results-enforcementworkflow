package uk.gov.hmcts.cp.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import uk.gov.hmcts.cp.config.ClientProperties;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import uk.gov.hmcts.cp.config.PayloadJson;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.openapi.api.EnforcementHearingApi;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.openapi.model.HearingResultedResponse;
import uk.gov.hmcts.cp.diagnostics.TempPayloadLog;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import javax.net.ssl.SSLHandshakeException;

/**
 * Calls the enforcement gateway's {@code POST /hearingResulted} (contracts/gateway-post-hearing-resulted.md).
 * The gateway forwards to APIM/Libra and returns Libra's body unchanged. This client never throws: every
 * outcome is a {@link GatewayResult}. It uses the gateway builder (connect 5s / read 50s), which gives up
 * after the gateway's own 45s budget (research.md R20).
 * <ul>
 *   <li>Connection not established (refused, connect timeout, unknown host) means nothing was sent:
 *       {@value #NOT_SENT_UNREACHABLE}.</li>
 *   <li>A failure after the request may have left means the outcome at GOB is unknown:
 *       {@value #OUTCOME_UNKNOWN_TIMEOUT}.</li>
 *   <li>A 2xx whose body can't be parsed is still a success. GOB accepted it, and the raw body is kept.</li>
 *   <li>A 3xx is not followed, and is a failure with an unknown outcome: {@value #OUTCOME_UNKNOWN_ERROR}.</li>
 *   <li>Error bodies are reduced to the gateway/Libra codes. Libra's free-text {@code errorDescription} is
 *       not kept, because it may echo payload values (PII).</li>
 * </ul>
 * Only the outcome is logged. TEMP DIAGNOSTICS (test environments only, to be removed before release to higher
 * environments): failures also log the url, the exception message, root cause and stack trace, and for an error
 * response the gateway's message and Libra's errorDescription (log only, never stored); see {@link TempDiagnostics}.
 * <p>
 * Feature 007: {@link #confirmHearing} calls the gateway's {@code POST /confirmedHearing} for the hearing confirmed flow,
 * moved from the gateway's {@code LibraClient.confirmHearing} (research R9): it never throws and logs the caseUrn with
 * the status or the exception class only, never a body; since feature 008 it returns a {@link GatewayResult} with the
 * failure kind. It adds no TEMP DIAGNOSTICS logging.
 */
@Slf4j
@Component
public class EnforcementGatewayClient {

    public static final String OUTCOME_UNKNOWN_TIMEOUT = "TIMEOUT – outcome at GOB unknown";
    public static final String NOT_SENT_UNREACHABLE = "NOT_SENT – enforcement gateway unreachable";
    public static final String OUTCOME_UNKNOWN_ERROR = "ERROR – outcome at GOB unknown";

    private static final int HTTP_SERVICE_UNAVAILABLE = 503;
    /** The gateway's own 503 error codes: nothing was forwarded to Libra (contracts/gateway-failure-responses.md). */
    private static final java.util.Set<String> GATEWAY_NOT_FORWARDED = java.util.Set.of("LIBRA_NOT_DELIVERED", "ENFORCEMENT_DISABLED");
    /** Envoy's (Istio's) body when it has no gateway pod to send the request to. */
    private static final String MESH_NO_HEALTHY_UPSTREAM = "no healthy upstream";

    private final RestClient restClient;
    // TEMP DIAGNOSTICS: kept only to log the url on failures
    private final String url;

    public EnforcementGatewayClient(@Qualifier("enforcementGatewayRestClientBuilder") final RestClient.Builder restClientBuilder,
                                    final ClientProperties properties) {
        final String baseUrl = properties.getEnforcementGateway().getBaseUrl();
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.url = baseUrl + EnforcementHearingApi.PATH_POST_HEARING_RESULTED;
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException") // the contract of this client is "never throws"
    public GatewayResult submit(final HearingResultedRequest request) {
        GatewayResult result;
        // TEMP DIAGNOSTICS: the full request sent to GOB through the gateway
        TempPayloadLog.info("Enforcement gateway request for caseUrn {}: POST {}, payload={}", request.getCaseUrn(), url,
                TempPayloadLog.json(request));
        try {
            final ResponseEntity<String> response = restClient.post()
                    .uri(EnforcementHearingApi.PATH_POST_HEARING_RESULTED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(PayloadJson.MAPPER.writeValueAsString(request))
                    .retrieve()
                    .toEntity(String.class);
            final int status = response.getStatusCode().value();
            // TEMP DIAGNOSTICS: the full answer (GOB's reply)
            TempPayloadLog.info("Enforcement gateway response for caseUrn {}: HTTP {}, body={}", request.getCaseUrn(), status,
                    response.getBody());
            // only a 2xx is a success; a 3xx (not followed) means the gateway may never have seen it
            if (response.getStatusCode().is2xxSuccessful()) {
                result = new GatewayResult.Success(parse(response.getBody()), response.getBody(), status);
            } else {
                // TEMP DIAGNOSTICS: a 3xx was not logged at all - log the status and where it pointed
                log.warn("Enforcement gateway answered caseUrn {} with HTTP {} (not followed; url={}, location={})",
                        request.getCaseUrn(), status, url, response.getHeaders().getLocation());
                result = new GatewayResult.Failure(status, OUTCOME_UNKNOWN_ERROR + ": HTTP " + status, FailureKind.OUTCOME_UNKNOWN);
            }
        } catch (RestClientResponseException e) {
            final String summary = summarise(e.getResponseBodyAsString());
            // TEMP DIAGNOSTICS: the gateway's full error body
            TempPayloadLog.error("Enforcement gateway rejected caseUrn {}: HTTP {} {}, body={}", request.getCaseUrn(),
                    e.getStatusCode().value(), e.getStatusText(), e.getResponseBodyAsString(), e);
            result = new GatewayResult.Failure(e.getStatusCode().value(), summary, kindOf(e.getStatusCode().value(), e.getResponseBodyAsString()));
            // TEMP DIAGNOSTICS: the gateway's error was not logged here (only recorded as codes) - log the status, url,
            // the gateway's message and Libra's errorDescription, plus a stack trace without the response body
            log.warn("Enforcement gateway rejected caseUrn {}: HTTP {} {} (url={}, contentType={}, {}; {})",
                    request.getCaseUrn(), e.getStatusCode().value(), e.getStatusText(), url, TempDiagnostics.contentType(e),
                    summary, errorDescriptions(e.getResponseBodyAsString()), TempDiagnostics.withoutResponseBody(e));
        } catch (ResourceAccessException e) {
            final boolean notSent = notSent(e);
            // TEMP DIAGNOSTICS: url, message, root cause and stack trace added
            final Throwable rootCause = TempDiagnostics.rootCause(e);
            log.warn("Enforcement gateway gave no response for caseUrn {}: {} ({}) - {} (url={}, rootCause={}: {})",
                    request.getCaseUrn(), e.getClass().getSimpleName(), notSent ? "not sent" : "outcome unknown",
                    e.getMessage(), url, rootCause.getClass().getName(), rootCause.getMessage(), e);
            result = new GatewayResult.Failure(null, notSent ? NOT_SENT_UNREACHABLE : OUTCOME_UNKNOWN_TIMEOUT,
                    notSent ? FailureKind.NOT_DELIVERED : FailureKind.OUTCOME_UNKNOWN);
        } catch (RuntimeException e) { // other RestClientException subtypes, JSON writing, anything unexpected
            // TEMP DIAGNOSTICS: url, message, root cause and stack trace added
            final Throwable rootCause = TempDiagnostics.rootCause(e);
            log.warn("Enforcement gateway call failed for caseUrn {}: {} - {} (url={}, rootCause={}: {})",
                    request.getCaseUrn(), e.getClass().getSimpleName(), e.getMessage(), url,
                    rootCause.getClass().getName(), rootCause.getMessage(), e);
            result = new GatewayResult.Failure(null, OUTCOME_UNKNOWN_ERROR + ": " + e.getClass().getSimpleName(),
                    FailureKind.OUTCOME_UNKNOWN);
        }
        return result;
    }

    /**
     * The failure kind of an error answer, from its status and body. A 503 is "not delivered" only when it is the
     * gateway's own ({@code error} {@code LIBRA_NOT_DELIVERED} or {@code ENFORCEMENT_DISABLED}) or the service mesh's
     * "no healthy upstream" (no gateway pod to receive it); any other 503 (e.g. the mesh's reset after the request reached
     * the gateway) may have been forwarded to Libra, so it is outcome unknown (feature 008 review, developer decision
     * 2026-12-22). Other statuses: {@link #kindOfStatus}.
     */
    /* default */ static FailureKind kindOf(final int status, final String body) {
        final FailureKind kind;
        if (status == HTTP_SERVICE_UNAVAILABLE) {
            kind = certainlyNotForwarded(body) ? FailureKind.NOT_DELIVERED : FailureKind.OUTCOME_UNKNOWN;
        } else {
            kind = kindOfStatus(status);
        }
        return kind;
    }

    private static boolean certainlyNotForwarded(final String body) {
        boolean notForwarded = body != null && body.contains(MESH_NO_HEALTHY_UPSTREAM);
        if (!notForwarded && body != null && !body.isBlank()) {
            try {
                notForwarded = GATEWAY_NOT_FORWARDED.contains(PayloadJson.MAPPER.readTree(body).path("error").asString(""));
            } catch (JacksonException | IllegalArgumentException e) {
                notForwarded = false;
            }
        }
        return notForwarded;
    }

    /**
     * The failure kind of a gateway answer other than 503 (feature 008, CIMD-4635, contracts/gateway-failure-responses.md;
     * a 503 is decided by {@link #kindOf} from its body): 400 and 422 rejected, anything else (504, 502, an unexpected
     * status) outcome unknown.
     */
    /* default */ static FailureKind kindOfStatus(final int status) {
        return switch (status) {
            case 400, 422 -> FailureKind.REJECTED;
            default -> FailureKind.OUTCOME_UNKNOWN;
        };
    }

    /**
     * Sends one hearing confirmation to the gateway, which forwards it unchanged to APIM/Libra. Never throws. Since
     * feature 008 (research R8, R3) the answer is a {@link GatewayResult} with the failure kind, mapped as for
     * {@link #submit}: 503 or never sent → not delivered; 400/422 → rejected; anything else, a 3xx or no answer after
     * sending → outcome unknown. Logs the caseUrn with the status or the exception class only, never a body.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // the contract of this client is "never throws"
    public GatewayResult confirmHearing(final ConfirmedHearing confirmedHearing) {
        GatewayResult result;
        try {
            final ResponseEntity<Void> reply = restClient.post()
                    .uri(EnforcementHearingApi.PATH_POST_CONFIRMED_HEARING)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(PayloadJson.MAPPER.writeValueAsString(confirmedHearing))
                    .retrieve()
                    .toBodilessEntity();
            final int status = reply.getStatusCode().value();
            if (reply.getStatusCode().is2xxSuccessful()) {
                log.info("Enforcement gateway confirmedHearing accepted for caseUrn {} (HTTP {})", confirmedHearing.getCaseUrn(), status);
                result = new GatewayResult.Success(null, null, status);
            } else {
                log.error("Enforcement gateway confirmedHearing failed for caseUrn {} with HTTP {}", confirmedHearing.getCaseUrn(), status);
                result = new GatewayResult.Failure(status, "HTTP " + status, FailureKind.OUTCOME_UNKNOWN);
            }
        } catch (final RestClientResponseException e) {
            // status only: the error body can echo payload values (constitution IV)
            final int status = e.getStatusCode().value();
            log.error("Enforcement gateway confirmedHearing failed for caseUrn {} with HTTP {}", confirmedHearing.getCaseUrn(), status);
            result = new GatewayResult.Failure(status, "HTTP " + status, kindOf(status, e.getResponseBodyAsString()));
        } catch (final ResourceAccessException e) {
            final boolean notSent = notSent(e);
            log.error("Enforcement gateway confirmedHearing gave no response for caseUrn {}: {} ({})", confirmedHearing.getCaseUrn(),
                    e.getClass().getSimpleName(), notSent ? "not sent" : "outcome unknown");
            result = new GatewayResult.Failure(null, notSent ? NOT_SENT_UNREACHABLE : OUTCOME_UNKNOWN_TIMEOUT,
                    notSent ? FailureKind.NOT_DELIVERED : FailureKind.OUTCOME_UNKNOWN);
        } catch (final RuntimeException e) {
            log.error("Enforcement gateway confirmedHearing failed for caseUrn {}: {}", confirmedHearing.getCaseUrn(),
                    e.getClass().getSimpleName());
            result = new GatewayResult.Failure(null, OUTCOME_UNKNOWN_ERROR + ": " + e.getClass().getSimpleName(), FailureKind.OUTCOME_UNKNOWN);
        }
        return result;
    }

    /** Null when the 2xx body is empty or not a HearingResultedResponse; the raw body is still stored. */
    private static HearingResultedResponse parse(final String body) {
        HearingResultedResponse response = null;
        if (body != null && !body.isBlank()) {
            try {
                response = PayloadJson.MAPPER.readValue(body, HearingResultedResponse.class);
            } catch (JacksonException e) {
                // TEMP DIAGNOSTICS: the parser's own message added (getOriginalMessage: without the body excerpt)
                log.warn("Enforcement gateway 2xx body could not be parsed as HearingResultedResponse: {} - {}",
                        e.getClass().getSimpleName(), e.getOriginalMessage());
            }
        }
        return response;
    }

    /** Gateway ErrorResponse reduced to codes: {@code error}, {@code details.libraStatus}, {@code details.errorCode}. */
    private static String summarise(final String body) {
        String summary;
        try {
            final JsonNode json = PayloadJson.MAPPER.readTree(body);
            final JsonNode details = json.path("details");
            summary = "error=" + json.path("error").asString("") + "; libraStatus=" + details.path("libraStatus").asString("")
                    + "; errorCode=" + details.path("errorCode").asString("");
        } catch (JacksonException | IllegalArgumentException e) {
            summary = "non-JSON error body omitted";
        }
        return summary;
    }

    /**
     * TEMP DIAGNOSTICS: the gateway's {@code message} and Libra's {@code details.errorDescription}, for the log only.
     * They are never stored ({@link #summarise} keeps codes only), because Libra's free text may echo payload values.
     */
    private static String errorDescriptions(final String body) {
        String text;
        try {
            final JsonNode json = PayloadJson.MAPPER.readTree(body);
            text = "message=" + json.path("message").asString("") + "; errorDescription="
                    + json.path("details").path("errorDescription").asString("");
        } catch (JacksonException | IllegalArgumentException e) {
            text = "non-JSON error body";
        }
        return text;
    }

    /**
     * True when the request certainly never left this service: no connection (refused, connect timeout, unknown host) or
     * a TLS handshake that failed (Tech Lead review, 2026-12-23; as the gateway's own {@code LibraCallException}). The
     * handshake ends before any request byte is sent; any other TLS failure can happen after sending and stays outcome
     * unknown.
     */
    private static boolean notSent(final Throwable error) {
        return hasCause(error, ConnectException.class) || hasCause(error, HttpConnectTimeoutException.class)
                || hasCause(error, UnknownHostException.class) || hasCause(error, SSLHandshakeException.class);
    }

    private static boolean hasCause(final Throwable error, final Class<? extends Throwable> type) {
        Throwable current = error;
        boolean found = false;
        while (current != null && !found) {
            found = type.isInstance(current);
            current = current.getCause();
        }
        return found;
    }
}
