package uk.gov.hmcts.cp.service;

import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import org.slf4j.MDC;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;

import java.util.List;
import java.util.Optional;

/**
 * The log context of one unit of enforcement work (feature 008, FR-029, research R15; CPP logging standard: domain ids
 * in the MDC). A job run carries {@code correlationId} (its record id, from the job data) and {@code taskName}; a
 * hearing-confirmed message carries {@code correlationId} (the hearing id) and {@code jmsMessageId}. Opened with
 * try-with-resources, so the fields are removed when the work ends, even when it throws. Ids only (FR-025).
 *
 * <p>cp-task-manager 1.0.11 gives a task no job id, so the record id and the task name identify a run (developer
 * decision 2026-12-22, design gap artifact 011).
 */
public final class JobLogContext implements AutoCloseable {

    public static final String CORRELATION_ID = "correlationId";
    public static final String TASK_NAME = "taskName";
    public static final String JMS_MESSAGE_ID = "jmsMessageId";

    /** The job data keys that hold a flow's record id, in the order they are looked for. */
    private static final List<String> RECORD_ID_KEYS = List.of("notificationId", "resultNotificationId",
            "hearingConfirmationId", "triggerNotificationId");

    private final String secondKey;

    private JobLogContext(final String correlationId, final String secondKey, final String secondValue) {
        this.secondKey = secondKey;
        putIfPresent(CORRELATION_ID, correlationId);
        putIfPresent(secondKey, secondValue);
    }

    /** The context of a job run: the record id from its job data and its task name. */
    public static JobLogContext forJob(final ExecutionInfo executionInfo) {
        return new JobLogContext(recordIdOf(executionInfo.getJobData()).orElse(null), TASK_NAME,
                executionInfo.getAssignedTaskName());
    }

    /** The context of a hearing-confirmed message, which can cover several cases: the hearing id and the message id. */
    public static JobLogContext forMessage(final String hearingId, final String jmsMessageId) {
        return new JobLogContext(hearingId, JMS_MESSAGE_ID, jmsMessageId);
    }

    @Override
    public void close() {
        MDC.remove(CORRELATION_ID);
        MDC.remove(secondKey);
    }

    /** The job data key holding the record id (one of {@link #RECORD_ID_KEYS}), when there is one. */
    /* default */ static Optional<String> recordIdKeyOf(final JsonObject jobData) {
        return Optional.ofNullable(jobData).flatMap(data -> RECORD_ID_KEYS.stream()
                .filter(key -> data.get(key) != null && data.get(key).getValueType() == JsonValue.ValueType.STRING)
                .findFirst());
    }

    /* default */ static Optional<String> recordIdOf(final JsonObject jobData) {
        return Optional.ofNullable(jobData).flatMap(data -> RECORD_ID_KEYS.stream()
                .map(data::get)
                .filter(value -> value != null && value.getValueType() == JsonValue.ValueType.STRING)
                .map(value -> ((JsonString) value).getString())
                .findFirst());
    }

    private static void putIfPresent(final String key, final String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }
}
