package uk.gov.hmcts.cp.enforcementworkflowsimulator.api.model.nows;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Schema component {@code CreditorAddress} in libra-gateway-hearing-events-v0.8.0.yml (CIMD-4689). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreditorAddress(
        String creditorAddressLine1,
        String creditorAddressLine2,
        String creditorAddressLine3,
        String creditorAddressLine4) {
}
