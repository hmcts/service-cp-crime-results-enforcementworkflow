package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code results[].jailDays} and {@code enforcement.prisonSentenceIndicator} for CW and SC results (CIMD-4253,
 * CIMD-4695). GOB's own contract description also names CWN, but CWN is a Committal Warrant Notice - no new prison
 * term, the days figure is already on file at GOB from the earlier SC record (CIMD-4253 AC3) - confirmed with the BA
 * (2026-12-10) as CW and SC only ({@code cp.hearing-result.jail-days-result-codes}).
 * <p>
 * CP captures one duration per result: a whole number and a unit (CIMD-4253 AC4/AC5: Days, Weeks x7, Months x30,
 * Years x365 - the x30/x365 factors are the ticket's own examples). A CW/SC result without a duration that reads as
 * exactly one whole, positive number of days no greater than 99999 makes the whole submission unsendable (AC7,
 * "Additional tests"): never guessed, and never sent as an incomplete warrant (constitution Principle VI/IX).
 */
@Component
@RequiredArgsConstructor
public class JailDaysResolver {

    private static final Pattern DURATION = Pattern.compile("\\s*(-?\\d+)\\s*([A-Za-z]*)\\s*");
    private static final BigDecimal MAX_JAIL_DAYS = BigDecimal.valueOf(99_999);
    /** One duration per result (CIMD-4253 AC4/AC5): more than one distinct captured value is a conflict. */
    private static final int MAX_CAPTURED_DURATIONS = 1;
    /** Days per unit (CIMD-4253 AC4/AC5); a bare number (no unit word) is itself a day count. */
    private static final Map<String, Integer> DAYS_PER_UNIT = Map.ofEntries(
            Map.entry("", 1), Map.entry("d", 1), Map.entry("day", 1), Map.entry("days", 1),
            Map.entry("w", 7), Map.entry("week", 7), Map.entry("weeks", 7),
            Map.entry("m", 30), Map.entry("month", 30), Map.entry("months", 30),
            Map.entry("y", 365), Map.entry("yr", 365), Map.entry("yrs", 365), Map.entry("year", 365), Map.entry("years", 365));

    private final HearingResultProperties properties;

    /** Y once, at the enforcement level, when any result is CW or SC (CIMD-4253 AC1/AC6: "Y wins when any CW/SC is present").
     * Matched on {@code cpShortCode} (CP's own result identity), not the sent {@code gobCode} (R21: a {@code libraCode}
     * that can differ from the CP shortCode). */
    public boolean includesPrisonSentence(final ResolvedCodes codes) {
        return codes.results().stream().map(ResolvedResult::cpShortCode).anyMatch(properties.getJailDaysResultCodes()::contains);
    }

    public JailDaysOutcome resolve(final ResolvedCodes codes) {
        final List<ResolvedResult> applicableResults = codes.results().stream()
                .filter(result -> properties.getJailDaysResultCodes().contains(result.cpShortCode()))
                .toList();
        final List<String> applicableCodes = applicableResults.stream().map(ResolvedResult::gobCode).distinct().toList();
        JailDaysOutcome outcome = new JailDaysOutcome.None();
        if (!applicableCodes.isEmpty()) {
            final Map<String, BigDecimal> jailDaysByCode = new LinkedHashMap<>();
            JailDaysOutcome.Unsendable failure = null;
            for (final String code : applicableCodes) {
                final JailDaysOutcome result = jailDaysFor(code, applicableResults);
                if (result instanceof JailDaysOutcome.Unsendable unsendable) {
                    failure = unsendable;
                    break;
                }
                jailDaysByCode.put(code, ((JailDaysOutcome.Resolved) result).jailDaysByCode().get(code));
            }
            outcome = failure != null ? failure : new JailDaysOutcome.Resolved(jailDaysByCode);
        }
        return outcome;
    }

    private JailDaysOutcome jailDaysFor(final String code, final List<ResolvedResult> applicableResults) {
        final List<String> references = properties.getJailDaysPromptReferences();
        final List<String> captured = references.isEmpty() ? List.of() : applicableResults.stream()
                .filter(result -> code.equals(result.gobCode()))
                .flatMap(result -> result.prompts().stream())
                .filter(prompt -> references.contains(prompt.promptReference()))
                .map(JudicialResultPrompt::value)
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .distinct()
                .toList();
        final JailDaysOutcome outcome;
        if (captured.isEmpty()) {
            outcome = unsendable(MappingFailureReason.JAIL_DAYS_MISSING, code, "jail days prompt missing");
        } else if (captured.size() > MAX_CAPTURED_DURATIONS) {
            outcome = unsendable(MappingFailureReason.JAIL_DAYS_CONFLICTING, code, "jail days captured with different values");
        } else {
            outcome = parse(code, captured.getFirst());
        }
        return outcome;
    }

    private JailDaysOutcome parse(final String code, final String value) {
        final Matcher matcher = DURATION.matcher(value);
        final JailDaysOutcome outcome;
        if (matcher.matches()) {
            final Integer daysPerUnit = DAYS_PER_UNIT.get(matcher.group(2).toLowerCase(Locale.ROOT));
            if (daysPerUnit == null) {
                outcome = unsendable(MappingFailureReason.JAIL_DAYS_UNREADABLE, code, "jail days unit not recognised");
            } else {
                final BigDecimal magnitude = new BigDecimal(matcher.group(1));
                if (magnitude.signum() <= 0) {
                    outcome = unsendable(MappingFailureReason.JAIL_DAYS_NOT_POSITIVE, code, "jail days must be a positive integer");
                } else {
                    final BigDecimal days = magnitude.multiply(BigDecimal.valueOf(daysPerUnit));
                    outcome = days.compareTo(MAX_JAIL_DAYS) > 0
                            ? unsendable(MappingFailureReason.JAIL_DAYS_EXCEEDS_LIMIT, code, "jail days exceeds " + MAX_JAIL_DAYS)
                            : new JailDaysOutcome.Resolved(Map.of(code, days));
                }
            }
        } else {
            outcome = unsendable(MappingFailureReason.JAIL_DAYS_UNREADABLE, code, "jail days not a recognised duration");
        }
        return outcome;
    }

    private static JailDaysOutcome.Unsendable unsendable(final MappingFailureReason reason, final String code, final String detail) {
        return new JailDaysOutcome.Unsendable(reason, code + " " + detail);
    }
}
