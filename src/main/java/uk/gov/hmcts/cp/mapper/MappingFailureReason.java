package uk.gov.hmcts.cp.mapper;

/** Why a hearing-result submission could not be built. Recorded as MAPPING_FAILED (spec FR-013, "unsendable"). */
public enum MappingFailureReason {
    CASE_URN_INVALID,
    PROSECUTOR_DEFENDANT_ID_MISSING,
    ADDRESS1_MISSING,
    DATE_OF_HEARING_MISSING,
    COURT_HEARING_LOCATION_INVALID,
    /** A required payment terms prompt is missing or blank (feature 004, research R5). */
    PAYMENT_TERMS_INCOMPLETE,
    /** A payment terms value cannot be interpreted, or its prompt references are not configured (R5). */
    PAYMENT_TERMS_UNREADABLE,
    /** Several payment terms results give different blocks (R7, OQ-2 default). */
    PAYMENT_TERMS_CONFLICTING,
    /** A CW/SC result has no captured jail-days duration (CIMD-4253 AC7/"Additional tests": missing-duration-for-cw-sc). */
    JAIL_DAYS_MISSING,
    /** A CW/SC result's captured duration cannot be read: not a recognised {@code <number> <D|W|M|Y>} shape (CIMD-4253). */
    JAIL_DAYS_UNREADABLE,
    /** A CW/SC result's captured duration is zero or negative (CIMD-4253 AC7: must-be-positive-integer). */
    JAIL_DAYS_NOT_POSITIVE,
    /** A CW/SC result's duration converts to more than 99999 days (CIMD-4253 AC7: exceeds-cp-business-rule-N5). */
    JAIL_DAYS_EXCEEDS_LIMIT,
    /** A CW/SC result's duration was captured more than once with disagreeing values: never guessed between. */
    JAIL_DAYS_CONFLICTING,
    /** An Enforcement-group result definition's own direct {@code enforcerCode} value is not a number (CIMD-4256). */
    ENFORCER_CODE_UNREADABLE,
    /** An Enforcement-group result's {@code enforcerCode} prompt was not captured (CIMD-4256 AC4). */
    ENFORCER_CODE_MISSING,
    /** An Enforcement-group result's {@code enforcerCode} prompt was captured more than once with disagreeing values. */
    ENFORCER_CODE_CONFLICTING,
    /** An Enforcement-group result's captured {@code enforcerCode} value matches no element of its fixed list (CIMD-4256 AC5). */
    ENFORCER_CODE_NOT_IN_LOOKUP,
    /** A TFOOUT result's destination-court name/address/postcode prompts were not all captured (CIMD-4254). */
    TRANSFER_LJA_CODE_MISSING,
    /** A TFOOUT result's captured destination-court details match no - or more than one - reference-data organisation unit (CIMD-4254). */
    TRANSFER_LJA_CODE_NOT_IN_LOOKUP,
    /** A TFOOUT result's matched organisation unit's {@code lja} is not a number (CIMD-4254). */
    TRANSFER_LJA_CODE_UNREADABLE
}
