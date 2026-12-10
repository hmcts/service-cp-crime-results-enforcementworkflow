package uk.gov.hmcts.cp.mapper;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Address;
import uk.gov.hmcts.cp.event.HearingResultedEvent.AssociatedPerson;
import uk.gov.hmcts.cp.event.HearingResultedEvent.AssociatedPersonDetails;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Defendant;
import uk.gov.hmcts.cp.openapi.model.ParentGuardianDetails;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GOB's {@code parentGuardianDetails} (CIMD-4250, CIMD-4746), from the parent or guardian recorded against the defendant
 * ({@code defendant.associatedPersons}):
 * <ul>
 *   <li>the first associated person whose role is a parent or guardian is used; CP writes the role in several spellings
 *       ({@code PARENT}, {@code PARENTGUARDIAN}, {@code ParentGuardian}, {@code parentGuardian}), so it is compared without
 *       case, spaces, hyphens or underscores;</li>
 *   <li>{@code parentGuardianOrganisationName} is the first and last names (AC1), truncated to 35 characters (AC3, AC4);
 *       address lines are truncated to 35 and the postcode to 8, as for the defendant;</li>
 *   <li>only captured fields are sent (AC6); with no parent or guardian the block is left out (AC2);</li>
 *   <li>the name, and address line 1 with it, are mandatory in the block (AC3, Success criteria): when either is missing
 *       the block is left out and a warning logged, so the share still reaches GOB.</li>
 * </ul>
 * The block is sent whether or not {@code paymentTerms.parentToPay} is Y (the story keys it on the record, not the flag).
 * Names and addresses are never logged.
 */
@Slf4j
@Component
public class ParentGuardianMapper {

    /** CP roles meaning a parent or guardian, normalised (upper case, letters only): a business rule, not configuration. */
    private static final Set<String> PARENT_GUARDIAN_ROLES = Set.of("PARENT", "GUARDIAN", "PARENTGUARDIAN");
    private static final int NAME_MAX = 35;
    private static final int ADDRESS_MAX = 35;
    private static final int POSTCODE_MAX = 8;

    public Optional<ParentGuardianDetails> map(final Defendant defendant) {
        final Optional<AssociatedPersonDetails> parentGuardian = Optional.ofNullable(defendant.associatedPersons())
                .orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .filter(person -> isParentGuardian(person.role()))
                .map(AssociatedPerson::person)
                .filter(Objects::nonNull)
                .findFirst();
        return parentGuardian.flatMap(ParentGuardianMapper::details);
    }

    private static Optional<ParentGuardianDetails> details(final AssociatedPersonDetails person) {
        final String name = Stream.of(person.firstName(), person.lastName())
                .map(ParentGuardianMapper::blankToNull)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));
        final Address address = person.address() != null ? person.address() : new Address(null, null, null, null, null, null);
        final Optional<ParentGuardianDetails> details;
        if (name.isEmpty()) {
            log.warn("Parent / guardian recorded without a name: parentGuardianDetails not sent to GOB");
            details = Optional.empty();
        } else if (blankToNull(address.address1()) == null) {
            log.warn("Parent / guardian recorded without address line 1: parentGuardianDetails not sent to GOB");
            details = Optional.empty();
        } else {
            details = Optional.of(new ParentGuardianDetails()
                    .parentGuardianOrganisationName(Truncate.toMaxLength(name, NAME_MAX))
                    .parentGuardianAddress1(captured(address.address1(), ADDRESS_MAX))
                    .parentGuardianAddress2(captured(address.address2(), ADDRESS_MAX))
                    .parentGuardianAddress3(captured(address.address3(), ADDRESS_MAX))
                    .parentGuardianAddress4(captured(address.address4(), ADDRESS_MAX))
                    .parentGuardianAddress5(captured(address.address5(), ADDRESS_MAX))
                    .parentGuardianPostcode(captured(address.postcode(), POSTCODE_MAX)));
        }
        return details;
    }

    private static boolean isParentGuardian(final String role) {
        return role != null && PARENT_GUARDIAN_ROLES.contains(role.replaceAll("[^A-Za-z]", "").toUpperCase(Locale.ROOT));
    }

    /** A captured value, stripped and truncated; blank is not captured (null, left out of the payload). */
    private static String captured(final String value, final int maxLength) {
        return Truncate.toMaxLength(blankToNull(value), maxLength);
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
