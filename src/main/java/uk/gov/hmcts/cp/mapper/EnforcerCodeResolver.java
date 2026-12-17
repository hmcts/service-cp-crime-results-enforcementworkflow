package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ResultDefinition;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves {@code results[].enforcerCode} (CIMD-4256) entirely from reference data — no CP shortCode list is kept
 * here. For each distinct GOB result code:
 * <ol>
 *   <li>its result definition is read ({@link ReferenceDataClient#findResultDefinition}, the same call/cache
 *       {@code ResultCodeResolver} uses for {@code shortCode}); {@code resultDefinitionGroup} is a comma-separated
 *       list of groups in real reference data (e.g. {@code "Enforcement,bulkResulting"} on BWTD/BWTU/NBWT, confirmed
 *       against the CRA-435 static-data patch), so a result whose groups do not include
 *       {@code cp.hearing-result.enforcer-code-result-definition-group} ("Enforcement") never carries an
 *       {@code enforcerCode} (CIMD-4256 AC6);</li>
 *   <li>else, when the definition itself carries a direct, non-blank {@code enforcerCode} value, that value is used
 *       straight — the generic, data-driven equivalent of ABDC's auto-populate rule, with no CP-side constant;</li>
 *   <li>else the definition's own {@code prompts} are searched for the {@code enforcerCode}-referenced entry, to
 *       read its {@code fixedListId}; the judicial result's captured {@code enforcerCode} prompt value is then
 *       matched against that fixed list's elements (CIMD-4456) to find the numeric {@code code} (CIMD-4256 AC5).
 *       Several Enforcement-group results (e.g. SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO, NOENF, WDN, TFOOUT)
 *       carry neither a direct value nor this prompt at all - that is not a data error, just a result this
 *       reference data never gives an {@code enforcerCode} for, so it is left out of the share (resolves to
 *       {@link EnforcerCodeOutcome.None}), not treated as unsendable.</li>
 * </ol>
 */
@Component
@RequiredArgsConstructor
public class EnforcerCodeResolver {

    /** One enforcerCode prompt value per result (CIMD-4256 AC4): more than one distinct captured value is a conflict. */
    private static final int MAX_CAPTURED_VALUES = 1;

    private final ReferenceDataClient referenceDataClient;
    private final HearingResultProperties properties;

    public EnforcerCodeOutcome resolve(final ResolvedCodes codes) {
        final Map<String, BigDecimal> enforcerCodeByCode = new LinkedHashMap<>();
        EnforcerCodeOutcome.Unsendable failure = null;
        for (final String code : codes.gobCodes()) {
            final EnforcerCodeOutcome outcome = enforcerCodeFor(code, codes.results());
            if (outcome instanceof EnforcerCodeOutcome.Unsendable unsendable) {
                failure = unsendable;
                break;
            }
            if (outcome instanceof EnforcerCodeOutcome.Resolved resolved) {
                enforcerCodeByCode.putAll(resolved.enforcerCodeByCode());
            }
        }
        return failure != null ? failure : enforcerCodeByCode.isEmpty() ? new EnforcerCodeOutcome.None()
                : new EnforcerCodeOutcome.Resolved(enforcerCodeByCode);
    }

    private EnforcerCodeOutcome enforcerCodeFor(final String code, final List<ResolvedResult> results) {
        final List<ResolvedResult> matching = results.stream().filter(result -> code.equals(result.gobCode())).toList();
        EnforcerCodeOutcome outcome = new EnforcerCodeOutcome.None();
        if (!matching.isEmpty()) {
            final ResolvedResult first = matching.getFirst();
            final Optional<ResultDefinition> definition = referenceDataClient.findResultDefinition(first.judicialResultTypeId(), first.orderedDate());
            if (definition.isPresent() && isInEnforcementGroup(definition.get().resultDefinitionGroup())) {
                outcome = isBlank(definition.get().enforcerCode())
                        ? fromPrompt(code, definition.get(), matching, first.orderedDate())
                        : fromDirectValue(code, definition.get().enforcerCode());
            }
        }
        return outcome;
    }

    /** {@code resultDefinitionGroup} is a comma-separated list of groups in real reference data, not a single value. */
    private boolean isInEnforcementGroup(final String resultDefinitionGroup) {
        final String wanted = properties.getEnforcerCodeResultDefinitionGroup();
        return resultDefinitionGroup != null
                && Arrays.stream(resultDefinitionGroup.split(",")).map(String::strip).anyMatch(wanted::equals);
    }

    private EnforcerCodeOutcome fromDirectValue(final String code, final String value) {
        return parse(value)
                .<EnforcerCodeOutcome>map(parsed -> new EnforcerCodeOutcome.Resolved(Map.of(code, parsed)))
                .orElseGet(() -> unsendable(MappingFailureReason.ENFORCER_CODE_UNREADABLE, code, "enforcerCode is not a number"));
    }

    private EnforcerCodeOutcome fromPrompt(final String code, final ResultDefinition definition, final List<ResolvedResult> matching,
                                          final LocalDate on) {
        final String reference = properties.getEnforcerCodePromptReference();
        final Optional<UUID> fixedListId = definition.prompts().stream()
                .filter(prompt -> reference.equals(prompt.reference()))
                .map(ResultDefinition.Prompt::fixedListId)
                .filter(Objects::nonNull)
                .findFirst();
        final EnforcerCodeOutcome outcome;
        if (fixedListId.isEmpty()) {
            // Not every Enforcement-group result carries an enforcerCode (e.g. SUMM, AEC, ACNOTE, REGF, REM, FSN,
            // COLLO, MPSO, NOENF, WDN, TFOOUT) - absent here is not a misconfiguration, just "no enforcerCode for this one".
            outcome = new EnforcerCodeOutcome.None();
        } else {
            final List<String> captured = matching.stream()
                    .flatMap(result -> result.prompts().stream())
                    .filter(prompt -> reference.equals(prompt.promptReference()))
                    .map(JudicialResultPrompt::value)
                    .filter(value -> value != null && !value.isBlank())
                    .map(String::strip)
                    .distinct()
                    .toList();
            if (captured.isEmpty()) {
                outcome = unsendable(MappingFailureReason.ENFORCER_CODE_MISSING, code, "enforcerCode prompt missing");
            } else if (captured.size() > MAX_CAPTURED_VALUES) {
                outcome = unsendable(MappingFailureReason.ENFORCER_CODE_CONFLICTING, code, "enforcerCode captured with different values");
            } else {
                final Optional<String> matched = referenceDataClient.findFixedListCode(fixedListId.get(), on, captured.getFirst());
                outcome = matched.flatMap(this::parse)
                        .<EnforcerCodeOutcome>map(parsed -> new EnforcerCodeOutcome.Resolved(Map.of(code, parsed)))
                        .orElseGet(() -> unsendable(MappingFailureReason.ENFORCER_CODE_NOT_IN_LOOKUP, code, "enforcerCode not in fixed list"));
            }
        }
        return outcome;
    }

    private Optional<BigDecimal> parse(final String value) {
        Optional<BigDecimal> parsed = Optional.empty();
        if (value != null) {
            try {
                parsed = Optional.of(new BigDecimal(value.strip()));
            } catch (final NumberFormatException e) {
                parsed = Optional.empty();
            }
        }
        return parsed;
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }

    private static EnforcerCodeOutcome.Unsendable unsendable(final MappingFailureReason reason, final String code, final String detail) {
        return new EnforcerCodeOutcome.Unsendable(reason, code + " " + detail);
    }
}
