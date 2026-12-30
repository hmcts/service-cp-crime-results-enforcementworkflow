package uk.gov.hmcts.cp.config;

import jakarta.validation.constraints.AssertTrue;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import uk.gov.hmcts.cp.openapi.model.NowsDataItemName;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/** {@code cp.hearing-result.*}: rules for building the GOB hearing-result submission (data-model.md §4). */
@Getter
@Setter
@Validated
@ConfigurationProperties("cp.hearing-result")
public class HearingResultProperties {

    /** CP shortCode → GOB NowsDataItemName values (research.md R7). Rows in application.yaml: the CIMD-4372 table (CIMD-4634). */
    private Map<String, List<String>> nowsDataItemsByShortCode = new LinkedHashMap<>();

    /**
     * CP shortCodes that mark an adjournment (feature 002 research R19, OQ-13): an offence with such a result, or with a
     * next hearing, ordered on the share's hearing day is adjourned and not sent to GOB; only its final result is sent.
     * NHMC and NHCCS (next hearing in the magistrates' / Crown Court) are the next hearing children of SUMM, AEC and CWN
     * (CIMD-4668): they carry no adjournment marker of their own, and are never sent.
     */
    private List<String> adjournmentResultCodes = new ArrayList<>(List.of("NEXH", "ADJNN", "NHMC", "NHCCS"));

    /**
     * CP shortCodes of the enforcement results GOB takes with the next hearing (CIMD-4668, CIMD-4252: AEC, BWTD, SUMM, CWN).
     * They are sent on the share that orders them, with {@code enforcement.nextHearingDate} and
     * {@code nextHearingCourtCode}, although they carry a next hearing; their next hearing child results (NEXH, NHMC, NHCCS)
     * are not. The offence is not recorded as sent, so its final result is sent later.
     */
    private List<String> nextHearingResultCodes = new ArrayList<>(List.of("AEC", "BWTD", "SUMM", "CWN"));

    /**
     * CIMD-4668: when a next hearing result carries no {@code nextHearing} (a BWTD holds its bail hearing in its own prompts,
     * as the real BWTD payload of 2026-12-16 shows), its next hearing is read from these prompts: the date (CP's
     * {@code dd/MM/yyyy}), the courthouse name and the courtroom name.
     */
    private List<String> nextHearingDatePromptReferences = new ArrayList<>(List.of("HDATE"));

    /** CIMD-4668: the courthouse name prompt of a next hearing result without a {@code nextHearing} (see above). */
    private List<String> nextHearingCourthousePromptReferences = new ArrayList<>(List.of("hCHOUSEOrganisationName"));

    /** CIMD-4668: the courtroom name prompt of a next hearing result without a {@code nextHearing} (see above). */
    private List<String> nextHearingCourtroomPromptReferences = new ArrayList<>(List.of("HCROOM"));

    /** GOB result codes {@code results[].jailDays} is sent with (CIMD-4253/CIMD-4695, T059 BA ruling: CW and SC only). */
    private List<String> jailDaysResultCodes = new ArrayList<>(List.of("CW", "SC"));

    /**
     * Prompt references to read a CW/SC result's jail days from (CIMD-4253, T063). Empty until CP reference data
     * confirms the real reference: jail days are then never sent, rather than guessed (constitution IX).
     */
    private List<String> jailDaysPromptReferences = new ArrayList<>();

    /**
     * CIMD-4256: the reference-data {@code resultDefinitionGroup} that gates whether a result is considered for
     * {@code enforcerCode} at all. No CP shortCode list is kept here — it is read live, per result, from its own
     * reference-data definition.
     */
    private String enforcerCodeResultDefinitionGroup = "Enforcement";

    /**
     * CIMD-4256/CIMD-4336: the prompt {@code reference} to find the {@code enforcerCode} prompt by, both on the
     * result definition's own {@code prompts} (for its {@code fixedListId}) and on the judicial result's captured
     * {@code judicialResultPrompts} (for the user's selected value).
     */
    private String enforcerCodePromptReference = "enforcerCode";

    /**
     * CIMD-4836/CIMD-4249: prompt references {@code employerDetails} is read from, on whichever result's captured
     * {@code judicialResultPrompts} happen to carry them (no CP shortCode list is kept here, mirroring
     * {@link #enforcerCodeResultDefinitionGroup} above). Each NAMEADDRESS-derived field needs a list, not a single
     * value: the cpp.static-data.patches feature/CRA-435 reference-data patches show AEOC's own result definition
     * (result-definitions/464) and its Enforcement clone ENFAEOC (result-definitions/1121) use two different
     * {@code reference} strings for the same logical field (e.g. {@code employerOrganisationName} vs
     * {@code employerorganisationnameOrganisationName}) - only the plain TXT prompt {@code employerReferenceNumber}
     * is identical across both, so it alone is a single value. Email is left empty even though both result
     * definitions do define it ({@code employerEmailAddress1/2} / {@code employerorganisationnameEmailAddress1/2}):
     * both are marked {@code "hidden": true}, so no CP resulting screen can ever capture a value for them today -
     * wiring up a prompt nobody can populate would be pointless, not merely cautious. Telephone has no prompt at
     * all in either result definition: never guessed (constitution IX).
     */
    private List<String> employerNamePromptReferences = new ArrayList<>(List.of("employerOrganisationName", "employerorganisationnameOrganisationName"));
    private String employerReferencePromptReference = "employerReferenceNumber";
    private List<String> employerAddress1PromptReferences = new ArrayList<>(List.of("employerAddress1", "employerorganisationnameAddress1"));
    private List<String> employerAddress2PromptReferences = new ArrayList<>(List.of("employerAddress2", "employerorganisationnameAddress2"));
    private List<String> employerAddress3PromptReferences = new ArrayList<>(List.of("employerAddress3", "employerorganisationnameAddress3"));
    private List<String> employerAddress4PromptReferences = new ArrayList<>(List.of("employerAddress4", "employerorganisationnameAddress4"));
    private List<String> employerAddress5PromptReferences = new ArrayList<>(List.of("employerAddress5", "employerorganisationnameAddress5"));
    private List<String> employerPostcodePromptReferences = new ArrayList<>(List.of("employerPostCode", "employerorganisationnamePostCode"));
    private List<String> employerEmailPromptReferences = new ArrayList<>();
    private String employerTelephonePromptReference;

    /** CIMD-4254: the GOB result code whose {@code enforcement.transferLjaCode} is resolved from its own prompts below. */
    private String transferLjaResultCode = "TFOOUT";

    /**
     * CIMD-4254: TFOOUT's destination court, read from its own captured prompts (the "Courthouse ..." NAMEADDRESS
     * prompts) and matched against reference data's {@code /organisationunits} to find the court's {@code lja} code
     * ({@code enforcement.transferLjaCode}). All four must be captured, or nothing is sent (constitution IX).
     */
    private List<String> transferCourtNamePromptReferences = new ArrayList<>(List.of("hCHOUSEOrganisationName"));
    private List<String> transferCourtAddress1PromptReferences = new ArrayList<>(List.of("hCHOUSEAddress1"));
    private List<String> transferCourtAddress2PromptReferences = new ArrayList<>(List.of("hCHOUSEAddress2"));
    private List<String> transferCourtPostcodePromptReferences = new ArrayList<>(List.of("hCHOUSEPostCode"));

    /** A SENDING row older than this is stale and is marked FAILED (INTERRUPTED), never resent (research.md R19). */
    private Duration staleSendingThreshold = Duration.ofMinutes(5);

    /** How often the stale-SENDING sweep runs (research.md R19). */
    private Duration staleSendingSweepInterval = Duration.ofMinutes(1);

    /** Fails startup when a configured NOWS data item isn't one of GOB's twelve NowsDataItemName values (FR-011). */
    @AssertTrue(message = "cp.hearing-result.nows-data-items-by-short-code must use GOB NowsDataItemName values")
    public boolean isNowsDataItemNamesValid() {
        return nowsDataItemsByShortCode.values().stream()
                .flatMap(List::stream)
                .allMatch(HearingResultProperties::isNowsDataItemName);
    }

    private static boolean isNowsDataItemName(final String name) {
        return Arrays.stream(NowsDataItemName.values()).anyMatch(n -> Objects.equals(n.getValue(), name));
    }
}
