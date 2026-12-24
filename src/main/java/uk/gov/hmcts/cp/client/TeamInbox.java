package uk.gov.hmcts.cp.client;

/**
 * The resolved team inbox for a Division Code (feature 005, FR-003): the enforcement area's own {@code email}
 * (CIMD-4831), read via {@link EnforcementAreaClient#findTeamInbox}. {@code area} is always computed locally from the
 * Confiscation Division Code set, never from reference data.
 */
public record TeamInbox(String teamEmail) {
}
