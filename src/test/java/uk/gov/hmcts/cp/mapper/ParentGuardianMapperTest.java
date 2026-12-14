package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Address;
import uk.gov.hmcts.cp.event.HearingResultedEvent.AssociatedPerson;
import uk.gov.hmcts.cp.event.HearingResultedEvent.AssociatedPersonDetails;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Defendant;
import uk.gov.hmcts.cp.event.HearingResultedEvent.PersonDefendant;
import uk.gov.hmcts.cp.event.HearingResultedEvent.PersonDetails;
import uk.gov.hmcts.cp.openapi.model.ParentGuardianDetails;
import uk.gov.hmcts.cp.openapi.model.PaymentTerms;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** CIMD-4250 / CIMD-4746: {@code parentGuardianDetails} from the defendant's parent or guardian. */
class ParentGuardianMapperTest {

    private static final Address FULL_ADDRESS = new Address("5 Church Lane", "York", "North Yorkshire", "England", "UK", "YO1 7HH");

    private static final LocalDate YOUTH_DOB = LocalDate.of(2010, 6, 15);
    private static final LocalDate ADULT_DOB = LocalDate.of(1990, 6, 15);
    private static final PaymentTerms PARENT_TO_PAY_Y = new PaymentTerms().parentToPay(PaymentTerms.ParentToPayEnum.Y);
    private static final PaymentTerms PARENT_TO_PAY_N = new PaymentTerms().parentToPay(PaymentTerms.ParentToPayEnum.N);

    private final ParentGuardianMapper mapper = new ParentGuardianMapper();

    @Test
    void ac1_parent_guardian_should_be_sent_with_name_address_and_postcode() {
        final ParentGuardianDetails details = mapper.map(defendant(person("PARENTGUARDIAN", "Mrs", "Sarah", "Jane", "Green", FULL_ADDRESS)))
                .orElseThrow();

        assertThat(details).isEqualTo(new ParentGuardianDetails()
                .parentGuardianOrganisationName("Sarah Green")
                .parentGuardianAddress1("5 Church Lane")
                .parentGuardianAddress2("York")
                .parentGuardianAddress3("North Yorkshire")
                .parentGuardianAddress4("England")
                .parentGuardianAddress5("UK")
                .parentGuardianPostcode("YO1 7HH"));
    }

    @Test
    void ac2_no_associated_person_should_leave_the_block_out() {
        assertThat(mapper.map(defendant())).isEmpty();
        assertThat(mapper.map(defendantWith(null))).isEmpty();
    }

    @Test
    void ac3_a_single_name_should_be_sent_as_the_organisation_name() {
        final Optional<ParentGuardianDetails> details = mapper.map(defendant(
                person("parentGuardian", null, null, null, "Local Authority Care Team", FULL_ADDRESS)));

        assertThat(details).map(ParentGuardianDetails::getParentGuardianOrganisationName).contains("Local Authority Care Team");
    }

    @Test
    void ac4_long_name_and_address_should_be_truncated() {
        final Address longAddress = new Address("A".repeat(50), "B".repeat(36), null, null, null, "ZZ9 9ZZ XYZ");

        final ParentGuardianDetails details = mapper.map(defendant(person("PARENT", null, "N".repeat(25), null, "M".repeat(25),
                longAddress))).orElseThrow();

        assertThat(details.getParentGuardianOrganisationName()).isEqualTo("N".repeat(25) + " " + "M".repeat(9));
        assertThat(details.getParentGuardianAddress1()).hasSize(35);
        assertThat(details.getParentGuardianAddress2()).hasSize(35);
        assertThat(details.getParentGuardianPostcode()).isEqualTo("ZZ9 9ZZ ");
    }

    @Test
    void ac6_only_captured_fields_should_be_sent() {
        final ParentGuardianDetails details = mapper.map(defendant(person("PARENT", null, "Sarah", null, "Green",
                new Address("5 Church Lane", " ", null, "", null, null)))).orElseThrow();

        assertThat(details).isEqualTo(new ParentGuardianDetails()
                .parentGuardianOrganisationName("Sarah Green")
                .parentGuardianAddress1("5 Church Lane"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARENT", "parent", "PARENTGUARDIAN", "ParentGuardian", "parentGuardian", "PARENT_GUARDIAN",
            "Parent / Guardian", "GUARDIAN"})
    void every_cp_spelling_of_the_parent_guardian_role_should_be_recognised(final String role) {
        assertThat(mapper.map(defendant(person(role, null, "Sarah", null, "Green", FULL_ADDRESS)))).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {"INTERPRETER", "WITNESS", " "})
    void other_associated_persons_should_be_ignored(final String role) {
        assertThat(mapper.map(defendant(person(role, null, "Sarah", null, "Green", FULL_ADDRESS)))).isEmpty();
    }

    @Test
    void missing_role_should_be_ignored() {
        assertThat(mapper.map(defendant(person(null, null, "Sarah", null, "Green", FULL_ADDRESS)))).isEmpty();
    }

    @Test
    void the_first_parent_guardian_should_be_used_after_other_roles() {
        final ParentGuardianDetails details = mapper.map(defendant(
                person("INTERPRETER", null, "Ian", null, "Terp", FULL_ADDRESS),
                person("PARENT", null, "Sarah", null, "Green", FULL_ADDRESS),
                person("GUARDIAN", null, "Gary", null, "Grey", FULL_ADDRESS))).orElseThrow();

        assertThat(details.getParentGuardianOrganisationName()).isEqualTo("Sarah Green");
    }

    @Test
    void parent_guardian_without_a_name_should_leave_the_block_out() {
        assertThat(mapper.map(defendant(person("PARENT", "Mr", " ", null, null, FULL_ADDRESS)))).isEmpty();
    }

    @Test
    void parent_guardian_without_address_line_1_should_leave_the_block_out() {
        assertThat(mapper.map(defendant(person("PARENT", null, "Sarah", null, "Green",
                new Address(" ", "York", null, null, null, "YO1 7HH"))))).isEmpty();
        assertThat(mapper.map(defendant(person("PARENT", null, "Sarah", null, "Green", null)))).isEmpty();
    }

    @Test
    void null_entries_should_be_skipped() {
        final List<AssociatedPerson> persons = new ArrayList<>();
        persons.add(null);
        persons.add(new AssociatedPerson(null, "PARENT"));
        persons.add(person("PARENT", null, "Sarah", null, "Green", FULL_ADDRESS));

        assertThat(mapper.map(defendantWith(persons))).isPresent();
    }

    // CIMD-4746 (QA, 2026-12-11): only a youth's parent or guardian, and only when the parent or guardian is to pay
    @Test
    void youth_with_parent_to_pay_y_should_get_the_block() {
        assertThat(mapper.map(youthDefendant(Boolean.TRUE, ADULT_DOB), PARENT_TO_PAY_Y)).isPresent();
    }

    @Test
    void parent_to_pay_n_should_leave_the_block_out_even_for_a_youth() {
        assertThat(mapper.map(youthDefendant(Boolean.TRUE, YOUTH_DOB), PARENT_TO_PAY_N)).isEmpty();
    }

    @Test
    void no_payment_terms_should_leave_the_block_out() {
        assertThat(mapper.map(youthDefendant(Boolean.TRUE, YOUTH_DOB), null)).isEmpty();
    }

    @Test
    void defendant_not_flagged_as_youth_should_leave_the_block_out() {
        assertThat(mapper.map(youthDefendant(Boolean.FALSE, ADULT_DOB), PARENT_TO_PAY_Y)).isEmpty();
        assertThat(mapper.map(youthDefendant(null, ADULT_DOB), PARENT_TO_PAY_Y)).isEmpty();
    }

    // agreed with QA and the Tech Lead (2026-12-14): only CP's isYouth flag counts, the date of birth is not compared
    @Test
    void under_18_by_date_of_birth_without_the_flag_should_leave_the_block_out() {
        assertThat(mapper.map(youthDefendant(null, YOUTH_DOB), PARENT_TO_PAY_Y)).isEmpty();
        assertThat(mapper.map(youthDefendant(Boolean.FALSE, YOUTH_DOB), PARENT_TO_PAY_Y)).isEmpty();
    }

    private static Defendant youthDefendant(final Boolean youth, final LocalDate dateOfBirth) {
        final PersonDefendant person = new PersonDefendant(new PersonDetails("Sam", "Green", dateOfBirth, null, FULL_ADDRESS, null));
        return new Defendant(UUID.randomUUID(), UUID.randomUUID(), "1234567890", person, null, List.of(), List.of(),
                List.of(person("PARENT", null, "Sarah", null, "Green", FULL_ADDRESS)), youth);
    }

    private static AssociatedPerson person(final String role, final String title, final String firstName, final String middleName,
                                           final String lastName, final Address address) {
        return new AssociatedPerson(new AssociatedPersonDetails(title, firstName, middleName, lastName, address), role);
    }

    private static Defendant defendant(final AssociatedPerson... persons) {
        return defendantWith(Arrays.asList(persons));
    }

    private static Defendant defendantWith(final List<AssociatedPerson> persons) {
        return new Defendant(UUID.randomUUID(), UUID.randomUUID(), "1234567890", null, null, List.of(), List.of(), persons);
    }
}
