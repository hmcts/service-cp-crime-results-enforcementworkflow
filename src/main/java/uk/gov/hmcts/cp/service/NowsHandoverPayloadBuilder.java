package uk.gov.hmcts.cp.service;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.client.EnforcementAreaDetails;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Builds the GOB data event payload for hearing-nows (feature 003, research R12). GOB's {@code nowsDataItems} are
 * embedded as the JSON node of GOB's raw reply, unchanged (feature 002 research R10): no field added, removed,
 * renamed or reformatted. The payload holds GOB data and the account number: never logged.
 */
@Component
public class NowsHandoverPayloadBuilder {

    /** Keeps GOB's numbers as written (e.g. {@code 125.50} stays {@code 125.50}): decimals as BigDecimal, written plain. */
    private static final JsonMapper VERBATIM = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .build();

    /**
     * The GOB data event payload (feature 003, contracts/public.enforcementworkflow.enforcement-nows-data-ready.json),
     * without the CPP envelope: the notification's NOWs of the selected defendant, the account number, the enforcement
     * area's accounting division code when one was found (CIMD-4640), its full contact/address details when reference
     * data had them for that division code (CIMD-4831) and GOB's {@code nowsDataItems} verbatim.
     */
    public ObjectNode build(final UUID hearingId, final List<NowRequest> nows, final String accountNumber,
                            final Integer accountingDivisionCode, final EnforcementAreaDetails enforcementAreaDetails,
                            final JsonNode nowsDataItems, final boolean gobDataReused, final Instant sharedTime) {
        final ObjectNode payload = VERBATIM.createObjectNode();
        payload.put("hearingId", hearingId.toString());
        final ArrayNode items = payload.putArray("nows");
        nows.forEach(now -> items.addObject()
                .put("requestId", now.requestId().toString())
                .put("masterDefendantId", now.masterDefendantId().toString()));
        payload.put("accountNumber", accountNumber);
        if (accountingDivisionCode != null) {
            payload.put("accountingDivisionCode", accountingDivisionCode.intValue());
        }
        if (enforcementAreaDetails != null) {
            final ObjectNode details = enforcementAreaDetailsNode(enforcementAreaDetails);
            if (!details.isEmpty()) {
                payload.set("enforcementAreaDetails", details);
            }
        }
        payload.put("gobDataReused", gobDataReused);
        if (sharedTime != null) {
            payload.put("sharedTime", sharedTime.toString());
        }
        payload.set("nowsDataItems", nowsDataItems);
        return payload;
    }

    // CIMD-4831: nests the enforcement area's flat reference-data fields into enforcementAreaDetails.address and
    // .paymentQueriesAddress, as hearing-nows renders them (nowContent.enforcementFinancialOrderDetails.enforcementAreaDetails);
    // a field or sub-object reference data had nothing for is left out, never written null or blank
    private static ObjectNode enforcementAreaDetailsNode(final EnforcementAreaDetails area) {
        final ObjectNode details = VERBATIM.createObjectNode();
        putIfNotBlank(details, "email", area.email());
        putIfNotBlank(details, "phone", area.phone());
        final ObjectNode address = VERBATIM.createObjectNode();
        putIfNotBlank(address, "address1", area.address1());
        putIfNotBlank(address, "address2", area.address2());
        putIfNotBlank(address, "address3", area.address3());
        putIfNotBlank(address, "address4", area.address4());
        putIfNotBlank(address, "address5", area.address5());
        putIfNotBlank(address, "postcode", area.postcode());
        putIfNotBlank(address, "addressLine1Welsh", area.addressLine1Welsh());
        putIfNotBlank(address, "addressLine2Welsh", area.addressLine2Welsh());
        putIfNotBlank(address, "addressLine3Welsh", area.addressLine3Welsh());
        putIfNotBlank(address, "addressLine4Welsh", area.addressLine4Welsh());
        putIfNotBlank(address, "addressLine5Welsh", area.addressLine5Welsh());
        if (!address.isEmpty()) {
            details.set("address", address);
        }
        final ObjectNode paymentQueriesAddress = VERBATIM.createObjectNode();
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress1", area.paymentQueriesAddress1());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress2", area.paymentQueriesAddress2());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress3", area.paymentQueriesAddress3());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress4", area.paymentQueriesAddress4());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress5", area.paymentQueriesAddress5());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesPostcode", area.paymentQueriesPostcode());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress1Welsh", area.paymentQueriesAddress1Welsh());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress2Welsh", area.paymentQueriesAddress2Welsh());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress3Welsh", area.paymentQueriesAddress3Welsh());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress4Welsh", area.paymentQueriesAddress4Welsh());
        putIfNotBlank(paymentQueriesAddress, "paymentQueriesAddress5Welsh", area.paymentQueriesAddress5Welsh());
        if (!paymentQueriesAddress.isEmpty()) {
            details.set("paymentQueriesAddress", paymentQueriesAddress);
        }
        return details;
    }

    private static void putIfNotBlank(final ObjectNode node, final String field, final String value) {
        if (value != null && !value.isBlank()) {
            node.put(field, value);
        }
    }

    /** Writes a payload keeping GOB's numbers as written. */
    public static String write(final JsonNode json) {
        return VERBATIM.writeValueAsString(json);
    }

    /** One enforcement NOW request of the notification. */
    public record NowRequest(UUID requestId, UUID masterDefendantId) {
    }

    /**
     * GOB's {@code nowsDataItems} from a stored or received reply: the node as GOB sent it, an empty object when GOB
     * returned none, or empty when the reply is not a JSON object (nothing to hand over).
     */
    public static Optional<JsonNode> nowsDataItemsOf(final String reply) {
        Optional<JsonNode> items = Optional.empty();
        if (reply != null && !reply.isBlank()) {
            try {
                final JsonNode json = VERBATIM.readTree(reply);
                if (json.isObject()) {
                    final JsonNode node = json.get("nowsDataItems");
                    items = Optional.of(node == null || node.isNull() ? VERBATIM.createObjectNode() : node);
                }
            } catch (JacksonException e) {
                items = Optional.empty();
            }
        }
        return items;
    }
}
