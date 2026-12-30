package uk.gov.hmcts.cp.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.event.HearingResultedEvent;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Address;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Contact;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Defendant;
import uk.gov.hmcts.cp.event.HearingResultedEvent.Organisation;
import uk.gov.hmcts.cp.event.HearingResultedEvent.PersonDetails;
import uk.gov.hmcts.cp.openapi.model.DefendantDetails;
import uk.gov.hmcts.cp.openapi.model.EnforcementDetails;
import uk.gov.hmcts.cp.openapi.model.HearingResult;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.openapi.model.NowsDataRequest;
import uk.gov.hmcts.cp.service.ResolvedCodes;
import uk.gov.hmcts.cp.service.SelectionResult;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * Builds the iteration-1 minimum {@code HearingResultedRequest} (data-model.md §2).
 * <ul>
 *   <li>{@code caseUrn} and {@code prosecutorDefendantId} are passed through unchanged. Only their
 *       presence and length (≤ 36) are checked, and a failure makes the submission unsendable
 *       (constitution Principle VI).</li>
 *   <li>Names and addresses are truncated to GOB's limits.</li>
 *   <li>{@code nowsDataRequest} is set only when at least one NOWS item is needed (R7).</li>
 *   <li>{@code paymentTerms} comes from {@link PaymentTermsMapper} (feature 004, CIMD-4251): sent only for a payment
 *       terms result, omitted with none (AC2), and the share is unsendable when the block cannot be built.</li>
 *   <li>{@code enforcement.nextHearingDate} and {@code nextHearingCourtCode} come from {@link NextHearingMapper}
 *       (CIMD-4668): sent with an enforcement next-hearing result (AEC, BWTD, SUMM, CWN).</li>
 *   <li>{@code employerDetails} comes from {@link EmployerDetailsMapper} (CIMD-4836, CIMD-4249): sent only when
 *       employerName, employerReference and employerAddress1 are all captured on a resulted judicial result;
 *       omitted otherwise.</li>
 *   <li>{@code parentGuardianDetails} comes from {@link ParentGuardianMapper} (CIMD-4250, CIMD-4746): sent only when
 *       {@code paymentTerms.parentToPay} is Y, CP flags the defendant {@code isYouth} and a parent or guardian is recorded against them;
 *       omitted otherwise.</li>
 *   <li>{@code results[].jailDays} and {@code enforcement.prisonSentenceIndicator} come from {@link JailDaysResolver}
 *       (CIMD-4695, CIMD-4253): "Y" and a CW or SC result's captured duration converted to days when either is
 *       present, "N" otherwise; the share is unsendable when a CW/SC result's duration cannot be read (AC7).</li>
 *   <li>{@code results[].enforcerCode} comes from {@link EnforcerCodeResolver} (CIMD-4256): set only for an
 *       Enforcement-group result, read entirely from reference data (a direct value, or the prompt's fixed-list
 *       code); the share is unsendable when it cannot be resolved (AC4/AC5).</li>
 *   <li>{@code enforcement.transferLjaCode} comes from {@link TransferLjaCodeResolver} (CIMD-4254): set only for a
 *       TFOOUT result, from its own destination-court prompts matched against reference data; the share is
 *       unsendable when a TFOOUT result's transferLjaCode cannot be resolved.</li>
 *   <li>An organisation defendant (CIMD-4248, CIMD-4832) is mapped onto the same {@code defendantDetails} object as a
 *       person: {@code organisationName} in place of {@code forename}/{@code surname}, no date of birth or NINO.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class HearingResultedRequestMapper {

    private static final int IDENTIFIER_MAX = 36;
    private static final int NAME_MAX = 35;
    private static final int ADDRESS_MAX = 35;
    private static final int POSTCODE_MAX = 8;
    private static final int TELEPHONE_MAX = 35;
    private static final int NINO_MAX = 9;
    private static final int COURT_HEARING_LOCATION_MAX = 7;

    private final PaymentTermsMapper paymentTermsMapper;
    private final CourtHearingLocationResolver courtHearingLocationResolver;
    private final NextHearingMapper nextHearingMapper;
    private final ParentGuardianMapper parentGuardianMapper;
    private final EmployerDetailsMapper employerDetailsMapper;
    private final JailDaysResolver jailDaysResolver;
    private final EnforcerCodeResolver enforcerCodeResolver;
    private final TransferLjaCodeResolver transferLjaCodeResolver;

    public MappingResult map(final HearingResultedEvent event, final SelectionResult.Selected selection,
                             final ResolvedCodes codes, final Optional<NowsDataRequest> nowsDataRequest) {
        final String caseUrn = selection.prosecutionCase().prosecutionCaseIdentifier().caseURN();
        final Defendant defendant = selection.defendant();
        final String courtCentreCode = event.hearing().courtCentre() != null ? event.hearing().courtCentre().code() : null;
        final MappingResult result;
        if (isBlank(caseUrn) || caseUrn.length() > IDENTIFIER_MAX) {
            result = failed(MappingFailureReason.CASE_URN_INVALID, "caseUrn blank or longer than " + IDENTIFIER_MAX);
        } else if (isBlank(defendant.prosecutionAuthorityReference()) || defendant.prosecutionAuthorityReference().length() > IDENTIFIER_MAX) {
            result = failed(MappingFailureReason.PROSECUTOR_DEFENDANT_ID_MISSING,
                    "defendant prosecutionAuthorityReference blank or longer than " + IDENTIFIER_MAX);
        } else if (addressOf(defendant) == null || isBlank(addressOf(defendant).address1())) {
            result = failed(MappingFailureReason.ADDRESS1_MISSING, "defendant address1 missing");
        } else if (event.hearingDay() == null) {
            result = failed(MappingFailureReason.DATE_OF_HEARING_MISSING, "event hearingDay missing");
        } else if (isBlank(courtCentreCode) || courtCentreCode.length() > COURT_HEARING_LOCATION_MAX) {
            result = failed(MappingFailureReason.COURT_HEARING_LOCATION_INVALID,
                    "hearing courtCentre.code missing or longer than " + COURT_HEARING_LOCATION_MAX);
        } else {
            // CIMD-4667: the courtroom's OU code, looked up only once the share is otherwise sendable
            final String courtHearingLocation = courtHearingLocationResolver.resolve(event.hearing().courtCentre());
            result = switch (transferLjaCodeResolver.resolve(codes)) {
                case TransferLjaCodeOutcome.Unsendable unsendable -> failed(unsendable.reason(), unsendable.detail());
                case TransferLjaCodeOutcome.None _ ->
                        mapJailDays(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest, Optional.empty());
                case TransferLjaCodeOutcome.Resolved resolved ->
                        mapJailDays(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest,
                                Optional.of(resolved.transferLjaCode()));
            };
        }
        return result;
    }

    private MappingResult mapJailDays(final HearingResultedEvent event, final String caseUrn, final String courtHearingLocation,
                                      final Defendant defendant, final ResolvedCodes codes, final Optional<NowsDataRequest> nowsDataRequest,
                                      final Optional<BigDecimal> transferLjaCode) {
        return switch (jailDaysResolver.resolve(codes)) {
            case JailDaysOutcome.Unsendable unsendable -> failed(unsendable.reason(), unsendable.detail());
            case JailDaysOutcome.None _ ->
                    mapEnforcerCode(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest, transferLjaCode, Map.of());
            case JailDaysOutcome.Resolved resolved ->
                    mapEnforcerCode(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest, transferLjaCode,
                            resolved.jailDaysByCode());
        };
    }

    private MappingResult mapEnforcerCode(final HearingResultedEvent event, final String caseUrn, final String courtHearingLocation,
                                          final Defendant defendant, final ResolvedCodes codes, final Optional<NowsDataRequest> nowsDataRequest,
                                          final Optional<BigDecimal> transferLjaCode, final Map<String, BigDecimal> jailDaysByCode) {
        return switch (enforcerCodeResolver.resolve(codes)) {
            case EnforcerCodeOutcome.Unsendable unsendable -> failed(unsendable.reason(), unsendable.detail());
            case EnforcerCodeOutcome.None _ -> mapPaymentTerms(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest,
                    transferLjaCode, jailDaysByCode, Map.of());
            case EnforcerCodeOutcome.Resolved resolved -> mapPaymentTerms(event, caseUrn, courtHearingLocation, defendant, codes,
                    nowsDataRequest, transferLjaCode, jailDaysByCode, resolved.enforcerCodeByCode());
        };
    }

    private MappingResult mapPaymentTerms(final HearingResultedEvent event, final String caseUrn, final String courtHearingLocation,
                                          final Defendant defendant, final ResolvedCodes codes, final Optional<NowsDataRequest> nowsDataRequest,
                                          final Optional<BigDecimal> transferLjaCode, final Map<String, BigDecimal> jailDaysByCode,
                                          final Map<String, BigDecimal> enforcerCodeByCode) {
        return switch (paymentTermsMapper.map(codes)) {
            case PaymentTermsOutcome.Unsendable unsendable -> failed(unsendable.reason(), unsendable.detail());
            case PaymentTermsOutcome.Block block -> {
                final HearingResultedRequest request = build(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest,
                        transferLjaCode, jailDaysByCode, enforcerCodeByCode).paymentTerms(block.block());
                // CIMD-4746: only a youth's parent or guardian who is to pay
                parentGuardianMapper.map(defendant, block.block()).ifPresent(request::parentGuardianDetails);
                yield new MappingResult.Mapped(request);
            }
            case PaymentTermsOutcome.None _ -> new MappingResult.Mapped(
                    build(event, caseUrn, courtHearingLocation, defendant, codes, nowsDataRequest, transferLjaCode, jailDaysByCode,
                            enforcerCodeByCode));
        };
    }

    private HearingResultedRequest build(final HearingResultedEvent event, final String caseUrn, final String courtHearingLocation,
                                                final Defendant defendant, final ResolvedCodes codes,
                                                final Optional<NowsDataRequest> nowsDataRequest, final Optional<BigDecimal> transferLjaCode,
                                                final Map<String, BigDecimal> jailDaysByCode, final Map<String, BigDecimal> enforcerCodeByCode) {
        final EnforcementDetails enforcement = nextHearingMapper.apply(new EnforcementDetails().prisonSentenceIndicator(
                        jailDaysResolver.includesPrisonSentence(codes)
                                ? EnforcementDetails.PrisonSentenceIndicatorEnum.Y : EnforcementDetails.PrisonSentenceIndicatorEnum.N),
                        codes);
        transferLjaCode.ifPresent(enforcement::transferLjaCode);
        final HearingResultedRequest request = new HearingResultedRequest()
                .caseUrn(caseUrn)
                .dateOfHearing(event.hearingDay())
                .courtHearingLocation(courtHearingLocation)
                .defendantDetails(defendantDetails(defendant))
                .enforcement(enforcement);
        codes.gobCodes().forEach(code -> request.addResultsItem(
                new HearingResult().resultCode(code).jailDays(jailDaysByCode.get(code)).enforcerCode(enforcerCodeByCode.get(code))));
        nowsDataRequest.ifPresent(request::nowsDataRequest);
        employerDetailsMapper.map(codes).ifPresent(request::employerDetails);
        return request;
    }

    private static DefendantDetails defendantDetails(final Defendant defendant) {
        return defendant.personDefendant() != null ? personDefendantDetails(defendant) : organisationDefendantDetails(defendant);
    }

    private static DefendantDetails personDefendantDetails(final Defendant defendant) {
        final PersonDetails person = defendant.personDefendant().personDetails();
        final Address address = person.address();
        final Contact contact = person.contact() != null ? person.contact() : new Contact(null, null, null);
        final String nino = person.nationalInsuranceNumber();
        return new DefendantDetails()
                .prosecutorDefendantId(defendant.prosecutionAuthorityReference())
                .forename(Truncate.toMaxLength(person.firstName(), NAME_MAX))
                .surname(Truncate.toMaxLength(person.lastName(), NAME_MAX))
                .dateOfBirth(person.dateOfBirth())
                .nationalInsuranceNumber(withinLimit(nino, NINO_MAX))
                .address1(Truncate.toMaxLength(address.address1(), ADDRESS_MAX))
                .address2(Truncate.toMaxLength(address.address2(), ADDRESS_MAX))
                .address3(Truncate.toMaxLength(address.address3(), ADDRESS_MAX))
                .address4(Truncate.toMaxLength(address.address4(), ADDRESS_MAX))
                .address5(Truncate.toMaxLength(address.address5(), ADDRESS_MAX))
                .postcode(Truncate.toMaxLength(address.postcode(), POSTCODE_MAX))
                // a shortened number is a wrong number: an over-length value is left out, never truncated (data-model.md §2)
                .homeTelephoneNumber(withinLimit(contact.home(), TELEPHONE_MAX))
                .workTelephoneNumber(withinLimit(contact.work(), TELEPHONE_MAX))
                .mobileTelephoneNumber(withinLimit(contact.mobile(), TELEPHONE_MAX));
    }

    // CIMD-4248/CIMD-4832: no personal defendant recorded -> the organisation is mapped onto the same
    // defendantDetails object, organisationName in place of forename/surname; GOB cannot take a date of birth or
    // NINO for an organisation, and only its work telephone number is captured (AC1).
    private static DefendantDetails organisationDefendantDetails(final Defendant defendant) {
        final Organisation organisation = defendant.legalEntityDefendant().organisation();
        final Address address = organisation.address();
        final Contact contact = organisation.contact() != null ? organisation.contact() : new Contact(null, null, null);
        return new DefendantDetails()
                .prosecutorDefendantId(defendant.prosecutionAuthorityReference())
                .organisationName(Truncate.toMaxLength(organisation.name(), NAME_MAX))
                .address1(Truncate.toMaxLength(address.address1(), ADDRESS_MAX))
                .address2(Truncate.toMaxLength(address.address2(), ADDRESS_MAX))
                .address3(Truncate.toMaxLength(address.address3(), ADDRESS_MAX))
                .address4(Truncate.toMaxLength(address.address4(), ADDRESS_MAX))
                .address5(Truncate.toMaxLength(address.address5(), ADDRESS_MAX))
                .postcode(Truncate.toMaxLength(address.postcode(), POSTCODE_MAX))
                .workTelephoneNumber(withinLimit(contact.work(), TELEPHONE_MAX));
    }

    private static Address addressOf(final Defendant defendant) {
        return defendant.personDefendant() != null && defendant.personDefendant().personDetails() != null
                ? defendant.personDefendant().personDetails().address()
                : defendant.legalEntityDefendant() != null && defendant.legalEntityDefendant().organisation() != null
                        ? defendant.legalEntityDefendant().organisation().address() : null;
    }

    private static String withinLimit(final String value, final int maxLength) {
        return value != null && value.length() <= maxLength ? value : null;
    }

    private static MappingResult failed(final MappingFailureReason reason, final String detail) {
        return new MappingResult.Failed(reason, detail);
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }
}
