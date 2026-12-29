package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.openapi.model.EmployerDetails;
import uk.gov.hmcts.cp.service.ResolvedCodes;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * GOB's {@code employerDetails} (CIMD-4836, CIMD-4249), read from whichever resulted judicial result's own
 * {@code judicialResultPrompts} happen to carry the employer prompt block (organisation name, address lines 1-5,
 * postcode, and an employee reference number) - not a CP shortCode allow-list: CIMD-4249's own scope note (AEO, AEOC,
 * PGPAY) names where reference data defines these prompts today, not a filter CP applies, so an Enforcement clone
 * such as ENFAEOC (CIMD-4835's own libraCode-clone pattern) needs no code change here, only reference data.
 * <ul>
 *   <li>employerName and employerAddress1 are mandatory in the block: when either is missing the whole block is left
 *       out and a warning logged, so the share still reaches GOB - the same precedent as {@link ParentGuardianMapper}.
 *       CIMD-4249's own success criteria also names employerReference as mandatory, but the real reference-data
 *       patches (cpp.static-data.patches feature/CRA-435, result-definitions/464 and /1121) mark
 *       {@code employerReferenceNumber}'s own {@code resultPromptRuleMags}/{@code resultPromptRule} as
 *       {@code optional} on both AEOC and its ENFAEOC clone, matching CIMD-4249's own AC4A/AC4B ("optional") over its
 *       success-criteria wording - the reference data is trusted here, not the inconsistent story text;</li>
 *   <li>other fields (employerReference, address 2-5, postcode) are included only if captured (AC2);</li>
 *   <li>employerName is truncated to 35 characters (AC3), employerReference to 20 (AC4A), each address line to 32
 *       (AC5), postcode to 8 (the schema's own limit);</li>
 *   <li>employerEmailAddress and employerTelephone are never sent. The reference-data patches do define employer
 *       email prompts ({@code employerEmailAddress1/2} on AEOC, {@code employerorganisationnameEmailAddress1/2} on
 *       ENFAEOC) but both are marked {@code "hidden": true} - no CP resulting screen can capture a value for them
 *       today, so {@code cp.hearing-result.employer-email-prompt-references} is deliberately left empty rather than
 *       wired to a prompt nobody can populate. Telephone has no prompt at all in either result definition - never
 *       guessed (constitution IX).</li>
 * </ul>
 * Names, addresses and reference numbers are never logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmployerDetailsMapper {

    private static final int NAME_MAX = 35;
    private static final int REFERENCE_MAX = 20;
    private static final int ADDRESS_MAX = 32;
    private static final int POSTCODE_MAX = 8;
    private static final int EMAIL_MAX = 76;
    private static final int TELEPHONE_MAX = 20;

    private final HearingResultProperties properties;

    public Optional<EmployerDetails> map(final ResolvedCodes codes) {
        final List<JudicialResultPrompt> prompts = codes.results().stream().flatMap(result -> result.prompts().stream()).toList();
        final String name = captured(prompts, properties.getEmployerNamePromptReferences(), NAME_MAX);
        final String address1 = captured(prompts, properties.getEmployerAddress1PromptReferences(), ADDRESS_MAX);
        final Optional<EmployerDetails> details;
        if (name == null && address1 == null) {
            details = Optional.empty();
        } else if (name == null || address1 == null) {
            log.warn("Employer details captured without employerName or employerAddress1: employerDetails not sent to GOB");
            details = Optional.empty();
        } else {
            details = Optional.of(new EmployerDetails()
                    .employerName(name)
                    .employerAddress1(address1)
                    .employerReference(captured(prompts, Collections.singletonList(properties.getEmployerReferencePromptReference()), REFERENCE_MAX))
                    .employerAddress2(captured(prompts, properties.getEmployerAddress2PromptReferences(), ADDRESS_MAX))
                    .employerAddress3(captured(prompts, properties.getEmployerAddress3PromptReferences(), ADDRESS_MAX))
                    .employerAddress4(captured(prompts, properties.getEmployerAddress4PromptReferences(), ADDRESS_MAX))
                    .employerAddress5(captured(prompts, properties.getEmployerAddress5PromptReferences(), ADDRESS_MAX))
                    .employerPostcode(captured(prompts, properties.getEmployerPostcodePromptReferences(), POSTCODE_MAX))
                    .employerEmailAddress(captured(prompts, properties.getEmployerEmailPromptReferences(), EMAIL_MAX))
                    .employerTelephone(captured(prompts, Collections.singletonList(properties.getEmployerTelephonePromptReference()), TELEPHONE_MAX)));
        }
        return details;
    }

    /** The first captured (non-blank) value of any of these prompt references, truncated; null when none are configured or captured. */
    private static String captured(final List<JudicialResultPrompt> prompts, final List<String> references, final int maxLength) {
        return references.stream().noneMatch(Objects::nonNull) ? null : prompts.stream()
                .filter(prompt -> references.contains(prompt.promptReference()))
                .map(JudicialResultPrompt::value)
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .map(value -> Truncate.toMaxLength(value, maxLength))
                .findFirst()
                .orElse(null);
    }
}
