package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ReferenceDataClient.CourtCentre;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearing;
import uk.gov.hmcts.cp.event.HearingResultedEvent.NextHearingCourtCentre;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * CIMD-4668: the next hearing of an enforcement next hearing result that has no {@code nextHearing} object, read from its own
 * prompts. A BWTD (enforcement warrant with bail, dated) holds its bail hearing this way: the date ({@code HDATE}), the
 * courthouse name ({@code hCHOUSEOrganisationName}) and the courtroom name ({@code HCROOM}); see the real BWTD payload on
 * CIMD-4668 (2026-12-16). The references are configurable ({@code cp.hearing-result.next-hearing-*-prompt-references}).
 * <p>
 * The court centre is found in reference data by the courthouse name, as CP's hearing context does; its courtroom, by name
 * within it, then the courtroom's OU code as for {@code courtHearingLocation} (CIMD-4667). The result is the shape CP gives
 * a next hearing result, so {@link NextHearingMapper} applies the same rules: the courtroom's code, else the centre's (AC4).
 * Nothing is guessed: no usable date, or no court centre for the name, means no next hearing. Values are never logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NextHearingPromptResolver {

    private static final ZoneId UK = ZoneId.of("Europe/London");
    private static final DateTimeFormatter CP_DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT);

    private final HearingResultProperties properties;
    private final ReferenceDataClient referenceDataClient;

    public Optional<NextHearing> resolve(final ResolvedResult result) {
        final Optional<LocalDate> date = value(result, properties.getNextHearingDatePromptReferences()).flatMap(NextHearingPromptResolver::date);
        final Optional<String> courthouse = value(result, properties.getNextHearingCourthousePromptReferences());
        Optional<NextHearing> hearing = Optional.empty();
        if (date.isEmpty() || courthouse.isEmpty()) {
            if (date.isPresent() || courthouse.isPresent()) {
                log.warn("{} result has no usable next hearing {} prompt: next hearing not sent to GOB", result.cpShortCode(),
                        date.isEmpty() ? "date" : "courthouse");
            }
        } else {
            hearing = referenceDataClient.findCourtCentreByName(courthouse.get())
                    .map(centre -> new NextHearing(date.get().atStartOfDay(UK).toInstant(),
                            new NextHearingCourtCentre(centre.oucode(), courtroomOuCode(result, centre)), null));
            if (hearing.isEmpty()) {
                log.warn("{} result's next hearing courthouse is not in reference data: next hearing not sent to GOB", result.cpShortCode());
            }
        }
        return hearing;
    }

    // the courtroom's OU code, or null (the court centre's code is then used, AC4) when no room is named or it is not found
    private String courtroomOuCode(final ResolvedResult result, final CourtCentre centre) {
        return value(result, properties.getNextHearingCourtroomPromptReferences())
                .map(name -> name.toLowerCase(Locale.ROOT))
                .flatMap(name -> centre.courtrooms().stream().filter(room -> name.equals(room.courtroomName().strip().toLowerCase(Locale.ROOT))).findFirst())
                .flatMap(room -> referenceDataClient.findCourtroomOuCode(room.id()))
                .orElse(null);
    }

    private static Optional<String> value(final ResolvedResult result, final List<String> references) {
        return result.prompts().stream()
                .filter(prompt -> references.contains(prompt.promptReference()))
                .map(JudicialResultPrompt::value)
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .findFirst();
    }

    // CP's DATE prompts are dd/MM/yyyy; an ISO date is accepted too
    private static Optional<LocalDate> date(final String value) {
        Optional<LocalDate> date;
        try {
            date = Optional.of(LocalDate.parse(value, CP_DATE));
        } catch (DateTimeParseException e) {
            try {
                date = Optional.of(LocalDate.parse(value));
            } catch (DateTimeParseException notIso) {
                date = Optional.empty();
            }
        }
        return date;
    }
}
