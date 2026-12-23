package uk.gov.hmcts.cp.service;

import jakarta.json.Json;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import java.time.ZonedDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Feature 008 (FR-029, R15; tasks T011): the log context of a job run and of a hearing-confirmed message. */
class JobLogContextTest {

    private static final UUID ID = UUID.randomUUID();

    @Test
    void a_job_run_should_carry_its_record_id_and_task_name_and_clear_them_afterwards() {
        try (JobLogContext _ = JobLogContext.forJob(job(NotificationTasks.jobData(ID)))) {
            assertThat(MDC.get(JobLogContext.CORRELATION_ID)).isEqualTo(ID.toString());
            assertThat(MDC.get(JobLogContext.TASK_NAME)).isEqualTo(NotificationTasks.PUBLISH_GOB_DATA);
        }
        assertThat(MDC.get(JobLogContext.CORRELATION_ID)).isNull();
        assertThat(MDC.get(JobLogContext.TASK_NAME)).isNull();
    }

    @Test
    void the_context_should_be_cleared_even_when_the_run_throws() {
        assertThatThrownBy(() -> {
            try (JobLogContext _ = JobLogContext.forJob(job(NotificationTasks.jobData(ID)))) {
                throw new IllegalStateException("task failed");
            }
        }).isInstanceOf(IllegalStateException.class);
        assertThat(MDC.get(JobLogContext.CORRELATION_ID)).isNull();
    }

    @Test
    void a_hearing_confirmed_message_should_carry_the_hearing_id_and_the_message_id() {
        try (JobLogContext _ = JobLogContext.forMessage("hearing-1", "ID:message-1")) {
            assertThat(MDC.get(JobLogContext.CORRELATION_ID)).isEqualTo("hearing-1");
            assertThat(MDC.get(JobLogContext.JMS_MESSAGE_ID)).isEqualTo("ID:message-1");
            assertThat(MDC.get(JobLogContext.TASK_NAME)).isNull();
        }
        assertThat(MDC.get(JobLogContext.JMS_MESSAGE_ID)).isNull();
    }

    @Test
    void the_record_id_should_come_from_any_flows_job_data_key() {
        assertThat(JobLogContext.recordIdOf(Json.createObjectBuilder().add("resultNotificationId", "r-1").build())).contains("r-1");
        assertThat(JobLogContext.recordIdOf(Json.createObjectBuilder().add("hearingConfirmationId", "h-1").build())).contains("h-1");
        assertThat(JobLogContext.recordIdOf(Json.createObjectBuilder().add("triggerNotificationId", "t-1").build())).contains("t-1");
        assertThat(JobLogContext.recordIdOf(Json.createObjectBuilder().add("notificationId", 7).build())).isEmpty();
        assertThat(JobLogContext.recordIdOf(Json.createObjectBuilder().build())).isEmpty();
        assertThat(JobLogContext.recordIdOf(null)).isEmpty();
    }

    @Test
    void a_job_without_a_record_id_should_still_carry_its_task_name() {
        try (JobLogContext _ = JobLogContext.forJob(job(Json.createObjectBuilder().build()))) {
            assertThat(MDC.get(JobLogContext.CORRELATION_ID)).isNull();
            assertThat(MDC.get(JobLogContext.TASK_NAME)).isEqualTo(NotificationTasks.PUBLISH_GOB_DATA);
        }
    }

    private static ExecutionInfo job(final jakarta.json.JsonObject jobData) {
        return ExecutionInfo.executionInfo().withJobData(jobData).withAssignedTaskName(NotificationTasks.PUBLISH_GOB_DATA)
                .withAssignedTaskStartTime(ZonedDateTime.now()).withExecutionStatus(ExecutionStatus.STARTED).build();
    }
}
