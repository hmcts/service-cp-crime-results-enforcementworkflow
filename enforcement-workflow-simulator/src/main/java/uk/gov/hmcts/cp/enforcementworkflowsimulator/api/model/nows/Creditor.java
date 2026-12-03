package uk.gov.hmcts.cp.enforcementworkflowsimulator.api.model.nows;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Schema component {@code Creditor} in libra-gateway-hearing-events-v0.8.0.yml (CIMD-4689). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Creditor(
        String creditorName,
        CreditorAddress creditorAddress,
        Integer creditorSortCode,
        Integer creditorBankAccountNumber,
        String creditorBankAccountReference) {
}
