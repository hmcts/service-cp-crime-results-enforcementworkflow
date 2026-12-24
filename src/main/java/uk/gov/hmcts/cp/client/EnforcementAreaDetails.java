package uk.gov.hmcts.cp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The fields this service reads from reference data's {@code referencedata.query.enforcement-area.v2} response when
 * looked up by {@code accountDivisionCode} (CIMD-4831): the enforcement area's contact email and phone, its postal
 * address and its payment-queries address (each with a Welsh variant), published on
 * {@code public.enforcementworkflow.enforcement-nows-data-ready} as {@code enforcementAreaDetails} and rendered by
 * hearing-nows as {@code nowContent.enforcementFinancialOrderDetails.enforcementAreaDetails}. The same lookup also
 * answers the feature 005 (CIMD-4543) enforcement-team-inbox resolution: {@link #email()} is the team's address -
 * there is no separate {@code teamEmail} field in reference data.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EnforcementAreaDetails(String email, String phone, String address1, String address2, String address3,
                                     String address4, String address5, String postcode, String addressLine1Welsh,
                                     String addressLine2Welsh, String addressLine3Welsh, String addressLine4Welsh,
                                     String addressLine5Welsh, String paymentQueriesAddress1, String paymentQueriesAddress2,
                                     String paymentQueriesAddress3, String paymentQueriesAddress4, String paymentQueriesAddress5,
                                     String paymentQueriesPostcode, String paymentQueriesAddress1Welsh,
                                     String paymentQueriesAddress2Welsh, String paymentQueriesAddress3Welsh,
                                     String paymentQueriesAddress4Welsh, String paymentQueriesAddress5Welsh) {
}
