package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.ExecutionService;
import uk.gov.hmcts.cp.taskmanager.service.task.TaskRegistry;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Feature 008 (research R8, data-model §4; tasks T059): the row's job is queued, or run now for a newer event. */
class HearingConfirmationTasksTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final UUID ID = UUID.randomUUID();

    private final ExecutionService executionService = mock(ExecutionService.class);
    private final TaskRegistry taskRegistry = mock(TaskRegistry.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HearingConfirmationTasks tasks = new HearingConfirmationTasks(executionService, taskRegistry, jdbc,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void queue_should_create_a_job_holding_the_row_id_only() {
        tasks.queue(ID);

        final ArgumentCaptor<ExecutionInfo> captor = ArgumentCaptor.forClass(ExecutionInfo.class);
        verify(executionService).executeWith(captor.capture());
        assertThat(captor.getValue().getAssignedTaskName()).isEqualTo(HearingConfirmationTasks.CONFIRM_HEARING);
        assertThat(captor.getValue().getJobData().toString()).isEqualTo("{\"hearingConfirmationId\":\"" + ID + "\"}");
        assertThat(HearingConfirmationTasks.hearingConfirmationIdOf(captor.getValue().getJobData())).isEqualTo(ID);
    }

    // a completed job is gone: the newer event gets a new one
    @Test
    void run_now_without_a_job_should_queue_one() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(0);

        tasks.runNow(ID);

        verify(executionService).executeWith(any());
    }

    // a waiting or parked job runs now with all its attempts; the update skips a job a worker holds
    @Test
    void run_now_with_a_job_should_bring_it_forward_with_all_its_attempts() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1);
        when(taskRegistry.findRetryAttemptsRemainingFor(HearingConfirmationTasks.CONFIRM_HEARING)).thenReturn(4);

        tasks.runNow(ID);

        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("worker_id IS NULL"), eq(Timestamp.from(NOW)), eq(4),
                eq(HearingConfirmationTasks.CONFIRM_HEARING), eq(ID.toString()));
        verify(executionService, never()).executeWith(any());
    }

    // ---- feature 008 review: a RECEIVED row left without a runnable job gets one again ----

    @Test
    void recover_should_leave_a_waiting_or_freshly_running_job_alone() {
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("worker_lock_time >= ?"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(1);

        assertThat(tasks.recover(ID, NOW.minusSeconds(300))).isFalse();

        verify(jdbc, never()).update(anyString(), org.mockito.ArgumentMatchers.<Object>any());
        verify(executionService, never()).executeWith(any());
    }

    @Test
    void recover_should_release_a_parked_or_stuck_job_with_all_its_attempts() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any(), any())).thenReturn(0);
        when(taskRegistry.findRetryAttemptsRemainingFor(HearingConfirmationTasks.CONFIRM_HEARING)).thenReturn(4);
        when(jdbc.update(org.mockito.ArgumentMatchers.contains("worker_id = NULL, worker_lock_time = NULL"), eq(Timestamp.from(NOW)),
                eq(4), eq(HearingConfirmationTasks.CONFIRM_HEARING), eq(ID.toString()))).thenReturn(1);

        assertThat(tasks.recover(ID, NOW.minusSeconds(300))).isTrue();

        verify(executionService, never()).executeWith(any());
    }

    @Test
    void recover_should_queue_a_job_when_the_row_has_none() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any(), any())).thenReturn(0);

        assertThat(tasks.recover(ID, NOW.minusSeconds(300))).isTrue();

        verify(executionService).executeWith(any());
    }
}
