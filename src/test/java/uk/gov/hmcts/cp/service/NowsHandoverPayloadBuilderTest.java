package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.client.EnforcementAreaDetails;
import uk.gov.hmcts.cp.service.NowsHandoverPayloadBuilder.NowRequest;
import uk.gov.hmcts.cp.support.GobDataEventContract;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 003 (FR-012, research R12): the GOB data event payload, GOB data verbatim, valid against hearing-nows' schema. */
class NowsHandoverPayloadBuilderTest {

    private static final UUID HEARING_ID = UUID.fromString("04180ff1-99b0-40b7-9929-ca05bdc767d8");
    private static final UUID MASTER_DEFENDANT_ID = UUID.fromString("5a7d2c91-6e3b-4f0a-8c4d-2b9e1f6a3d70");
    private static final List<NowRequest> NOWS = List.of(
            new NowRequest(UUID.fromString("1d2c3b4a-0000-4000-8000-0000000000a1"), MASTER_DEFENDANT_ID),
            new NowRequest(UUID.fromString("1d2c3b4a-0000-4000-8000-0000000000a2"), MASTER_DEFENDANT_ID));
    // GOB's own number formatting must come through untouched (feature 002 research R10)
    private static final String REPLY = """
            {"caseUrn":"E012345678","nowsDataItems":{"accountBalance":125.50,"accountNumber":"26000123A"}}""";

    private final NowsHandoverPayloadBuilder builder = new NowsHandoverPayloadBuilder();

    @Test
    void payload_should_carry_request_ids_account_number_and_gob_data_verbatim() {
        final JsonNode items = NowsHandoverPayloadBuilder.nowsDataItemsOf(REPLY).orElseThrow();

        final ObjectNode payload = builder.build(HEARING_ID, NOWS, "26000123A", 26, null, items, false, Instant.parse("2026-05-03T14:30:00Z"));

        final String json = NowsHandoverPayloadBuilder.write(payload);
        assertThat(payload.path("hearingId").asString()).isEqualTo(HEARING_ID.toString());
        assertThat(payload.path("nows").get(1).path("requestId").asString()).isEqualTo("1d2c3b4a-0000-4000-8000-0000000000a2");
        assertThat(payload.path("nows").get(0).path("masterDefendantId").asString()).isEqualTo(MASTER_DEFENDANT_ID.toString());
        assertThat(payload.path("accountNumber").asString()).isEqualTo("26000123A");
        assertThat(payload.path("accountingDivisionCode").asInt()).isEqualTo(26);
        assertThat(payload.path("gobDataReused").asBoolean()).isFalse();
        assertThat(payload.path("sharedTime").asString()).isEqualTo("2026-05-03T14:30:00Z");
        assertThat(json).contains("\"nowsDataItems\":{\"accountBalance\":125.50,\"accountNumber\":\"26000123A\"}");
        assertThat(GobDataEventContract.violations(json)).isEmpty();
    }

    @Test
    void reply_without_nows_data_items_should_publish_an_empty_object() {
        final JsonNode items = NowsHandoverPayloadBuilder.nowsDataItemsOf("{\"caseUrn\":\"E012345678\"}").orElseThrow();

        final ObjectNode payload = builder.build(HEARING_ID, NOWS, "26000123A", null, null, items, true, null);

        assertThat(payload.path("nowsDataItems").isEmpty()).isTrue();
        assertThat(payload.has("sharedTime")).isFalse();
        // CIMD-4640: no enforcement area found, so no accounting division code
        assertThat(payload.has("accountingDivisionCode")).isFalse();
        // CIMD-4831: no division code, so no enforcement area details either
        assertThat(payload.has("enforcementAreaDetails")).isFalse();
        assertThat(GobDataEventContract.violations(NowsHandoverPayloadBuilder.write(payload))).isEmpty();
    }

    // CIMD-4831: the enforcement area's contact/address details, nested as hearing-nows renders them
    @Test
    void payload_should_nest_enforcement_area_details_when_reference_data_had_them() {
        final JsonNode items = NowsHandoverPayloadBuilder.nowsDataItemsOf(REPLY).orElseThrow();
        final EnforcementAreaDetails area = new EnforcementAreaDetails("team@example.gov.uk", "020 7946 0000",
                "LCCC Enforcement Unit", "P.O. Box 31089", "London", null, null, "SW1P 3WT", null, null, null, null, null,
                "Payments Team", "P.O. Box 31090", "London", null, null, "SW1P 3WU", null, null, null, null, null);

        final ObjectNode payload = builder.build(HEARING_ID, NOWS, "26000123A", 26, area, items, false,
                Instant.parse("2026-05-03T14:30:00Z"));

        final JsonNode details = payload.path("enforcementAreaDetails");
        assertThat(details.path("email").asString()).isEqualTo("team@example.gov.uk");
        assertThat(details.path("phone").asString()).isEqualTo("020 7946 0000");
        assertThat(details.path("address").path("address1").asString()).isEqualTo("LCCC Enforcement Unit");
        assertThat(details.path("address").path("postcode").asString()).isEqualTo("SW1P 3WT");
        assertThat(details.path("address").has("address4")).isFalse();
        assertThat(details.path("paymentQueriesAddress").path("paymentQueriesAddress1").asString()).isEqualTo("Payments Team");
        assertThat(details.path("paymentQueriesAddress").path("paymentQueriesPostcode").asString()).isEqualTo("SW1P 3WU");
        assertThat(GobDataEventContract.violations(NowsHandoverPayloadBuilder.write(payload))).isEmpty();
    }

    // CIMD-4831: an enforcement area reference data had nothing usable for (blank/absent fields throughout) publishes
    // neither enforcementAreaDetails nor its empty sub-objects
    @Test
    void payload_should_omit_enforcement_area_details_entirely_when_reference_data_had_no_usable_fields() {
        final JsonNode items = NowsHandoverPayloadBuilder.nowsDataItemsOf(REPLY).orElseThrow();
        final EnforcementAreaDetails blank = new EnforcementAreaDetails(null, " ", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        final ObjectNode payload = builder.build(HEARING_ID, NOWS, "26000123A", 26, blank, items, false,
                Instant.parse("2026-05-03T14:30:00Z"));

        assertThat(payload.has("enforcementAreaDetails")).isFalse();
        assertThat(GobDataEventContract.violations(NowsHandoverPayloadBuilder.write(payload))).isEmpty();
    }

    @Test
    void reply_with_null_nows_data_items_should_publish_an_empty_object() {
        assertThat(NowsHandoverPayloadBuilder.nowsDataItemsOf("{\"nowsDataItems\":null}").orElseThrow().isEmpty()).isTrue();
    }

    @Test
    void blank_reply_should_have_nothing_to_publish() {
        assertThat(NowsHandoverPayloadBuilder.nowsDataItemsOf("  ")).isEmpty();
    }

    @Test
    void reply_that_is_not_a_json_object_should_have_nothing_to_publish() {
        assertThat(NowsHandoverPayloadBuilder.nowsDataItemsOf("not json")).isEmpty();
        assertThat(NowsHandoverPayloadBuilder.nowsDataItemsOf("\"a json string\"")).isEmpty();
        assertThat(NowsHandoverPayloadBuilder.nowsDataItemsOf(null)).isEmpty();
    }

    @Test
    void contract_should_reject_a_payload_without_request_ids() {
        assertThat(GobDataEventContract.violations("""
                {"hearingId":"04180ff1-99b0-40b7-9929-ca05bdc767d8","nows":[],"accountNumber":"26000123A",\
                "gobDataReused":false,"nowsDataItems":{}}""")).isNotEmpty();
    }
}
