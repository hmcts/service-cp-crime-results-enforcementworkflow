package uk.gov.hmcts.cp.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.client.CourtroomOuCodeClient;
import uk.gov.hmcts.cp.client.EnforcementGatewayClient;
import uk.gov.hmcts.cp.client.GatewayResult;
import uk.gov.hmcts.cp.client.ProgressionUnavailableException;
import uk.gov.hmcts.cp.client.ProsecutionCaseClient;
import uk.gov.hmcts.cp.client.ProsecutionCaseDetails;
import uk.gov.hmcts.cp.client.ReferenceDataUnavailableException;
import uk.gov.hmcts.cp.config.HearingConfirmedProperties;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (FR-018, FR-020, research R8; tasks T060): {@link ConfirmHearingTask}. Feature 007's per-case rules,
 * ported from {@code EnforcementHearingConfirmationServiceTest} (authority code, case URN, courtroom OU code and its
 * fallback, Europe/London date and {@code HH:mm}), with this feature's changes: outages retried then parked, a case
 * without a case URN parked, SENDING → SENT / parked by failure kind, version-checked outcome writes. (The event-level
 * rules - sitting day, court centre, earliest day, one row per case - are the intake's: HearingConfirmedIntakeTest.)
 */
@ExtendWith(OutputCaptureExtension.class)
class ConfirmHearingTaskTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final UUID ID = UUID.randomUUID();
    private static final UUID CASE_ID = UUID.fromString("5b1f6c1e-1111-4a2b-9c3d-000000000001");
    private static final UUID ROOM_ID = UUID.fromString("9a1b2c3d-0000-4000-8000-000000000001");
    private static final long VERSION = 3L;
    // a GMT-period date (winter), so UTC and Europe/London coincide; BST is checked separately below
    private static final Instant WINTER_SITTING_DAY = Instant.parse("2026-01-15T10:00:00Z");

    private final HearingConfirmationStore store = mock(HearingConfirmationStore.class);
    private final ProsecutionCaseClient progression = mock(ProsecutionCaseClient.class);
    private final CourtroomOuCodeClient courtrooms = mock(CourtroomOuCodeClient.class);
    private final EnforcementGatewayClient gateway = mock(EnforcementGatewayClient.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final HearingConfirmedProperties properties = new HearingConfirmedProperties();
    private final ConfirmHearingTask task = new ConfirmHearingTask(store, progression, courtrooms, gateway, new JobParking(meters),
            properties, Clock.fixed(NOW, ZoneOffset.UTC), "GAPGD00");

    // ---- feature 007's rules ----

    @Test
    void an_enforcement_case_should_be_sent_and_marked_sent() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Success(null, null, 200));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.SENT, null, null)).thenReturn(true);

        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        assertThat(sent()).isEqualTo(new ConfirmedHearing().caseUrn("12GD3456789").courtHearingLocation("B01LY00")
                .dateOfHearing(LocalDate.of(2026, 1, 15)).timeOfHearing("10:00"));
        verify(store).markSending(ID, VERSION, "12GD3456789", "B01LY00");
    }

    @Test
    void the_sitting_day_should_be_converted_to_uk_local_time_during_british_summer_time() {
        givenRow(null, Instant.parse("2026-07-15T09:00:00Z"));
        givenSentOk();

        task.execute(info(4));

        assertThat(sent().getTimeOfHearing()).isEqualTo("10:00");
    }

    // 23:30 UTC in BST is 00:30 the next day in court local time
    @Test
    void the_uk_local_date_should_be_used_when_it_differs_from_the_utc_date() {
        givenRow(null, Instant.parse("2026-07-15T23:30:00Z"));
        givenSentOk();

        task.execute(info(4));

        assertThat(sent().getDateOfHearing()).isEqualTo(LocalDate.of(2026, 7, 16));
        assertThat(sent().getTimeOfHearing()).isEqualTo("00:30");
    }

    @Test
    void a_case_that_is_not_an_enforcement_case_should_end_not_enforcement_without_a_call(final CapturedOutput output) {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenReturn(Optional.of(new ProsecutionCaseDetails("TFL", "12GD3456789")));
        when(store.markStatus(ID, VERSION, HearingConfirmationStatus.NOT_ENFORCEMENT, null, null)).thenReturn(true);

        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        verifyNoInteractions(gateway, courtrooms);
        assertThat(output.getAll()).contains("Case " + CASE_ID + " is not an enforcement case");
    }

    // Progression 404: no such case, so not an enforcement case
    @Test
    void a_case_progression_does_not_know_should_end_not_enforcement() {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenReturn(Optional.empty());
        when(store.markStatus(ID, VERSION, HearingConfirmationStatus.NOT_ENFORCEMENT, null, null)).thenReturn(true);

        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verifyNoInteractions(gateway);
    }

    // CIMD-3701: Libra needs the courtroom's OU code, not the court centre's
    @Test
    void the_courtroom_ou_code_should_be_sent_when_the_hearing_has_a_room() {
        givenRow(ROOM_ID, WINTER_SITTING_DAY);
        when(courtrooms.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.of("B01LY01"));
        givenSentOk();

        task.execute(info(4));

        assertThat(sent().getCourtHearingLocation()).isEqualTo("B01LY01");
    }

    @Test
    void the_court_centre_code_should_be_sent_when_the_courtroom_has_no_ou_code() {
        givenRow(ROOM_ID, WINTER_SITTING_DAY);
        when(courtrooms.findCourtroomOuCode(ROOM_ID)).thenReturn(Optional.empty());
        givenSentOk();

        task.execute(info(4));

        assertThat(sent().getCourtHearingLocation()).isEqualTo("B01LY00");
    }

    @Test
    void no_courtroom_should_be_looked_up_when_the_hearing_has_no_room() {
        givenRow(null, WINTER_SITTING_DAY);
        givenSentOk();

        task.execute(info(4));

        verifyNoInteractions(courtrooms);
    }

    // ---- feature 008's changes (developer decisions 2026-12-22) ----

    @Test
    void a_courtroom_lookup_outage_should_be_retried_not_read_as_no_mapping() {
        givenRow(ROOM_ID, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        when(courtrooms.findCourtroomOuCode(ROOM_ID)).thenThrow(new ReferenceDataUnavailableException("HTTP 503", null));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        assertThat(task.execute(info(2)).isShouldRetry()).isTrue();

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.RECEIVED, FailureKind.NOT_DELIVERED,
                "ReferenceDataUnavailableException");
        verifyNoInteractions(gateway);
    }

    @Test
    void a_progression_outage_should_be_retried_then_parked_never_read_as_not_enforcement() {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenThrow(new ProgressionUnavailableException("HTTP 500", null));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        assertThat(task.execute(info(2)).isShouldRetry()).isTrue();
        ParkedAssertions.assertParked(task.execute(info(1)));

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.PARKED, FailureKind.NOT_DELIVERED, "ProgressionUnavailableException");
        verify(store, never()).markStatus(any(), anyLong(), eq(HearingConfirmationStatus.NOT_ENFORCEMENT), any(), any());
        assertThat(meters.get(JobParking.PARKED_COUNTER).tag("flow", "HEARING_CONFIRMED").counter().count()).isEqualTo(1);
    }

    @Test
    void an_enforcement_case_without_a_case_urn_should_be_parked_at_once_as_rejected(final CapturedOutput output) {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase(" ");
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(info(4)));

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.PARKED, FailureKind.REJECTED, ConfirmHearingTask.CASE_URN_MISSING);
        verifyNoInteractions(gateway);
        assertThat(output.getAll()).contains("Enforcement case " + CASE_ID + " has no caseURN in Progression: confirmation parked");
    }

    @Test
    void a_null_case_urn_should_be_parked_like_a_blank_one() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase(null);
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(info(4)));
    }

    @Test
    void a_confirmation_not_delivered_should_be_retried_then_parked() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Failure(503, "HTTP 503", FailureKind.NOT_DELIVERED));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        assertThat(task.execute(info(2)).isShouldRetry()).isTrue();
        ParkedAssertions.assertParked(task.execute(info(1)));

        verify(store).markStatus(ID, VERSION + 1, HearingConfirmationStatus.RECEIVED, FailureKind.NOT_DELIVERED,
                "GATEWAY_NOT_DELIVERED_HTTP_503");
        verify(store).markStatus(ID, VERSION + 1, HearingConfirmationStatus.PARKED, FailureKind.NOT_DELIVERED,
                "GATEWAY_NOT_DELIVERED_HTTP_503");
    }

    @Test
    void a_rejected_confirmation_should_be_parked_at_once() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Failure(422, "HTTP 422", FailureKind.REJECTED));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(info(4)));

        verify(store).markStatus(ID, VERSION + 1, HearingConfirmationStatus.PARKED, FailureKind.REJECTED, "GATEWAY_REJECTED_HTTP_422");
    }

    // Libra may have it (O-1): never resent automatically
    @Test
    void an_outcome_unknown_confirmation_should_be_parked_at_once() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Failure(null, "TIMEOUT", FailureKind.OUTCOME_UNKNOWN));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(info(4)));

        verify(store).markStatus(ID, VERSION + 1, HearingConfirmationStatus.PARKED, FailureKind.OUTCOME_UNKNOWN, "GATEWAY_OUTCOME_UNKNOWN");
    }

    // FR-012: the job is parked even when its status cannot be saved
    @Test
    void a_park_whose_status_write_fails_should_still_park() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase(" ");
        when(store.markStatus(any(), anyLong(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));

        ParkedAssertions.assertParked(task.execute(info(4)));
    }

    @Test
    void a_retry_whose_status_write_fails_should_still_be_retried() {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenThrow(new ProgressionUnavailableException("HTTP 500", null));
        when(store.markStatus(any(), anyLong(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));

        assertThat(task.execute(info(3)).isShouldRetry()).isTrue();
    }

    // FR-021: a newer event changed the row after it was sent; the outcome is not recorded for the older data
    @Test
    void a_version_clash_after_the_send_should_run_again_now() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Success(null, null, 200));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.SENT, null, null)).thenReturn(false);

        assertRunsAgainNow(task.execute(info(4)));
    }

    @Test
    void a_version_clash_before_the_send_should_run_again_now_without_sending() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        when(store.markSending(any(), anyLong(), any(), any())).thenReturn(false);

        assertRunsAgainNow(task.execute(info(4)));
        verifyNoInteractions(gateway);
    }

    @Test
    void a_version_clash_on_a_park_should_run_again_now_instead_of_parking_the_newer_data() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase(" ");
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(false);

        assertRunsAgainNow(task.execute(info(4)));
    }

    @Test
    void a_version_clash_on_not_enforcement_should_run_again_now() {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenReturn(Optional.empty());
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(false);

        assertRunsAgainNow(task.execute(info(4)));
    }

    @Test
    void a_version_clash_on_a_retry_should_run_again_now() {
        givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenThrow(new ProgressionUnavailableException("HTTP 500", null));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(false);

        assertRunsAgainNow(task.execute(info(3)));
    }

    // a run that finds its row SENDING was interrupted mid-call: outcome unknown, never resent (O-1)
    @Test
    void a_row_found_sending_should_be_parked_as_interrupted_without_a_call() {
        final HearingConfirmationEntity row = givenRow(null, WINTER_SITTING_DAY);
        row.setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(info(4)));

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.PARKED, FailureKind.OUTCOME_UNKNOWN, ConfirmHearingTask.INTERRUPTED);
        verifyNoInteractions(progression, gateway);
    }

    // a restart by support of a parked row confirms it again
    @Test
    void a_restart_of_a_parked_row_should_confirm_it() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.PARKED);
        givenSentOk();

        assertThat(task.execute(info(1)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        verify(gateway).confirmHearing(any());
    }

    @Test
    void a_row_already_sent_or_not_enforcement_should_complete_without_a_call() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENT);
        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.NOT_ENFORCEMENT);
        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);

        verifyNoInteractions(progression, gateway);
    }

    @Test
    void a_missing_row_should_complete() {
        when(store.find(ID)).thenReturn(Optional.empty());

        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    }

    // Q5: 5, 10 and 20 s (plus the trailing entry of the last run)
    @Test
    void retries_should_be_5_10_and_20_seconds() {
        assertThat(task.getRetryDurationsInSecs()).contains(List.of(5L, 10L, 20L, 20L));
    }

    private HearingConfirmationEntity givenRow(final UUID roomId, final Instant sittingDay) {
        final HearingConfirmationEntity row = new HearingConfirmationEntity();
        row.setId(ID);
        row.setCaseId(CASE_ID);
        row.setHearingId(UUID.randomUUID());
        row.setCourtCentreCode("B01LY00");
        row.setCourtRoomId(roomId);
        row.setSittingDay(sittingDay);
        row.setStatus(HearingConfirmationStatus.RECEIVED);
        row.setVersion(VERSION);
        when(store.find(ID)).thenReturn(Optional.of(row));
        return row;
    }

    private void givenEnforcementCase(final String caseUrn) {
        when(progression.findByCaseId(CASE_ID)).thenReturn(Optional.of(new ProsecutionCaseDetails("GAPGD00", caseUrn)));
    }

    private void givenSending() {
        when(store.markSending(eq(ID), eq(VERSION), any(), any())).thenReturn(true);
    }

    private void givenSentOk() {
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Success(null, null, 200));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.SENT, null, null)).thenReturn(true);
    }

    private ConfirmedHearing sent() {
        final ArgumentCaptor<ConfirmedHearing> captor = ArgumentCaptor.forClass(ConfirmedHearing.class);
        verify(gateway).confirmHearing(captor.capture());
        return captor.getValue();
    }

    private static void assertRunsAgainNow(final ExecutionInfo next) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(ZonedDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    private static ExecutionInfo info(final int retriesRemaining) {
        return ExecutionInfo.executionInfo()
                .withJobData(jakarta.json.Json.createObjectBuilder().add("hearingConfirmationId", ID.toString()).build())
                .withAssignedTaskName(HearingConfirmationTasks.CONFIRM_HEARING).withAssignedTaskStartTime(ZonedDateTime.now())
                .withExecutionStatus(ExecutionStatus.STARTED).withRetryAttemptsRemaining(retriesRemaining).build();
    }

    // ---- feature 008 review: after a failed version-checked write the row is read again ----

    // the stale sweeper parked it while this run was sending (run longer than the threshold): stays parked, never resent
    @Test
    void a_row_parked_by_the_sweeper_meanwhile_should_stay_parked() {
        final HearingConfirmationEntity row = givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Success(null, null, 200));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.SENT, null, null)).thenReturn(false);
        final HearingConfirmationEntity parked = copyWithStatus(row, HearingConfirmationStatus.PARKED);
        when(store.find(ID)).thenReturn(Optional.of(row)).thenReturn(Optional.of(parked));

        ParkedAssertions.assertParked(task.execute(info(4)));
    }

    @Test
    void a_row_finished_meanwhile_should_complete() {
        final HearingConfirmationEntity row = givenRow(null, WINTER_SITTING_DAY);
        when(progression.findByCaseId(CASE_ID)).thenReturn(Optional.empty());
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(false);
        when(store.find(ID)).thenReturn(Optional.of(row)).thenReturn(Optional.of(copyWithStatus(row, HearingConfirmationStatus.SENT)));

        assertThat(task.execute(info(4)).getExecutionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    }

    // ---- Tech Lead review (2026-12-23): the gateway answered but the row could not be updated ----

    // a database blip on the SENT write: the answer is kept for the next run, never read later as "interrupted"
    @Test
    void an_accepted_confirmation_whose_sent_write_fails_should_keep_the_answer_not_park() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Success(null, null, 200));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.SENT, null, null)).thenThrow(DB_DOWN);

        final ExecutionInfo next = task.execute(info(4));

        assertKeptAnswer(next, VERSION + 1, ConfirmHearingTask.SENT_ANSWER);
        verify(store, never()).markStatus(any(), anyLong(), eq(HearingConfirmationStatus.PARKED), any(), any());
        verify(store, never()).markStatus(any(), anyLong(), eq(HearingConfirmationStatus.RECEIVED), any(), any());
    }

    @Test
    void a_row_found_sending_with_a_kept_sent_answer_should_end_sent_without_a_call() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(ID, VERSION, HearingConfirmationStatus.SENT, null, null)).thenReturn(true);

        assertThat(task.execute(infoWithAnswer(4, VERSION, ConfirmHearingTask.SENT_ANSWER)).getExecutionStatus())
                .isEqualTo(ExecutionStatus.COMPLETED);

        verify(store, never()).markStatus(any(), anyLong(), eq(HearingConfirmationStatus.PARKED), any(), any());
        verifyNoInteractions(progression, gateway);
    }

    @Test
    void a_kept_sent_answer_whose_write_fails_again_should_be_kept_again() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(ID, VERSION, HearingConfirmationStatus.SENT, null, null)).thenThrow(DB_DOWN);

        assertKeptAnswer(task.execute(infoWithAnswer(4, VERSION, ConfirmHearingTask.SENT_ANSWER)), VERSION,
                ConfirmHearingTask.SENT_ANSWER);
        verifyNoInteractions(gateway);
    }

    // an answer kept for an earlier SENDING (a newer event and a later send since) says nothing about this one
    @Test
    void an_answer_kept_for_another_version_should_not_count() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(infoWithAnswer(4, VERSION - 2, ConfirmHearingTask.SENT_ANSWER)));

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.PARKED, FailureKind.OUTCOME_UNKNOWN, ConfirmHearingTask.INTERRUPTED);
    }

    @Test
    void a_not_delivered_confirmation_whose_write_fails_should_keep_the_answer_not_park() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Failure(503, "HTTP 503", FailureKind.NOT_DELIVERED));
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenThrow(DB_DOWN);

        assertKeptAnswer(task.execute(info(4)), VERSION + 1, "GATEWAY_NOT_DELIVERED_HTTP_503");
    }

    // a newer event changed the row while the call was not delivered: runs again now with the newer data
    @Test
    void a_version_clash_after_a_not_delivered_answer_should_run_again_now() {
        givenRow(null, WINTER_SITTING_DAY);
        givenEnforcementCase("12GD3456789");
        givenSending();
        when(gateway.confirmHearing(any())).thenReturn(new GatewayResult.Failure(503, "HTTP 503", FailureKind.NOT_DELIVERED));
        when(store.markStatus(ID, VERSION + 1, HearingConfirmationStatus.RECEIVED, FailureKind.NOT_DELIVERED,
                "GATEWAY_NOT_DELIVERED_HTTP_503")).thenReturn(false);

        assertRunsAgainNow(task.execute(info(4)));
    }

    @Test
    void a_row_found_sending_with_a_kept_not_delivered_answer_should_be_retried_without_a_call() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        assertThat(task.execute(infoWithAnswer(3, VERSION, "GATEWAY_NOT_DELIVERED_HTTP_503")).isShouldRetry()).isTrue();

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.RECEIVED, FailureKind.NOT_DELIVERED,
                "GATEWAY_NOT_DELIVERED_HTTP_503");
        verifyNoInteractions(progression, gateway);
    }

    @Test
    void a_kept_not_delivered_answer_on_the_last_attempt_should_be_parked_as_not_delivered() {
        givenRow(null, WINTER_SITTING_DAY).setStatus(HearingConfirmationStatus.SENDING);
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        ParkedAssertions.assertParked(task.execute(infoWithAnswer(1, VERSION, "GATEWAY_NOT_DELIVERED_HTTP_503")));

        verify(store).markStatus(ID, VERSION, HearingConfirmationStatus.PARKED, FailureKind.NOT_DELIVERED,
                "GATEWAY_NOT_DELIVERED_HTTP_503");
    }

    // the request is built before SENDING: a row that cannot be turned into a request is never left SENDING
    @Test
    void a_request_that_cannot_be_built_should_not_mark_the_row_sending() {
        givenRow(null, null);
        givenEnforcementCase("12GD3456789");
        when(store.markStatus(any(), anyLong(), any(), any(), any())).thenReturn(true);

        assertThat(task.execute(info(3)).isShouldRetry()).isTrue();

        verify(store, never()).markSending(any(), anyLong(), any(), any());
        verifyNoInteractions(gateway);
    }

    private static final org.springframework.dao.DataAccessResourceFailureException DB_DOWN =
            new org.springframework.dao.DataAccessResourceFailureException("down");

    private static void assertKeptAnswer(final ExecutionInfo next, final long atVersion, final String answer) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(ZonedDateTime.ofInstant(NOW.plusSeconds(5), ZoneOffset.UTC));
        assertThat(next.getJobData().getJsonNumber(ConfirmHearingTask.ANSWERED_AT_VERSION).longValue()).isEqualTo(atVersion);
        assertThat(next.getJobData().getString(ConfirmHearingTask.ANSWER)).isEqualTo(answer);
        assertThat(next.getJobData().getString("hearingConfirmationId")).isEqualTo(ID.toString());
    }

    private static ExecutionInfo infoWithAnswer(final int retriesRemaining, final long atVersion, final String answer) {
        return ExecutionInfo.executionInfo().from(info(retriesRemaining))
                .withJobData(jakarta.json.Json.createObjectBuilder().add("hearingConfirmationId", ID.toString())
                        .add(ConfirmHearingTask.ANSWERED_AT_VERSION, atVersion).add(ConfirmHearingTask.ANSWER, answer).build())
                .build();
    }

    private static HearingConfirmationEntity copyWithStatus(final HearingConfirmationEntity row, final HearingConfirmationStatus status) {
        final HearingConfirmationEntity copy = new HearingConfirmationEntity();
        copy.setId(row.getId());
        copy.setStatus(status);
        return copy;
    }
}
