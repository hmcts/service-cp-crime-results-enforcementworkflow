package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent.JudicialResultPrompt;
import uk.gov.hmcts.cp.openapi.model.EmployerDetails;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CIMD-4836/CIMD-4249. Prompt references and sample values are the real ENFAEOC payload attached to CIMD-4836
 * (2026-12-22).
 */
class EmployerDetailsMapperTest {

    private static final LocalDate ORDERED = LocalDate.of(2026, 12, 22);

    @Test
    void no_employer_prompts_should_resolve_to_empty() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());

        final Optional<EmployerDetails> details = mapper.map(codes(result("SC")));

        assertThat(details).isEmpty();
    }

    @Test
    void captured_employer_prompts_should_be_mapped() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "test employer"),
                prompt("employerorganisationnameAddress1", "emp add1"),
                prompt("employerorganisationnameAddress2", "emp add2"),
                prompt("employerorganisationnameAddress3", "emp add3"),
                prompt("employerorganisationnameAddress4", "emp add4"),
                prompt("employerorganisationnameAddress5", "emp add5"),
                prompt("employerorganisationnamePostCode", "TA1 1AT"),
                prompt("employerReferenceNumber", "EMO01"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> {
            assertThat(employer.getEmployerName()).isEqualTo("test employer");
            assertThat(employer.getEmployerReference()).isEqualTo("EMO01");
            assertThat(employer.getEmployerAddress1()).isEqualTo("emp add1");
            assertThat(employer.getEmployerAddress2()).isEqualTo("emp add2");
            assertThat(employer.getEmployerAddress3()).isEqualTo("emp add3");
            assertThat(employer.getEmployerAddress4()).isEqualTo("emp add4");
            assertThat(employer.getEmployerAddress5()).isEqualTo("emp add5");
            assertThat(employer.getEmployerPostcode()).isEqualTo("TA1 1AT");
            assertThat(employer.getEmployerEmailAddress()).isNull();
            assertThat(employer.getEmployerTelephone()).isNull();
        });
    }

    // employerName and employerAddress1 are mandatory in the block (result-definitions/464 and /1121:
    // resultPromptRuleMags "mandatory" on both AEOC and ENFAEOC)
    @Test
    void missing_employer_name_should_leave_the_block_out() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC", prompt("employerorganisationnameAddress1", "emp add1"));
        // employerorganisationnameOrganisationName not captured

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).isEmpty();
    }

    @Test
    void missing_employer_address1_should_leave_the_block_out() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC", prompt("employerorganisationnameOrganisationName", "test employer"));
        // employerorganisationnameAddress1 not captured

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).isEmpty();
    }

    // employerReferenceNumber is optional (resultPromptRuleMags/resultPromptRule "optional" on both result
    // definitions): missing it still sends the rest of the block, unlike employerName/employerAddress1 above.
    @Test
    void missing_employer_reference_should_still_send_the_block() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "test employer"),
                prompt("employerorganisationnameAddress1", "emp add1"));
        // employerReferenceNumber not captured

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> {
            assertThat(employer.getEmployerName()).isEqualTo("test employer");
            assertThat(employer.getEmployerAddress1()).isEqualTo("emp add1");
            assertThat(employer.getEmployerReference()).isNull();
        });
    }

    // AEOC's own result definition (result-definitions/464) uses a different reference string than its ENFAEOC
    // clone (result-definitions/1121) for the same NAMEADDRESS-derived field - both must be recognised.
    @Test
    void aeocs_own_prompt_references_should_also_be_recognised() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("AEOC",
                prompt("employerOrganisationName", "test employer"),
                prompt("employerAddress1", "emp add1"),
                prompt("employerPostCode", "TA1 1AT"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> {
            assertThat(employer.getEmployerName()).isEqualTo("test employer");
            assertThat(employer.getEmployerAddress1()).isEqualTo("emp add1");
            assertThat(employer.getEmployerPostcode()).isEqualTo("TA1 1AT");
        });
    }

    // CIMD-4249 AC3: employerName truncated to 35 characters
    @Test
    void employer_name_longer_than_35_characters_should_be_truncated() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "Acme Precision Manufacturing Company Limited"), // 44 chars
                prompt("employerorganisationnameAddress1", "emp add1"),
                prompt("employerReferenceNumber", "EMO01"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> assertThat(employer.getEmployerName()).hasSize(35)
                .isEqualTo("Acme Precision Manufacturing Compan"));
    }

    // CIMD-4249 AC5: each employer address line truncated to 32 characters
    @Test
    void employer_address_line_longer_than_32_characters_should_be_truncated() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "test employer"),
                prompt("employerorganisationnameAddress1", "1 Corporation Street, Manchester, England"),
                prompt("employerReferenceNumber", "EMO01"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> assertThat(employer.getEmployerAddress1()).hasSize(32));
    }

    // CIMD-4249 AC4A: employerReference truncated to 20 characters
    @Test
    void employer_reference_longer_than_20_characters_should_be_truncated() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "test employer"),
                prompt("employerorganisationnameAddress1", "emp add1"),
                prompt("employerReferenceNumber", "EMP-REFERENCE-NUMBER-TOO-LONG"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> assertThat(employer.getEmployerReference()).hasSize(20));
    }

    // Email/telephone are left unconfigured until reference data confirms the real prompt reference (AC6/AC7A-AC7B)
    @Test
    void unconfigured_email_and_telephone_should_never_be_sent_even_if_captured() {
        final EmployerDetailsMapper mapper = new EmployerDetailsMapper(configured());
        final ResolvedResult result = result("ENFAEOC",
                prompt("employerorganisationnameOrganisationName", "test employer"),
                prompt("employerorganisationnameAddress1", "emp add1"),
                prompt("employerReferenceNumber", "EMO01"),
                prompt("employerEmailAddress", "payroll@acmewidgets.example.co.uk"),
                prompt("employerTelephone", "01614001111"));

        final Optional<EmployerDetails> details = mapper.map(codes(result));

        assertThat(details).hasValueSatisfying(employer -> {
            assertThat(employer.getEmployerEmailAddress()).isNull();
            assertThat(employer.getEmployerTelephone()).isNull();
        });
    }

    private static ResolvedResult result(final String cpShortCode, final JudicialResultPrompt... prompts) {
        return new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), cpShortCode, cpShortCode, false, ORDERED, List.of(prompts));
    }

    private static JudicialResultPrompt prompt(final String reference, final String value) {
        return new JudicialResultPrompt(reference, reference, value);
    }

    private static ResolvedCodes codes(final ResolvedResult... results) {
        return ResolvedCodes.fromResults(List.of(results), List.of());
    }

    // HearingResultProperties' own defaults already match production (application.yaml): employer-email /
    // employer-telephone left unconfigured (null) until reference data confirms their own promptReference.
    private static HearingResultProperties configured() {
        return new HearingResultProperties();
    }
}
