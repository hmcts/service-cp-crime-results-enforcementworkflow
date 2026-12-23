package uk.gov.hmcts.cp.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 008 (US5, R11; tasks T073): the failure event contract copy loads and its rules apply. */
class NowsDataFailedEventContractTest {

    private static final String VALID = """
            {"_metadata":{"id":"3b0c2f0e-0000-4000-8000-0000000000e2","name":"public.enforcementworkflow.enforcement-nows-data-failed"},
             "hearingId":"04180ff1-99b0-40b7-9929-ca05bdc767d8",
             "nows":[{"requestId":"1d2c3b4a-0000-4000-8000-0000000000a1","masterDefendantId":"5a7d2c91-6e3b-4f0a-8c4d-2b9e1f6a3d70"}],
             "reasonCode":"PUBLISH_PARKED","failureKind":"NOT_DELIVERED","sharedTime":"2026-05-03T14:30:00.000Z"}""";

    @Test
    void valid_event_should_have_no_violations() {
        assertThat(NowsDataFailedEventContract.violations(VALID)).isEmpty();
    }

    @Test
    void an_unknown_reason_or_kind_or_property_should_be_a_violation() {
        assertThat(NowsDataFailedEventContract.violations(VALID.replace("PUBLISH_PARKED", "PARKED"))).isNotEmpty();
        assertThat(NowsDataFailedEventContract.violations(VALID.replace("NOT_DELIVERED", "INVALID_RESPONSE"))).isNotEmpty();
        assertThat(NowsDataFailedEventContract.violations(VALID.replace("\"reasonCode\"", "\"caseUrn\":\"x\",\"reasonCode\"")))
                .anySatisfy(message -> assertThat(message).contains("caseUrn"));
        assertThat(NowsDataFailedEventContract.violations(VALID.replaceAll("\"nows\":\\[.*?]", "\"nows\":[]"))).isNotEmpty();
    }
}
