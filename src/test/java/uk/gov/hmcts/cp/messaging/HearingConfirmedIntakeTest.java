package uk.gov.hmcts.cp.messaging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.event.ConfirmedHearingEvent;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;
import uk.gov.hmcts.cp.service.HearingConfirmationTasks;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (FR-018, FR-019, FR-021, research R8; tasks T059): {@link HearingConfirmedIntake}. Feature 007's
 * event-level rules (no sitting day or court centre code → ignored; earliest sitting day; null cases skipped), one row per
 * case with its job, a failed save thrown (no acknowledgement), and newer-wins.
 */
@ExtendWith(OutputCaptureExtension.class)
class HearingConfirmedIntakeTest {

    private static final String CONFIRMED = "public.listing.hearing-confirmed";
    private static final UUID HEARING_ID = UUID.randomUUID();
    private static final UUID CASE_1 = UUID.randomUUID();
    private static final UUID CASE_2 = UUID.randomUUID();
    private static final UUID ROOM_ID = UUID.randomUUID();
    private static final Instant CREATED = Instant.parse("2026-07-01T09:00:00Z");

    private final HearingConfirmationRepository repository = mock(HearingConfirmationRepository.class);
    private final HearingConfirmationTasks tasks = mock(HearingConfirmationTasks.class);
    private final HearingConfirmedIntake intake = new HearingConfirmedIntake(repository, tasks);

    @Test
    void each_case_should_get_its_own_row_and_job() {
        when(repository.findByCaseIdAndHearingId(any(), any())).thenReturn(Optional.empty());

        assertThat(intake.receive(CONFIRMED, event(CASE_1, CASE_2), CREATED)).isEqualTo(2);

        final ArgumentCaptor<HearingConfirmationEntity> rows = ArgumentCaptor.forClass(HearingConfirmationEntity.class);
        verify(repository, times(2)).saveAndFlush(rows.capture());
        assertThat(rows.getAllValues()).extracting(HearingConfirmationEntity::getCaseId).containsExactly(CASE_1, CASE_2);
        assertThat(rows.getAllValues().getFirst()).satisfies(row -> {
            assertThat(row.getHearingId()).isEqualTo(HEARING_ID);
            assertThat(row.getEventName()).isEqualTo(CONFIRMED);
            assertThat(row.getEventCreatedAt()).isEqualTo(CREATED);
            assertThat(row.getCourtCentreCode()).isEqualTo("B01LY00");
            assertThat(row.getCourtRoomId()).isEqualTo(ROOM_ID);
            assertThat(row.getStatus()).isEqualTo(HearingConfirmationStatus.RECEIVED);
            // the earliest sitting day, not the first entry
            assertThat(row.getSittingDay()).isEqualTo(Instant.parse("2026-07-15T09:30:00Z"));
        });
        verify(tasks).queue(rows.getAllValues().get(0).getId());
        verify(tasks).queue(rows.getAllValues().get(1).getId());
    }

    @Test
    void an_event_without_a_sitting_day_should_be_ignored_with_a_warning(final CapturedOutput output) {
        assertThat(intake.receive(CONFIRMED, new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre("B01LY00", null),
                List.of(new ConfirmedHearingEvent.HearingDay(null)), cases(CASE_1)), CREATED)).isZero();

        verifyNoInteractions(repository, tasks);
        assertThat(output.getAll()).contains("with no sitting day / court centre code - nothing to confirm");
    }

    @Test
    void an_event_without_a_court_centre_code_should_be_ignored() {
        assertThat(intake.receive(CONFIRMED, new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre(null, null),
                days(), cases(CASE_1)), CREATED)).isZero();
        assertThat(intake.receive(CONFIRMED, new ConfirmedHearingEvent(HEARING_ID, null, days(), cases(CASE_1)), CREATED)).isZero();
        assertThat(intake.receive(CONFIRMED, new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre("B01LY00", null),
                null, cases(CASE_1)), CREATED)).isZero();

        verifyNoInteractions(repository, tasks);
    }

    // feature 007's defect fix: a null entry or a case without an id has nothing to confirm; the others are saved
    @Test
    void null_cases_and_cases_without_an_id_should_be_skipped() {
        when(repository.findByCaseIdAndHearingId(any(), any())).thenReturn(Optional.empty());
        final ConfirmedHearingEvent event = new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre("B01LY00", null),
                days(), Arrays.asList(null, new ConfirmedHearingEvent.ConfirmedProsecutionCase(null),
                        new ConfirmedHearingEvent.ConfirmedProsecutionCase(CASE_1)));

        assertThat(intake.receive(CONFIRMED, event, CREATED)).isEqualTo(1);
        assertThat(intake.receive(CONFIRMED, new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre("B01LY00", null),
                days(), null), CREATED)).isZero();
    }

    // FR-019: a failed save is thrown so the message is not acknowledged
    @Test
    void a_failed_save_should_be_thrown() {
        when(repository.findByCaseIdAndHearingId(any(), any())).thenReturn(Optional.empty());
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("down")).when(repository).saveAndFlush(any());

        assertThatThrownBy(() -> intake.receive(CONFIRMED, event(CASE_1), CREATED))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        verify(tasks, never()).queue(any());
    }

    // FR-021: an older or equal event is dropped
    @Test
    void an_older_or_equal_event_should_be_dropped() {
        final HearingConfirmationEntity existing = existing(HearingConfirmationStatus.PARKED);
        when(repository.findByCaseIdAndHearingId(CASE_1, HEARING_ID)).thenReturn(Optional.of(existing));

        assertThat(intake.receive(CONFIRMED, event(CASE_1), CREATED)).isZero();
        assertThat(intake.receive(CONFIRMED, event(CASE_1), CREATED.minusSeconds(1))).isZero();

        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(tasks);
    }

    // FR-021: a newer event replaces the data and runs a pending, parked or completed job now
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = HearingConfirmationStatus.class, names = {"RECEIVED", "PARKED", "SENT", "NOT_ENFORCEMENT"})
    void a_newer_event_should_replace_the_data_and_run_the_job_now(final HearingConfirmationStatus before) {
        final HearingConfirmationEntity existing = existing(before);
        when(repository.findByCaseIdAndHearingId(CASE_1, HEARING_ID)).thenReturn(Optional.of(existing));

        assertThat(intake.receive("public.listing.hearing-updated", event(CASE_1), CREATED.plusSeconds(60))).isEqualTo(1);

        verify(repository).saveAndFlush(existing);
        assertThat(existing.getStatus()).isEqualTo(HearingConfirmationStatus.RECEIVED);
        assertThat(existing.getEventCreatedAt()).isEqualTo(CREATED.plusSeconds(60));
        assertThat(existing.getEventName()).isEqualTo("public.listing.hearing-updated");
        assertThat(existing.getCourtRoomId()).isEqualTo(ROOM_ID);
        assertThat(existing.getFailureKind()).isNull();
        assertThat(existing.getLastError()).isNull();
        verify(tasks).runNow(existing.getId());
    }

    // a running task (SENDING) is left alone: its version-checked outcome write fails and it runs again
    @Test
    void a_newer_event_should_leave_a_sending_rows_job_alone() {
        final HearingConfirmationEntity existing = existing(HearingConfirmationStatus.SENDING);
        when(repository.findByCaseIdAndHearingId(CASE_1, HEARING_ID)).thenReturn(Optional.of(existing));

        intake.receive(CONFIRMED, event(CASE_1), CREATED.plusSeconds(60));

        verify(repository).saveAndFlush(existing);
        verifyNoInteractions(tasks);
    }

    private static HearingConfirmationEntity existing(final HearingConfirmationStatus status) {
        final HearingConfirmationEntity row = new HearingConfirmationEntity();
        row.setId(UUID.randomUUID());
        row.setCaseId(CASE_1);
        row.setHearingId(HEARING_ID);
        row.setEventCreatedAt(CREATED);
        row.setStatus(status);
        row.setFailureKind(FailureKind.NOT_DELIVERED);
        row.setLastError("GATEWAY_NOT_DELIVERED_HTTP_503");
        return row;
    }

    private static ConfirmedHearingEvent event(final UUID... caseIds) {
        return new ConfirmedHearingEvent(HEARING_ID, new ConfirmedHearingEvent.CourtCentre("B01LY00", ROOM_ID), days(), cases(caseIds));
    }

    private static List<ConfirmedHearingEvent.HearingDay> days() {
        // the later day first: the earliest is used
        return List.of(new ConfirmedHearingEvent.HearingDay(ZonedDateTime.parse("2026-07-16T09:30:00Z")),
                new ConfirmedHearingEvent.HearingDay(ZonedDateTime.parse("2026-07-15T09:30:00Z")));
    }

    private static List<ConfirmedHearingEvent.ConfirmedProsecutionCase> cases(final UUID... caseIds) {
        return Arrays.stream(caseIds).map(ConfirmedHearingEvent.ConfirmedProsecutionCase::new).toList();
    }
}
