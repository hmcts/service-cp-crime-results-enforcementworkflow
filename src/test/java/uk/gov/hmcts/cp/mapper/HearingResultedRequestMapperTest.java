package uk.gov.hmcts.cp.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.client.ResultDefinition;
import uk.gov.hmcts.cp.config.PayloadJson;
import uk.gov.hmcts.cp.config.PaymentTermsProperties;
import uk.gov.hmcts.cp.event.HearingResultedEvent;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Defendant;
import uk.gov.hmcts.cp.event.HearingResultedEvent.PersonDetails;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.config.HearingResultProperties;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.ResolvedResult;
import uk.gov.hmcts.cp.service.SelectionResult;
import uk.gov.hmcts.cp.support.Fixtures;
import uk.gov.hmcts.cp.support.LibraContract;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gov.hmcts.cp.openapi.model.NowsDataRequest;
import uk.gov.hmcts.cp.openapi.model.NowsDataItemRequest;
import uk.gov.hmcts.cp.openapi.model.NowsDataItemName;
import uk.gov.hmcts.cp.openapi.model.HearingResult;
import uk.gov.hmcts.cp.openapi.model.PaymentTerms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HearingResultedRequestMapperTest {

    private static final ResolvedCodes SC_AND_WC = new ResolvedCodes(List.of("SC", "WC"),
            new LinkedHashSet<>(List.of("SC", "DW")), List.of());

    @Test
    void enforcement_fixture_should_map_to_the_expected_minimum_payload() {
        final HearingResultedRequest request = mapped(Fixtures.event("hearing-resulted-enforcement.json"));

        final JsonNode actual = PayloadJson.MAPPER.readTree(PayloadJson.MAPPER.writeValueAsString(request));
        final JsonNode expected = PayloadJson.MAPPER.readTree(Fixtures.json("expected/hearing-resulted-request-minimum.json"));
        assertThat(actual).isEqualTo(expected);
        assertThat(request.getNowsDataRequest()).isNull();
    }

    @Test
    void mapped_payload_should_be_valid_against_the_libra_contract() {
        final HearingResultedRequest request = mapped(Fixtures.event("hearing-resulted-enforcement.json"));

        assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(request))).isEmpty();
    }

    @Test
    void parent_guardian_of_a_youth_with_parent_to_pay_y_should_be_sent_and_valid_against_the_libra_contract() {
        // CIMD-4746: the youth defendant's parent/guardian (associatedPersons, as Results sends it) reaches GOB
        final HearingResultedRequest request = mappedWithPaymentTerms(
                Fixtures.event("hearing-resulted-payment-terms-pgpay-parent-guardian.json"), "Yes");

        assertThat(request.getPaymentTerms().getParentToPay()).isEqualTo(PaymentTerms.ParentToPayEnum.Y);
        final JsonNode actual = PayloadJson.MAPPER.readTree(PayloadJson.MAPPER.writeValueAsString(request)).get("parentGuardianDetails");
        final JsonNode expected = PayloadJson.MAPPER.readTree(
                Fixtures.json("scenarios/61-parent-guardian-sent-with-parent-to-pay/expected-request.json")).get("parentGuardianDetails");
        assertThat(actual).isEqualTo(expected);
        assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(request))).isEmpty();
    }

    @Test
    void parent_guardian_should_not_be_sent_when_parent_to_pay_is_n() {
        // CIMD-4746 QA comment 2026-12-11: SC + PTFOR, parentToPay N, youth defendant with a parent/guardian recorded
        final HearingResultedRequest request = mappedWithPaymentTerms(
                Fixtures.event("hearing-resulted-payment-terms-pgpay-parent-guardian.json"), "No");

        assertThat(request.getPaymentTerms().getParentToPay()).isEqualTo(PaymentTerms.ParentToPayEnum.N);
        assertThat(request.getParentGuardianDetails()).isNull();
    }

    @Test
    void parent_guardian_should_not_be_sent_without_payment_terms() {
        assertThat(mapped(Fixtures.event("hearing-resulted-payment-terms-pgpay-parent-guardian.json")).getParentGuardianDetails()).isNull();
    }

    @Test
    void without_a_parent_guardian_the_request_should_have_no_parent_guardian_details() {
        assertThat(mapped(Fixtures.event("hearing-resulted-enforcement.json")).getParentGuardianDetails()).isNull();
    }

    @Test
    void schema_check_should_catch_an_invalid_payload() {
        assertThat(LibraContract.hearingResultedRequestViolations("{\"caseUrn\":\"E012345678\",\"nowsDataRequest\":{\"nowsDataItems\":[]}}"))
                .isNotEmpty();
    }

    @Test
    void identifiers_should_be_passed_through_unchanged() {
        final HearingResultedRequest request = mapped(withIdentifiers(" e0123-45678 ", " 12-34567890 "));

        assertThat(request.getCaseUrn()).isEqualTo(" e0123-45678 ");
        assertThat(request.getDefendantDetails().getProsecutorDefendantId()).isEqualTo(" 12-34567890 ");
    }

    @Test
    void descriptive_fields_should_be_truncated_to_gob_limits() {
        final HearingResultedEvent event = withPerson("F".repeat(40), "S".repeat(40), "A".repeat(40), "ZZ9 9ZZ XYZ");

        final HearingResultedRequest request = mapped(event);

        assertThat(request.getDefendantDetails().getForename()).hasSize(35);
        assertThat(request.getDefendantDetails().getSurname()).hasSize(35);
        assertThat(request.getDefendantDetails().getAddress1()).hasSize(35);
        assertThat(request.getDefendantDetails().getPostcode()).isEqualTo("ZZ9 9ZZ ");
    }

    // mapper() neutralises jail-days-result-codes (noJailDays()): this is "N" because no code is in that set here,
    // not because SC itself is exempt - see prison_sentence_indicator_should_be_y_... below for the real CIMD-4253 rule
    @Test
    void safe_defaults_should_be_applied() {
        final HearingResultedRequest request = mapped(Fixtures.event("hearing-resulted-enforcement.json"));

        assertThat(request.getEnforcement().getPrisonSentenceIndicator().getValue()).isEqualTo("N");
    }

    // feature 004 T013 (CIMD-4251 AC2): no payment terms result -> no paymentTerms, and still a valid request
    @Test
    void without_a_payment_terms_result_the_request_should_have_no_payment_terms() {
        final HearingResultedRequest request = mapped(Fixtures.event("hearing-resulted-enforcement.json"));

        assertThat(request.getPaymentTerms()).isNull();
        final String json = PayloadJson.MAPPER.writeValueAsString(request);
        assertThat(json).doesNotContain("paymentTerms");
        assertThat(LibraContract.hearingResultedRequestViolations(json)).isEmpty();
    }

    @Test
    void case_urn_longer_than_36_should_fail_mapping() {
        assertFailure(withIdentifiers("E".repeat(37), "1234567890"), MappingFailureReason.CASE_URN_INVALID);
    }

    // boundary: the contract's maxLength is 36, so 36 characters are sent unchanged (never truncated)
    @Test
    void case_urn_and_account_number_of_exactly_36_should_be_sent_unchanged() {
        final String caseUrn = "E".repeat(36);
        final String accountNumber = "9".repeat(36);

        final HearingResultedRequest request = mapped(withIdentifiers(caseUrn, accountNumber));

        assertThat(request.getCaseUrn()).isEqualTo(caseUrn);
        assertThat(request.getDefendantDetails().getProsecutorDefendantId()).isEqualTo(accountNumber);
        assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(request))).isEmpty();
    }

    @Test
    void blank_case_urn_should_fail_mapping() {
        assertFailure(withIdentifiers("  ", "1234567890"), MappingFailureReason.CASE_URN_INVALID);
    }

    @Test
    void missing_case_urn_should_fail_mapping() {
        assertFailure(withIdentifiers(null, "1234567890"), MappingFailureReason.CASE_URN_INVALID);
    }

    @Test
    void blank_account_number_should_fail_mapping() {
        assertFailure(withIdentifiers("E012345678", " "), MappingFailureReason.PROSECUTOR_DEFENDANT_ID_MISSING);
    }

    // a person defendant without person details, or a defendant with neither shape, has no address to send
    @Test
    void defendant_without_person_details_or_address_should_fail_mapping() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final Defendant d = pc.defendants().getFirst();
        final PersonDetails p = d.personDefendant().personDetails();
        final PersonDetails noAddress = new PersonDetails(p.firstName(), p.lastName(), p.dateOfBirth(), p.nationalInsuranceNumber(),
                null, p.contact());

        assertFailure(withDefendant(base, new Defendant(d.id(), d.masterDefendantId(), d.prosecutionAuthorityReference(),
                new HearingResultedEvent.PersonDefendant(null), null, d.defendantCaseJudicialResults(), d.offences())),
                MappingFailureReason.ADDRESS1_MISSING);
        assertFailure(withDefendant(base, new Defendant(d.id(), d.masterDefendantId(), d.prosecutionAuthorityReference(),
                null, null, d.defendantCaseJudicialResults(), d.offences())), MappingFailureReason.ADDRESS1_MISSING);
        assertFailure(withDefendant(base, new Defendant(d.id(), d.masterDefendantId(), d.prosecutionAuthorityReference(),
                new HearingResultedEvent.PersonDefendant(noAddress), null, d.defendantCaseJudicialResults(), d.offences())),
                MappingFailureReason.ADDRESS1_MISSING);
    }

    // an identifier is never shortened (data-model.md §2): an over-length NINO is left out, a valid one passed through
    @Test
    void over_length_national_insurance_number_should_be_left_out_not_truncated() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final Defendant d = base.hearing().prosecutionCases().getFirst().defendants().getFirst();
        final PersonDetails p = d.personDefendant().personDetails();
        final PersonDetails person = new PersonDetails(p.firstName(), p.lastName(), p.dateOfBirth(), "QQ123456CX", p.address(), p.contact());

        final HearingResultedRequest request = mapped(withDefendant(base, new Defendant(d.id(), d.masterDefendantId(),
                d.prosecutionAuthorityReference(), new HearingResultedEvent.PersonDefendant(person), null,
                d.defendantCaseJudicialResults(), d.offences())));

        assertThat(request.getDefendantDetails().getNationalInsuranceNumber()).isNull();
        assertThat(mapped(base).getDefendantDetails().getNationalInsuranceNumber()).isEqualTo(p.nationalInsuranceNumber());
    }

    @Test
    void defendant_without_contact_details_should_be_sent_without_telephone_numbers() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final Defendant d = base.hearing().prosecutionCases().getFirst().defendants().getFirst();
        final PersonDetails p = d.personDefendant().personDetails();
        final PersonDetails person = new PersonDetails(p.firstName(), p.lastName(), p.dateOfBirth(), p.nationalInsuranceNumber(),
                p.address(), null);

        final HearingResultedRequest request = mapped(withDefendant(base, new Defendant(d.id(), d.masterDefendantId(),
                d.prosecutionAuthorityReference(), new HearingResultedEvent.PersonDefendant(person), null,
                d.defendantCaseJudicialResults(), d.offences())));

        assertThat(request.getDefendantDetails().getHomeTelephoneNumber()).isNull();
        assertThat(request.getDefendantDetails().getWorkTelephoneNumber()).isNull();
        assertThat(request.getDefendantDetails().getMobileTelephoneNumber()).isNull();
        assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(request))).isEmpty();
    }

    // R7: the NOWS data items are asked for only when the selector found some; the codes are sent as GOB codes
    @Test
    void nows_data_request_should_be_sent_when_items_are_needed_with_the_gob_codes() {
        final NowsDataRequest nowsDataRequest = new NowsDataRequest()
                .nowsDataItems(new LinkedHashSet<>(List.of(new NowsDataItemRequest()
                        .name(NowsDataItemName.ACCOUNT_BALANCE))));
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = mapper().map(event, select(event), SC_AND_WC, Optional.of(nowsDataRequest));

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class, mapped -> {
            assertThat(mapped.request().getNowsDataRequest()).isEqualTo(nowsDataRequest);
            assertThat(mapped.request().getResults()).extracting(HearingResult::getResultCode)
                    .containsExactly("SC", "DW");
            assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(mapped.request()))).isEmpty();
        });
    }

    @Test
    void missing_account_number_should_fail_mapping() {
        assertFailure(Fixtures.event("hearing-resulted-missing-account-number.json"), MappingFailureReason.PROSECUTOR_DEFENDANT_ID_MISSING);
    }

    @Test
    void account_number_longer_than_36_should_fail_mapping() {
        assertFailure(withIdentifiers("E012345678", "9".repeat(37)), MappingFailureReason.PROSECUTOR_DEFENDANT_ID_MISSING);
    }

    @Test
    void missing_address1_should_fail_mapping() {
        assertFailure(withPerson("Edward", "Harrison", null, "ZZ99 9ZZ"), MappingFailureReason.ADDRESS1_MISSING);
    }

    // feature 004 T024: a payment terms result the PaymentTermsMapper cannot build a block for is never sent
    @ParameterizedTest
    @ValueSource(strings = {"INSTL", "LUMSI", "PDATE", "PTFOR"})
    void payment_terms_result_without_a_block_should_be_unsendable(final String shortCode) {
        final ResolvedCodes codes = new ResolvedCodes(List.of(shortCode), new LinkedHashSet<>(List.of(shortCode)), List.of());
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = mapper().map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Failed.class, f -> {
            assertThat(f.reason()).isEqualTo(MappingFailureReason.PAYMENT_TERMS_UNREADABLE);
            assertThat(f.detail()).isEqualTo(shortCode + " result detail missing");
        });
    }

    // feature 004 T024: the block built by PaymentTermsMapper is sent, and the request stays valid
    @Test
    void payment_terms_block_should_be_added_to_the_request() {
        final PaymentTermsProperties properties = new PaymentTermsProperties();
        properties.getPrompts().setPayByDate(List.of("test-pay-by-date"));
        properties.getPrompts().setPaymentCardRequired(List.of("test-payment-card-required"));
        properties.getPrompts().setParentGuardianToPay(List.of("test-parent-guardian-to-pay"));
        properties.setYesValues(List.of("Yes"));
        properties.setNoValues(List.of("No"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "PDATE", "PDATE", false, LocalDate.of(2026, 5, 3),
                List.of(new HearingResultedEvent.JudicialResultPrompt("test-pay-by-date", "pay by", "2031-05-16")))), List.of());
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(properties, new PaymentValueParser(properties)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class, m -> {
            assertThat(m.request().getPaymentTerms().getPaymentDueDate()).isEqualTo(LocalDate.of(2031, 5, 16));
            assertThat(m.request().getResults()).extracting(r -> r.getResultCode()).containsExactly("PDATE");
            assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(m.request()))).isEmpty();
        });
    }

    // CIMD-4695/CIMD-4253: the "for" prompt's "<N> Days|Weeks|Months|Years" value (real CW payload, CIMD-4695 comment)
    @Test
    void jail_days_should_be_set_on_a_cw_result_when_its_duration_can_be_read() {
        final HearingResultProperties properties = new HearingResultProperties();
        properties.setJailDaysPromptReferences(List.of("for"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "CW", "CW", false, LocalDate.of(2026, 5, 3),
                List.of(new HearingResultedEvent.JudicialResultPrompt("for", "For", "20 Days")))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), new JailDaysResolver(properties), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class, m -> assertThat(m.request().getResults()).singleElement()
                .satisfies(r -> {
                    assertThat(r.getResultCode()).isEqualTo("CW");
                    assertThat(r.getJailDays().intValue()).isEqualTo(20);
                }));
    }

    @Test
    void submission_should_be_unsendable_when_a_cw_result_has_no_jail_days_duration() {
        final HearingResultProperties properties = new HearingResultProperties();
        properties.setJailDaysPromptReferences(List.of("for"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(
                List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), "CW", "CW", false, LocalDate.of(2026, 5, 3))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), new JailDaysResolver(properties), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Failed.class, f -> {
            assertThat(f.reason()).isEqualTo(MappingFailureReason.JAIL_DAYS_MISSING);
            assertThat(f.detail()).isEqualTo("CW jail days prompt missing");
        });
    }

    // CIMD-4253 AC1/AC6: "Y" once at the enforcement level when any result is CW or SC - tested here with SC
    @Test
    void prison_sentence_indicator_should_be_y_when_an_sc_result_is_present() {
        final HearingResultProperties properties = new HearingResultProperties();
        properties.setJailDaysPromptReferences(List.of("for"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "SC", "SC", false, LocalDate.of(2026, 5, 3),
                List.of(new HearingResultedEvent.JudicialResultPrompt("for", "For", "20 Days")))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), new JailDaysResolver(properties), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class,
                m -> assertThat(m.request().getEnforcement().getPrisonSentenceIndicator().getValue()).isEqualTo("Y"));
    }

    // CIMD-4253 AC5: every other resultCode leaves the indicator "N"
    @Test
    void prison_sentence_indicator_should_be_n_without_a_cw_or_sc_result() {
        final HearingResultProperties properties = new HearingResultProperties();
        final ResolvedCodes codes = ResolvedCodes.fromResults(
                List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(), "SUMM", "SUMM", false, LocalDate.of(2026, 5, 3))),
                List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), new JailDaysResolver(properties), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class,
                m -> assertThat(m.request().getEnforcement().getPrisonSentenceIndicator().getValue()).isEqualTo("N"));
    }

    // CIMD-4256: a result definition's own direct enforcerCode value is used straight, no prompt or fixed-list read
    @Test
    void direct_enforcer_code_on_the_result_definition_should_be_set_on_the_result() {
        final UUID definitionId = UUID.randomUUID();
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findResultDefinition(definitionId, LocalDate.of(2026, 5, 3)))
                .thenReturn(Optional.of(new ResultDefinition("ABDC", null, "Enforcement", "500", List.of())));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(
                new ResolvedResult(null, UUID.randomUUID(), definitionId, "ABDC", "ABDC", false, LocalDate.of(2026, 5, 3))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                new EnforcerCodeResolver(referenceData, new HearingResultProperties()), noTransferLjaCode()).map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class, m -> assertThat(m.request().getResults()).singleElement()
                .satisfies(r -> assertThat(r.getEnforcerCode()).isEqualByComparingTo(BigDecimal.valueOf(500))));
    }

    // CIMD-4256: an Enforcement-group definition without a direct value falls back to its prompt + fixed list
    @Test
    void prompt_enforcer_code_should_be_resolved_via_the_fixed_list() {
        final UUID definitionId = UUID.randomUUID();
        final UUID fixedListId = UUID.randomUUID();
        final LocalDate on = LocalDate.of(2026, 5, 3);
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findResultDefinition(definitionId, on)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", fixedListId)))));
        when(referenceData.findFixedListCode(fixedListId, on, "Bail Warrant – Dated")).thenReturn(Optional.of("906"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), definitionId, "BWTD", "BWTD",
                false, on, List.of(new HearingResultedEvent.JudicialResultPrompt("enforcerCode", "Enforcer code", "Bail Warrant – Dated")))),
                List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                new EnforcerCodeResolver(referenceData, new HearingResultProperties()), noTransferLjaCode()).map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class, m -> assertThat(m.request().getResults()).singleElement()
                .satisfies(r -> assertThat(r.getEnforcerCode()).isEqualByComparingTo(BigDecimal.valueOf(906))));
    }

    // CIMD-4256 AC4: a mandatory enforcerCode prompt that was never captured makes the submission unsendable
    @Test
    void missing_enforcer_code_prompt_should_make_the_submission_unsendable() {
        final UUID definitionId = UUID.randomUUID();
        final UUID fixedListId = UUID.randomUUID();
        final LocalDate on = LocalDate.of(2026, 5, 3);
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findResultDefinition(definitionId, on)).thenReturn(Optional.of(new ResultDefinition(
                "BWTD", null, "Enforcement", null, List.of(new ResultDefinition.Prompt("enforcerCode", fixedListId)))));
        final ResolvedCodes codes = ResolvedCodes.fromResults(
                List.of(new ResolvedResult(null, UUID.randomUUID(), definitionId, "BWTD", "BWTD", false, on)), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                new EnforcerCodeResolver(referenceData, new HearingResultProperties()), noTransferLjaCode()).map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Failed.class, f -> {
            assertThat(f.reason()).isEqualTo(MappingFailureReason.ENFORCER_CODE_MISSING);
            assertThat(f.detail()).isEqualTo("BWTD enforcerCode prompt missing");
        });
    }

    // CIMD-4256: SUMM is tagged Enforcement in real reference data but has neither a direct enforcerCode nor an
    // enforcerCode-referenced prompt of its own - that must not block the submission, just leave enforcerCode unset.
    @Test
    void summ_result_with_no_enforcer_code_support_should_still_be_mapped() {
        final UUID definitionId = UUID.randomUUID();
        final LocalDate on = LocalDate.of(2026, 5, 3);
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findResultDefinition(definitionId, on))
                .thenReturn(Optional.of(new ResultDefinition("SUMM", null, "Enforcement", null, List.of())));
        final ResolvedCodes codes = ResolvedCodes.fromResults(
                List.of(new ResolvedResult(null, UUID.randomUUID(), definitionId, "SUMM", "SUMM", false, on)), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                new EnforcerCodeResolver(referenceData, new HearingResultProperties()), noTransferLjaCode()).map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class,
                m -> assertThat(m.request().getResults()).singleElement().satisfies(r -> assertThat(r.getEnforcerCode()).isNull()));
    }

    // CIMD-4254: a TFOOUT result's destination-court prompts, matched against reference data, set enforcement.transferLjaCode
    @Test
    void tfoout_result_should_set_transfer_lja_code_on_enforcement() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findLjaCodeByCourtHouseDetails("Lavender Hill Magistrates' Court", "176A Lavender Hill", "London", "SW11 1JU"))
                .thenReturn(Optional.of("2577"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "TFOOUT", "TFOOUT", false, LocalDate.of(2026, 12, 29), List.of(
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEOrganisationName", "Courthouse", "Lavender Hill Magistrates' Court"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEAddress1", "Courthouse", "176A Lavender Hill"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEAddress2", "Courthouse", "London"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEPostCode", "Courthouse", "SW11 1JU")))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                noEnforcerCode(), new TransferLjaCodeResolver(new HearingResultProperties(), referenceData))
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class,
                m -> assertThat(m.request().getEnforcement().getTransferLjaCode()).isEqualByComparingTo(BigDecimal.valueOf(2577)));
    }

    @Test
    void non_tfoout_result_should_not_set_transfer_lja_code() {
        assertThat(mapped(Fixtures.event("hearing-resulted-enforcement.json")).getEnforcement().getTransferLjaCode()).isNull();
    }

    // CIMD-4254: a TFOOUT result whose destination court cannot be matched in reference data makes the submission unsendable
    @Test
    void unresolvable_tfoout_result_should_make_the_submission_unsendable() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findLjaCodeByCourtHouseDetails(any(), any(), any(), any())).thenReturn(Optional.empty());
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "TFOOUT", "TFOOUT", false, LocalDate.of(2026, 12, 29), List.of(
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEOrganisationName", "Courthouse", "Unknown Court"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEAddress1", "Courthouse", "1 Unknown Road"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEAddress2", "Courthouse", "Nowhere"),
                        new HearingResultedEvent.JudicialResultPrompt("hCHOUSEPostCode", "Courthouse", "ZZ1 1ZZ")))), List.of());
        final PaymentTermsProperties paymentTerms = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(paymentTerms, new PaymentValueParser(paymentTerms)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(),
                noEnforcerCode(), new TransferLjaCodeResolver(new HearingResultProperties(), referenceData))
                .map(event, select(event), codes, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Failed.class,
                f -> assertThat(f.reason()).isEqualTo(MappingFailureReason.TRANSFER_LJA_CODE_NOT_IN_LOOKUP));
    }

    // CIMD-4248 AC1, CIMD-4832: no personal defendant -> organisation mapped onto the same defendantDetails object.
    // Fixture values are the literal legalEntityDefendant.organisation payload attached to CIMD-4832, all 5 address
    // lines included, so this is a direct regression test for the exact data reported in the defect.
    @Test
    void organisation_defendant_should_be_mapped_with_organisation_name_and_no_person_fields() {
        final HearingResultedRequest request = mapped(Fixtures.event("hearing-resulted-organisation-defendant.json"));

        assertThat(request.getDefendantDetails()).satisfies(details -> {
            assertThat(details.getProsecutorDefendantId()).isEqualTo("1234567890");
            assertThat(details.getOrganisationName()).isEqualTo("ABC Trading Company Ltd");
            assertThat(details.getForename()).isNull();
            assertThat(details.getSurname()).isNull();
            assertThat(details.getDateOfBirth()).isNull();
            assertThat(details.getNationalInsuranceNumber()).isNull();
            assertThat(details.getAddress1()).isEqualTo("ABC Business Centre");
            assertThat(details.getAddress2()).isEqualTo("Unit 10");
            assertThat(details.getAddress3()).isEqualTo("Industrial Estate");
            assertThat(details.getAddress4()).isEqualTo("Croydon");
            assertThat(details.getAddress5()).isEqualTo("Surrey");
            assertThat(details.getPostcode()).isEqualTo("CR0 4WZ");
            assertThat(details.getWorkTelephoneNumber()).isEqualTo("02099887766");
            assertThat(details.getHomeTelephoneNumber()).isNull();
            assertThat(details.getMobileTelephoneNumber()).isNull();
        });
        assertThat(LibraContract.hearingResultedRequestViolations(PayloadJson.MAPPER.writeValueAsString(request))).isEmpty();
    }

    @Test
    void missing_court_centre_code_should_fail_mapping() {
        assertFailure(withCourtCentre(null), MappingFailureReason.COURT_HEARING_LOCATION_INVALID);
    }

    @Test
    void court_centre_code_longer_than_7_should_fail_mapping() {
        assertFailure(withCourtCentre(new HearingResultedEvent.CourtCentre("B01LY001")), MappingFailureReason.COURT_HEARING_LOCATION_INVALID);
    }

    @Test
    void court_hearing_location_should_be_the_courtrooms_ou_code_when_reference_data_maps_the_room() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        when(referenceData.findCourtroomOuCode(any())).thenReturn(Optional.of("B01LY01"));
        final PaymentTermsProperties properties = new PaymentTermsProperties();
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(properties, new PaymentValueParser(properties)),
                new CourtHearingLocationResolver(referenceData), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(), noEnforcerCode(), noTransferLjaCode()).map(event, select(event), SC_AND_WC,
                Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Mapped.class,
                m -> assertThat(m.request().getCourtHearingLocation()).isEqualTo("B01LY01"));
    }

    @Test
    void courtroom_should_not_be_looked_up_when_the_share_cannot_be_sent() {
        final ReferenceDataClient referenceData = mock(ReferenceDataClient.class);
        final PaymentTermsProperties properties = new PaymentTermsProperties();
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent event = new HearingResultedEvent(base.hearing(), false, base.sharedTime(), null);

        new HearingResultedRequestMapper(new PaymentTermsMapper(properties, new PaymentValueParser(properties)),
                new CourtHearingLocationResolver(referenceData), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(), noEnforcerCode(), noTransferLjaCode()).map(event, select(event), SC_AND_WC,
                Optional.empty());

        verifyNoInteractions(referenceData);
    }

    @Test
    void missing_hearing_day_should_fail_mapping() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        assertFailure(new HearingResultedEvent(base.hearing(), false, base.sharedTime(), null), MappingFailureReason.DATE_OF_HEARING_MISSING);
    }

    @Test
    void over_length_telephone_numbers_should_be_left_out_not_truncated() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final Defendant d = pc.defendants().getFirst();
        final PersonDetails p = d.personDefendant().personDetails();
        final PersonDetails person = new PersonDetails(p.firstName(), p.lastName(), p.dateOfBirth(), p.nationalInsuranceNumber(),
                p.address(), new HearingResultedEvent.Contact("0".repeat(36), null, "07700900123"));
        final Defendant defendant = new Defendant(d.id(), d.masterDefendantId(), d.prosecutionAuthorityReference(),
                new HearingResultedEvent.PersonDefendant(person), null, d.defendantCaseJudicialResults(), d.offences());

        final HearingResultedRequest request = mapped(replaceCase(base,
                new HearingResultedEvent.ProsecutionCase(pc.id(), pc.prosecutionCaseIdentifier(), List.of(defendant))));

        assertThat(request.getDefendantDetails().getHomeTelephoneNumber()).isNull();
        assertThat(request.getDefendantDetails().getMobileTelephoneNumber()).isEqualTo("07700900123");
    }

    private static HearingResultedEvent withCourtCentre(final HearingResultedEvent.CourtCentre courtCentre) {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.Hearing h = base.hearing();
        return new HearingResultedEvent(new HearingResultedEvent.Hearing(h.id(), courtCentre, h.prosecutionCases(),
                h.defendantJudicialResults(), h.courtApplications()), false, base.sharedTime(), base.hearingDay());
    }

    private static void assertFailure(final HearingResultedEvent event, final MappingFailureReason reason) {
        final MappingResult result = mapper().map(event, select(event), SC_AND_WC, Optional.empty());

        assertThat(result).isInstanceOfSatisfying(MappingResult.Failed.class, f -> {
            assertThat(f.reason()).isEqualTo(reason);
            assertThat(f.detail()).doesNotContain("Edward", "Harrison", "1 High Street"); // no PII in failure detail
        });
    }

    private static HearingResultedRequest mapped(final HearingResultedEvent event) {
        final MappingResult result = mapper().map(event, select(event), SC_AND_WC, Optional.empty());
        assertThat(result).isInstanceOf(MappingResult.Mapped.class);
        return ((MappingResult.Mapped) result).request();
    }

    /** A PDATE payment terms result whose parent-or-guardian-to-pay prompt is {@code parentToPay} ("Yes" / "No"). */
    private static HearingResultedRequest mappedWithPaymentTerms(final HearingResultedEvent event, final String parentToPay) {
        final PaymentTermsProperties properties = new PaymentTermsProperties();
        properties.getPrompts().setPayByDate(List.of("test-pay-by-date"));
        properties.getPrompts().setPaymentCardRequired(List.of("test-payment-card-required"));
        properties.getPrompts().setParentGuardianToPay(List.of("test-parent-guardian-to-pay"));
        properties.setYesValues(List.of("Yes"));
        properties.setNoValues(List.of("No"));
        final ResolvedCodes codes = ResolvedCodes.fromResults(List.of(new ResolvedResult(null, UUID.randomUUID(), UUID.randomUUID(),
                "PDATE", "PDATE", false, LocalDate.of(2026, 5, 3),
                List.of(new HearingResultedEvent.JudicialResultPrompt("test-pay-by-date", "pay by", "2031-05-16"),
                        new HearingResultedEvent.JudicialResultPrompt("test-parent-guardian-to-pay", "parent to pay", parentToPay)))),
                List.of());
        final MappingResult result = new HearingResultedRequestMapper(new PaymentTermsMapper(properties, new PaymentValueParser(properties)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(), noEnforcerCode(), noTransferLjaCode())
                .map(event, select(event), codes, Optional.empty());
        assertThat(result).isInstanceOf(MappingResult.Mapped.class);
        return ((MappingResult.Mapped) result).request();
    }

    private static HearingResultedRequestMapper mapper() {
        final PaymentTermsProperties properties = new PaymentTermsProperties();
        return new HearingResultedRequestMapper(new PaymentTermsMapper(properties, new PaymentValueParser(properties)),
                noCourtroomMapping(), nextHearingMapper(), new ParentGuardianMapper(), new EmployerDetailsMapper(new HearingResultProperties()), noJailDays(), noEnforcerCode(), noTransferLjaCode());
    }

    /** Reference data with no courtroom mapping: courtHearingLocation is the court centre's own code. */
    private static CourtHearingLocationResolver noCourtroomMapping() {
        return new CourtHearingLocationResolver(mock(ReferenceDataClient.class));
    }

    /** No GOB code taken as CW/SC (jailDays and prisonSentenceIndicator both): the SC fixtures here are unrelated to
     * CIMD-4253/CIMD-4695, which have their own dedicated tests. */
    private static JailDaysResolver noJailDays() {
        final HearingResultProperties properties = new HearingResultProperties();
        properties.setJailDaysResultCodes(List.of());
        return new JailDaysResolver(properties);
    }

    /** Reference data with no result definition for any judicialResultTypeId: no result here ever gets an
     * enforcerCode (CIMD-4256 fixtures are unrelated to this mapper's other tests, which have their own). */
    private static EnforcerCodeResolver noEnforcerCode() {
        return new EnforcerCodeResolver(mock(ReferenceDataClient.class), new HearingResultProperties());
    }

    /** No GOB code taken as TFOOUT here: CIMD-4254 fixtures are unrelated to this mapper's other tests, which have
     * their own dedicated tests. */
    private static TransferLjaCodeResolver noTransferLjaCode() {
        return new TransferLjaCodeResolver(new HearingResultProperties(), mock(ReferenceDataClient.class));
    }

    private static SelectionResult.Selected select(final HearingResultedEvent event) {
        final HearingResultedEvent.ProsecutionCase prosecutionCase = event.hearing().prosecutionCases().getFirst();
        return new SelectionResult.Selected(prosecutionCase, prosecutionCase.defendants().getFirst());
    }

    private static HearingResultedEvent withIdentifiers(final String caseUrn, final String accountNumber) {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final Defendant d = pc.defendants().getFirst();
        final Defendant defendant = new Defendant(d.id(), d.masterDefendantId(), accountNumber, d.personDefendant(),
                d.legalEntityDefendant(), d.defendantCaseJudicialResults(), d.offences());
        final HearingResultedEvent.ProsecutionCase prosecutionCase = new HearingResultedEvent.ProsecutionCase(pc.id(),
                new HearingResultedEvent.ProsecutionCaseIdentifier(caseUrn, pc.prosecutionCaseIdentifier().prosecutionAuthorityOUCode()),
                List.of(defendant));
        return replaceCase(base, prosecutionCase);
    }

    private static HearingResultedEvent withPerson(final String firstName, final String lastName, final String address1,
                                                   final String postcode) {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final Defendant d = pc.defendants().getFirst();
        final PersonDetails p = d.personDefendant().personDetails();
        final HearingResultedEvent.Address a = p.address();
        final PersonDetails person = new PersonDetails(firstName, lastName, p.dateOfBirth(), p.nationalInsuranceNumber(),
                new HearingResultedEvent.Address(address1, a.address2(), a.address3(), a.address4(), a.address5(), postcode), p.contact());
        final Defendant defendant = new Defendant(d.id(), d.masterDefendantId(), d.prosecutionAuthorityReference(),
                new HearingResultedEvent.PersonDefendant(person), null, d.defendantCaseJudicialResults(), d.offences());
        return replaceCase(base, new HearingResultedEvent.ProsecutionCase(pc.id(), pc.prosecutionCaseIdentifier(), List.of(defendant)));
    }

    private static HearingResultedEvent withDefendant(final HearingResultedEvent base, final Defendant defendant) {
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        return replaceCase(base, new HearingResultedEvent.ProsecutionCase(pc.id(), pc.prosecutionCaseIdentifier(), List.of(defendant)));
    }

    private static HearingResultedEvent replaceCase(final HearingResultedEvent base, final HearingResultedEvent.ProsecutionCase pc) {
        final HearingResultedEvent.Hearing h = base.hearing();
        return new HearingResultedEvent(new HearingResultedEvent.Hearing(h.id(), h.courtCentre(), List.of(pc),
                h.defendantJudicialResults(), h.courtApplications()), base.isReshare(), base.sharedTime(), base.hearingDay());
    }

    // CIMD-4668: these mappings carry no next hearing result read from prompts, so reference data is never asked
    private static NextHearingMapper nextHearingMapper() {
        final HearingResultProperties nextHearingProperties = new HearingResultProperties();
        return new NextHearingMapper(nextHearingProperties,
                new NextHearingPromptResolver(nextHearingProperties, org.mockito.Mockito.mock(uk.gov.hmcts.cp.client.ReferenceDataClient.class)));
    }
}
