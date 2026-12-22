package uk.gov.hmcts.cp.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.client.CourtroomOuCodeClient;
import uk.gov.hmcts.cp.client.EnforcementGatewayClient;
import uk.gov.hmcts.cp.client.ProsecutionCaseClient;
import uk.gov.hmcts.cp.client.ProsecutionCaseDetails;
import uk.gov.hmcts.cp.event.ConfirmedHearingEvent;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Ported unchanged from the enforcement gateway's {@code EnforcementHearingConfirmationServiceTest} (feature 007): same
 * cases and expectations. Only the types differ: {@code EnforcementGatewayClient} for {@code LibraClient},
 * {@code CourtroomOuCodeClient} for the gateway's {@code ReferenceDataClient}, and the generated {@code ConfirmedHearing}.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class EnforcementHearingConfirmationServiceTest {

    private static final String ENFORCEMENT_AUTHORITY_CODE = "GAPGD00";
    // deliberately a GMT-period date (winter) so UTC and Europe/London coincide - keeps these
    // unrelated tests simple; BST conversion itself is verified separately below.
    private static final ZonedDateTime SITTING_DAY = ZonedDateTime.parse("2026-01-15T10:00:00Z");

    @Mock
    private ProsecutionCaseClient prosecutionCaseClient;
    @Mock
    private EnforcementGatewayClient libraClient;
    @Mock
    private CourtroomOuCodeClient referenceDataClient;

    private EnforcementHearingConfirmationService service;

    @BeforeEach
    void setUp() {
        service = new EnforcementHearingConfirmationService(prosecutionCaseClient, libraClient, referenceDataClient, ENFORCEMENT_AUTHORITY_CODE);
    }

    @Test
    void shouldPostConfirmedHearingForEnforcementCaseOnlyNotForNonEnforcementCaseInSameGroup() {
        final UUID enforcementCaseId = UUID.randomUUID();
        final UUID nonEnforcementCaseId = UUID.randomUUID();
        final ConfirmedHearingEvent event = eventWithCases(enforcementCaseId, nonEnforcementCaseId);

        when(prosecutionCaseClient.findByCaseId(enforcementCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));
        when(prosecutionCaseClient.findByCaseId(nonEnforcementCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails("CPS-EM", "99AB1234567")));

        service.processConfirmedHearing(event);

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
        verify(libraClient, never()).confirmHearing(argThat(hearing -> "99AB1234567".equals(hearing.getCaseUrn())));
    }

    @Test
    void shouldNotCallLibraWhenCaseLookupReturnsEmpty() {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId)).thenReturn(Optional.empty());

        service.processConfirmedHearing(eventWithCases(caseId));

        verify(libraClient, never()).confirmHearing(any());
    }

    @Test
    void shouldContinueProcessingOtherCasesWhenOneCaseLookupThrows() {
        final UUID failingCaseId = UUID.randomUUID();
        final UUID okCaseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(failingCaseId)).thenThrow(new RuntimeException("boom"));
        when(prosecutionCaseClient.findByCaseId(okCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(eventWithCases(failingCaseId, okCaseId));

        verify(libraClient).confirmHearing(any());
    }

    @Test
    void shouldNotLookUpAnyCaseWhenEventHasNoSittingDay() {
        final ConfirmedHearingEvent event = new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null), List.of(),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(UUID.randomUUID())));

        service.processConfirmedHearing(event);

        verify(prosecutionCaseClient, never()).findByCaseId(any());
    }

    @Test
    void shouldUseEarliestSittingDayNotFirstArrayEntryWhenHearingSpansMultipleDays() {
        final UUID caseId = UUID.randomUUID();
        final ZonedDateTime laterDay = SITTING_DAY.plusDays(5);
        // deliberately out of order: the later day appears first in the array
        final ConfirmedHearingEvent event = new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null),
                List.of(new ConfirmedHearingEvent.HearingDay(laterDay), new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId)));
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(event);

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
    }

    @Test
    void shouldConvertUtcSittingDayToUkLocalTimeDuringBritishSummerTime() {
        final UUID caseId = UUID.randomUUID();
        // 2026-07-15 is within BST (UTC+1) - the real UK court local time is 10:00, not the raw UTC 09:00.
        final ZonedDateTime bstSittingDayUtc = ZonedDateTime.parse("2026-07-15T09:00:00Z");
        final ConfirmedHearingEvent event = new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null),
                List.of(new ConfirmedHearingEvent.HearingDay(bstSittingDayUtc)),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId)));
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(event);

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY",
                bstSittingDayUtc.toLocalDate(), "10:00"));
    }

    @Test
    void shouldNotLookUpAnyCaseWhenEventHasNoCourtCentre() {
        final ConfirmedHearingEvent event = new ConfirmedHearingEvent(
                null, List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(UUID.randomUUID())));

        service.processConfirmedHearing(event);

        verify(prosecutionCaseClient, never()).findByCaseId(any());
    }

    private static ConfirmedHearingEvent eventWithCases(final UUID... caseIds) {
        return new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null),
                List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(caseIds).stream().map(ConfirmedHearingEvent.ConfirmedProsecutionCase::new).toList());
    }

    // the contract requires caseUrn; an enforcement case without one is skipped, not sent as null
    @Test
    void shouldNotCallLibraWhenTheEnforcementCaseHasNoCaseUrn() {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, " ")));

        service.processConfirmedHearing(eventWithCases(caseId));

        verifyNoInteractions(libraClient);
    }

    // QA can see why no callback was sent: the case id only
    @Test
    void shouldLogWhenACaseIsNotAnEnforcementCase(final CapturedOutput output) {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId)).thenReturn(Optional.of(new ProsecutionCaseDetails("CPS-EM", "99AB1234567")));

        service.processConfirmedHearing(eventWithCases(caseId));

        assertThat(output.getAll()).contains("Case " + caseId + " is not an enforcement case: no confirmedHearing callback")
                .doesNotContain("99AB1234567");
    }

    // CIMD-3701 defect: Libra needs the courtroom's OU code (B01LY01), not the court centre's (B01LY00)
    @Test
    void shouldSendTheCourtroomOuCodeWhenTheHearingIsAllocatedToARoom() {
        final UUID caseId = UUID.randomUUID();
        final UUID roomId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));
        when(referenceDataClient.findCourtroomOuCode(roomId)).thenReturn(Optional.of("B01LY01"));

        service.processConfirmedHearing(eventInRoom(roomId, caseId));

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY01", SITTING_DAY.toLocalDate(), "10:00"));
    }

    // same fallback as Progression's transformCourtCentre: no mapping -> the court centre's own OU code
    @Test
    void shouldFallBackToTheCourtCentreCodeWhenTheCourtroomHasNoOuCode() {
        final UUID caseId = UUID.randomUUID();
        final UUID roomId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));
        when(referenceDataClient.findCourtroomOuCode(roomId)).thenReturn(Optional.empty());

        service.processConfirmedHearing(eventInRoom(roomId, caseId));

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY00", SITTING_DAY.toLocalDate(), "10:00"));
    }

    @Test
    void shouldNotLookUpACourtroomWhenTheHearingHasNoRoom() {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(eventWithCases(caseId));

        verifyNoInteractions(referenceDataClient);
        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
    }

    @Test
    void shouldLookUpTheCourtroomOncePerEventForAGroupHearing() {
        final UUID firstCaseId = UUID.randomUUID();
        final UUID secondCaseId = UUID.randomUUID();
        final UUID roomId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(firstCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD0000001")));
        when(prosecutionCaseClient.findByCaseId(secondCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD0000002")));
        when(referenceDataClient.findCourtroomOuCode(roomId)).thenReturn(Optional.of("B01LY02"));

        service.processConfirmedHearing(eventInRoom(roomId, firstCaseId, secondCaseId));

        verify(referenceDataClient, times(1)).findCourtroomOuCode(roomId);
        verify(libraClient).confirmHearing(confirmed("12GD0000001", "B01LY02", SITTING_DAY.toLocalDate(), "10:00"));
        verify(libraClient).confirmHearing(confirmed("12GD0000002", "B01LY02", SITTING_DAY.toLocalDate(), "10:00"));
    }

    // most hearings have no enforcement case: they must not cost a Reference Data call
    @Test
    void shouldNotLookUpACourtroomWhenNoCaseIsAnEnforcementCase() {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId)).thenReturn(Optional.of(new ProsecutionCaseDetails("CPS-EM", "99AB1234567")));

        service.processConfirmedHearing(eventInRoom(UUID.randomUUID(), caseId));

        verifyNoInteractions(referenceDataClient, libraClient);
    }

    private static ConfirmedHearingEvent eventInRoom(final UUID roomId, final UUID... caseIds) {
        return new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY00", roomId),
                List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(caseIds).stream().map(ConfirmedHearingEvent.ConfirmedProsecutionCase::new).toList());
    }

    private static ConfirmedHearing confirmed(final String caseUrn, final String courtHearingLocation,
                                              final LocalDate dateOfHearing, final String timeOfHearing) {
        return new ConfirmedHearing().caseUrn(caseUrn).courtHearingLocation(courtHearingLocation)
                .dateOfHearing(dateOfHearing).timeOfHearing(timeOfHearing);
    }

    // ---- Feature 007, added cases (the ported cases above are the gateway's, unchanged) ----

    // the contract requires caseUrn: a null one is skipped like a blank one, with the warning QA looks for
    @Test
    void shouldNotSendWhenTheEnforcementCaseHasANullCaseUrn(final CapturedOutput output) {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(caseId)).thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, null)));

        service.processConfirmedHearing(eventWithCases(caseId));

        verifyNoInteractions(libraClient, referenceDataClient);
        assertThat(output.getAll()).contains("Enforcement case " + caseId + " has no caseURN in Progression: no confirmedHearing callback");
    }

    // an event without the prosecutionCases list has nothing to confirm
    @Test
    void shouldNotLookUpAnythingWhenTheEventHasNoCases() {
        service.processConfirmedHearing(new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null), List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)), null));

        verifyNoInteractions(prosecutionCaseClient, referenceDataClient, libraClient);
    }

    // an event without the hearingDays list has no sitting day: ignored with the warning
    @Test
    void shouldIgnoreAnEventWithoutHearingDays(final CapturedOutput output) {
        service.processConfirmedHearing(new ConfirmedHearingEvent(new ConfirmedHearingEvent.CourtCentre("B01LY", null), null,
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(UUID.randomUUID()))));

        verifyNoInteractions(prosecutionCaseClient, referenceDataClient, libraClient);
        assertThat(output.getAll()).contains("Ignoring confirmedHearing event with no sitting day / court centre code");
    }

    // a hearing day without a sitting day is ignored: the earliest real one is used
    @Test
    void shouldIgnoreHearingDaysWithoutASittingDay() {
        final UUID caseId = UUID.randomUUID();
        final List<ConfirmedHearingEvent.HearingDay> days = new java.util.ArrayList<>();
        days.add(new ConfirmedHearingEvent.HearingDay(null));
        days.add(new ConfirmedHearingEvent.HearingDay(SITTING_DAY));
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(new ConfirmedHearingEvent(new ConfirmedHearingEvent.CourtCentre("B01LY", null), days,
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId))));

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
    }

    // a court centre without a code: ignored, no lookup
    @Test
    void shouldIgnoreAnEventWhoseCourtCentreHasNoCode() {
        service.processConfirmedHearing(new ConfirmedHearingEvent(new ConfirmedHearingEvent.CourtCentre(null, null),
                List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(UUID.randomUUID()))));

        verifyNoInteractions(prosecutionCaseClient, referenceDataClient, libraClient);
    }

    // a failed send (the gateway client returns false) is only logged by the client: the next case is still sent
    @Test
    void aFailedSendShouldNotStopTheNextCase() {
        final UUID firstCaseId = UUID.randomUUID();
        final UUID secondCaseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(firstCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD0000001")));
        when(prosecutionCaseClient.findByCaseId(secondCaseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD0000002")));
        when(libraClient.confirmHearing(any())).thenReturn(false);

        service.processConfirmedHearing(eventWithCases(firstCaseId, secondCaseId));

        verify(libraClient, times(2)).confirmHearing(any());
    }

    // UK local time near midnight: 23:30 UTC in BST is 00:30 the next day in court local time
    @Test
    void shouldUseTheUkLocalDateWhenItDiffersFromTheUtcDate() {
        final UUID caseId = UUID.randomUUID();
        final ZonedDateTime lateUtc = ZonedDateTime.parse("2026-07-15T23:30:00Z");
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(new ConfirmedHearingEvent(new ConfirmedHearingEvent.CourtCentre("B01LY", null),
                List.of(new ConfirmedHearingEvent.HearingDay(lateUtc)), List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId))));

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", LocalDate.parse("2026-07-16"), "00:30"));
    }

    // a null entry in the event's case list must not stop the enforcement cases after it
    @Test
    void aNullCaseEntryShouldNotStopTheNextCase() {
        final UUID caseId = UUID.randomUUID();
        final List<ConfirmedHearingEvent.ConfirmedProsecutionCase> cases = new java.util.ArrayList<>();
        cases.add(null);
        cases.add(new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId));
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        assertThatCode(() -> service.processConfirmedHearing(new ConfirmedHearingEvent(
                new ConfirmedHearingEvent.CourtCentre("B01LY", null), List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)), cases)))
                .doesNotThrowAnyException();

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
    }

    // a case without an id: its lookup fails or finds nothing, and the next case is still processed
    @Test
    void aCaseWithoutAnIdShouldNotStopTheNextCase() {
        final UUID caseId = UUID.randomUUID();
        when(prosecutionCaseClient.findByCaseId(null)).thenThrow(new IllegalArgumentException("no id"));
        when(prosecutionCaseClient.findByCaseId(caseId))
                .thenReturn(Optional.of(new ProsecutionCaseDetails(ENFORCEMENT_AUTHORITY_CODE, "12GD3456789")));

        service.processConfirmedHearing(new ConfirmedHearingEvent(new ConfirmedHearingEvent.CourtCentre("B01LY", null),
                List.of(new ConfirmedHearingEvent.HearingDay(SITTING_DAY)),
                List.of(new ConfirmedHearingEvent.ConfirmedProsecutionCase(null), new ConfirmedHearingEvent.ConfirmedProsecutionCase(caseId))));

        verify(libraClient).confirmHearing(confirmed("12GD3456789", "B01LY", SITTING_DAY.toLocalDate(), "10:00"));
    }
}
