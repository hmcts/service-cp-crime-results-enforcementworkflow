package uk.gov.hmcts.cp.enforcementworkflowsimulator.api.model.nows;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Schema component {@code Imposition} in libra-gateway-hearing-events-v0.6.0.yml.
 *
 * <p>{@code creditor} was left out while no field label mapped into it; since CIMD-4689 the simulator returns every
 * property of a requested entity, so it is here too.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Imposition(
        String impositionCode,
        String impositionType,
        String impositionText,
        String cymraeg_impositionText,
        BigDecimal amountImposed,
        BigDecimal amountPaid,
        BigDecimal impositionBalance,
        Creditor creditor) {
}
