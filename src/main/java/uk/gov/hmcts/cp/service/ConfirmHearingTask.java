package uk.gov.hmcts.cp.service;

import jakarta.json.Json;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.client.CourtroomOuCodeClient;
import uk.gov.hmcts.cp.client.EnforcementGatewayClient;
import uk.gov.hmcts.cp.client.GatewayResult;
import uk.gov.hmcts.cp.client.ProsecutionCaseClient;
import uk.gov.hmcts.cp.client.ProsecutionCaseDetails;
import uk.gov.hmcts.cp.config.HearingConfirmedProperties;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.service.task.ExecutableTask;
import uk.gov.hmcts.cp.taskmanager.service.task.Task;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gov.hmcts.cp.service.HearingConfirmationTasks.CONFIRM_HEARING;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo.executionInfo;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.COMPLETED;
import static uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus.INPROGRESS;

/**
 * Confirms one prosecution case's hearing to Libra through the gateway (feature 008, FR-018, FR-020, research R8,
 * data-model §4). Feature 007's rules, moved from {@code EnforcementHearingConfirmationService}: an enforcement case is
 * one whose {@code prosecutionAuthorityOUCode} is {@code cp.enforcement.authority-code}; {@code courtHearingLocation} is
 * the courtroom's OU code, else the court centre code when there is no room or no mapping; date and {@code HH:mm} of
 * the earliest sitting day in Europe/London. Changed by this feature (developer decision 2026-12-22):
 * <ul>
 *   <li>a Progression or courtroom lookup outage is retried (5, 10, 20 s), then parked - never read as "not an
 *       enforcement case" or "no mapping";</li>
 *   <li>an enforcement case without a case URN is parked at once ({@code REJECTED}, {@code CASE_URN_MISSING});</li>
 *   <li>SENDING → SENT; not delivered → retried, then parked; rejected or outcome unknown → parked at once;</li>
 *   <li>every outcome write is checked against the row's version: when a newer event changed the row meanwhile, the
 *       task runs again at once with the newer data instead.</li>
 * </ul>
 * A run that finds the row SENDING was interrupted mid-call (the pod stopped): it is parked as outcome unknown,
 * {@code INTERRUPTED}, never resent automatically (O-1). Exception (Tech Lead review, 2026-12-23): when the gateway
 * answered but the row could not be updated (a database blip), the answer is kept in the job data with the row's
 * version, and the next run records that answer instead: an accepted confirmation ends SENT, never parked as outcome
 * unknown, and a "not delivered" one is retried, never parked as if it might have arrived.
 */
@Slf4j
@Component
@Task(CONFIRM_HEARING)
public class ConfirmHearingTask implements ExecutableTask {

    /** The code of an enforcement case Progression holds without a case URN. */
    public static final String CASE_URN_MISSING = "CASE_URN_MISSING";
    /** The code of a run that found its row SENDING: interrupted mid-call. */
    public static final String INTERRUPTED = "INTERRUPTED";

    /** Job data: the SENDING version the gateway's answer belongs to, and that answer ({@link #SENT_ANSWER} or a code). */
    /* default */ static final String ANSWERED_AT_VERSION = "gatewayAnsweredAtVersion";
    /* default */ static final String ANSWER = "gatewayAnswer";
    /* default */ static final String SENT_ANSWER = "SENT";

    private static final DateTimeFormatter TIME_OF_HEARING_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    /** sittingDay arrives as literal UTC on the wire - must convert to real UK court local time. */
    private static final ZoneId COURT_ZONE = ZoneId.of("Europe/London");

    private final HearingConfirmationStore store;
    private final ProsecutionCaseClient prosecutionCaseClient;
    private final CourtroomOuCodeClient courtroomOuCodeClient;
    private final EnforcementGatewayClient gatewayClient;
    private final JobParking parking;
    private final HearingConfirmedProperties properties;
    private final Clock clock;
    private final String enforcementAuthorityCode;

    public ConfirmHearingTask(final HearingConfirmationStore store, final ProsecutionCaseClient prosecutionCaseClient,
                              final CourtroomOuCodeClient courtroomOuCodeClient, final EnforcementGatewayClient gatewayClient,
                              final JobParking parking, final HearingConfirmedProperties properties, final Clock clock,
                              @Value("${cp.enforcement.authority-code}") final String enforcementAuthorityCode) {
        this.store = store;
        this.prosecutionCaseClient = prosecutionCaseClient;
        this.courtroomOuCodeClient = courtroomOuCodeClient;
        this.gatewayClient = gatewayClient;
        this.parking = parking;
        this.properties = properties;
        this.clock = clock;
        this.enforcementAuthorityCode = enforcementAuthorityCode;
    }

    /** Runs in the job's log context (FR-029): the hearing confirmation id and the task name in the MDC. */
    @Override
    public ExecutionInfo execute(final ExecutionInfo executionInfo) {
        try (JobLogContext _ = JobLogContext.forJob(executionInfo)) {
            return runTask(executionInfo);
        }
    }

    @Override
    public Optional<List<Long>> getRetryDurationsInSecs() {
        final List<Long> durations = new ArrayList<>(properties.getRetryDurations().stream().map(Duration::toSeconds).toList());
        durations.add(durations.getLast()); // the trailing entry's attempt is the last run, never a retry
        return Optional.of(durations);
    }

    private ExecutionInfo runTask(final ExecutionInfo executionInfo) {
        final UUID id = HearingConfirmationTasks.hearingConfirmationIdOf(executionInfo.getJobData());
        final Optional<HearingConfirmationEntity> row = store.find(id);
        final ExecutionInfo next;
        if (row.isEmpty()) {
            log.warn("Hearing confirmation {} not found: nothing to confirm", id);
            next = completed(executionInfo);
        } else {
            next = switch (row.get().getStatus()) {
                case SENT, NOT_ENFORCEMENT -> {
                    log.info("Hearing confirmation {} already {}: nothing to confirm", id, row.get().getStatus());
                    yield completed(executionInfo);
                }
                case SENDING -> answerKeptFor(executionInfo, row.get())
                        .map(answer -> recordKeptAnswer(executionInfo, row.get(), answer))
                        .orElseGet(() -> park(executionInfo, row.get(), row.get().getVersion(), FailureKind.OUTCOME_UNKNOWN, INTERRUPTED));
                case RECEIVED, PARKED -> confirm(executionInfo, row.get());
            };
        }
        return next;
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException") // any lookup failure is retried, never read as "no data" (R6)
    private ExecutionInfo confirm(final ExecutionInfo executionInfo, final HearingConfirmationEntity row) {
        final long version = row.getVersion();
        ExecutionInfo next;
        try {
            final Optional<ProsecutionCaseDetails> details = prosecutionCaseClient.findByCaseId(row.getCaseId());
            if (details.isEmpty() || !isEnforcement(details.get(), row.getCaseId())) {
                next = store.markStatus(row.getId(), version, HearingConfirmationStatus.NOT_ENFORCEMENT, null, null)
                        ? completed(executionInfo) : runAgainNow(executionInfo, row);
            } else if (details.get().caseUrn() == null || details.get().caseUrn().isBlank()) {
                log.warn("Enforcement case {} has no caseURN in Progression: confirmation parked", row.getCaseId());
                next = park(executionInfo, row, version, FailureKind.REJECTED, CASE_URN_MISSING);
            } else {
                next = send(executionInfo, row, version, details.get().caseUrn(), courtHearingLocation(row));
            }
        } catch (RuntimeException e) {
            // class name only: an exception message can quote payload values (constitution IV)
            log.error("Hearing confirmation {} for case {} failed: {}", row.getId(), row.getCaseId(), e.getClass().getSimpleName());
            next = retryOrPark(executionInfo, row, version, FailureKind.NOT_DELIVERED, e.getClass().getSimpleName());
        }
        return next;
    }

    private ExecutionInfo send(final ExecutionInfo executionInfo, final HearingConfirmationEntity row, final long version,
                               final String caseUrn, final String courtHearingLocation) {
        final ExecutionInfo next;
        // built before SENDING, so nothing between the SENDING write and the call can throw (confirm's catch only knows
        // the version read before SENDING)
        final ConfirmedHearing request = toConfirmedHearing(row, caseUrn, courtHearingLocation);
        if (store.markSending(row.getId(), version, caseUrn, courtHearingLocation)) {
            final long sending = version + 1;
            final GatewayResult result = gatewayClient.confirmHearing(request);
            if (result instanceof GatewayResult.Failure failure) {
                final String code = "GATEWAY_" + failure.kind() + (failure.httpStatus() == null ? "" : "_HTTP_" + failure.httpStatus());
                next = failure.kind() == FailureKind.NOT_DELIVERED
                        ? retryOrParkAnswered(executionInfo, row, sending, code)
                        : park(executionInfo, row, sending, failure.kind(), code);
            } else {
                next = recordSent(executionInfo, row, sending);
            }
        } else {
            next = runAgainNow(executionInfo, row);
        }
        return next;
    }

    /** The gateway accepted it: SENT. When that write fails, the answer is kept in the job data for the next run. */
    private ExecutionInfo recordSent(final ExecutionInfo executionInfo, final HearingConfirmationEntity row, final long sending) {
        return writeOrKeepAnswer(executionInfo, row, sending, SENT_ANSWER,
                () -> store.markStatus(row.getId(), sending, HearingConfirmationStatus.SENT, null, null)
                        ? completed(executionInfo) : runAgainNow(executionInfo, row));
    }

    /**
     * Not delivered after SENDING: as {@link #retryOrPark}, except that a failed write keeps the answer in the job data,
     * so the next run retries it instead of reading the SENDING row as interrupted (outcome unknown).
     */
    private ExecutionInfo retryOrParkAnswered(final ExecutionInfo executionInfo, final HearingConfirmationEntity row,
                                              final long sending, final String code) {
        final Integer remaining = executionInfo.getRetryAttemptsRemaining();
        final ExecutionInfo next;
        if (remaining != null && remaining > 1) {
            next = writeOrKeepAnswer(executionInfo, row, sending, code,
                    () -> store.markStatus(row.getId(), sending, HearingConfirmationStatus.RECEIVED, FailureKind.NOT_DELIVERED, code)
                            ? executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build()
                            : runAgainNow(executionInfo, row));
        } else {
            next = park(executionInfo, row, sending, FailureKind.NOT_DELIVERED, code);
        }
        return next;
    }

    /** Records the gateway's answer; when the row cannot be written, keeps the answer in the job data for the next run. */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // a failed status write must not turn an answer into "unknown"
    private ExecutionInfo writeOrKeepAnswer(final ExecutionInfo executionInfo, final HearingConfirmationEntity row,
                                            final long sending, final String answer, final Supplier<ExecutionInfo> write) {
        ExecutionInfo next;
        try {
            next = write.get();
        } catch (RuntimeException e) {
            log.error("Hearing confirmation {}: gateway answer {} could not be saved ({}); saved by the next run", row.getId(),
                    answer, e.getClass().getSimpleName());
            next = keepAnswer(executionInfo, sending, answer);
        }
        return next;
    }

    /** The answer kept by an earlier run for the row's current SENDING version, if any. */
    private static Optional<String> answerKeptFor(final ExecutionInfo executionInfo, final HearingConfirmationEntity row) {
        final JsonObject jobData = executionInfo.getJobData();
        final Optional<String> answer;
        if (jobData != null && jobData.get(ANSWERED_AT_VERSION) instanceof JsonNumber atVersion
                && atVersion.longValue() == row.getVersion() && jobData.containsKey(ANSWER)) {
            answer = Optional.of(jobData.getString(ANSWER));
        } else {
            answer = Optional.empty();
        }
        return answer;
    }

    private ExecutionInfo recordKeptAnswer(final ExecutionInfo executionInfo, final HearingConfirmationEntity row,
                                           final String answer) {
        log.info("Hearing confirmation {}: saving the gateway answer an earlier run could not save ({})", row.getId(), answer);
        return SENT_ANSWER.equals(answer)
                ? recordSent(executionInfo, row, row.getVersion())
                : retryOrParkAnswered(executionInfo, row, row.getVersion(), answer);
    }

    /**
     * Runs again after the first retry delay with the answer in the job data (cp-task-manager saves job data on this
     * path, not on a retry); no attempt is used. Should the job data not be saved either, the next run finds the row
     * SENDING without an answer and parks it as outcome unknown: never a resend.
     */
    private ExecutionInfo keepAnswer(final ExecutionInfo executionInfo, final long sending, final String answer) {
        final JsonObject jobData = Json.createObjectBuilder(executionInfo.getJobData())
                .add(ANSWERED_AT_VERSION, sending).add(ANSWER, answer).build();
        return executionInfo().from(executionInfo).withJobData(jobData).withExecutionStatus(INPROGRESS).withShouldRetry(false)
                .withAssignedTaskStartTime(ZonedDateTime.now(clock).plus(properties.getRetryDurations().getFirst())).build();
    }

    /**
     * The allocated courtroom's OU code, falling back to the court centre's own OU code when the hearing has no room yet
     * or Reference Data has no mapping for it (feature 007's rule); an outage throws and is retried.
     */
    private String courtHearingLocation(final HearingConfirmationEntity row) {
        final String location;
        if (row.getCourtRoomId() == null) {
            location = row.getCourtCentreCode();
        } else {
            final Optional<String> courtroomOuCode = courtroomOuCodeClient.findCourtroomOuCode(row.getCourtRoomId());
            location = courtroomOuCode.orElse(row.getCourtCentreCode());
            if (courtroomOuCode.isPresent()) {
                log.info("Courtroom {} resolved to courtHearingLocation {}", row.getCourtRoomId(), location);
            } else {
                log.warn("No OU code for courtroom {}: courtHearingLocation falls back to the court centre code {}",
                        row.getCourtRoomId(), location);
            }
        }
        return location;
    }

    private boolean isEnforcement(final ProsecutionCaseDetails details, final UUID caseId) {
        final boolean enforcement = enforcementAuthorityCode.equals(details.prosecutionAuthorityOUCode());
        if (!enforcement) {
            log.info("Case {} is not an enforcement case: no confirmedHearing callback", caseId);
        }
        return enforcement;
    }

    private static ConfirmedHearing toConfirmedHearing(final HearingConfirmationEntity row, final String caseUrn,
                                                        final String courtHearingLocation) {
        final ZonedDateTime courtLocalSittingDay = row.getSittingDay().atZone(COURT_ZONE);
        return new ConfirmedHearing().caseUrn(caseUrn).courtHearingLocation(courtHearingLocation)
                .dateOfHearing(courtLocalSittingDay.toLocalDate()).timeOfHearing(courtLocalSittingDay.format(TIME_OF_HEARING_FORMAT));
    }

    /** Retried while attempts remain (the row shows the failure meanwhile), then parked. */
    private ExecutionInfo retryOrPark(final ExecutionInfo executionInfo, final HearingConfirmationEntity row, final long version,
                                      final FailureKind kind, final String code) {
        final Integer remaining = executionInfo.getRetryAttemptsRemaining();
        final ExecutionInfo next;
        if (remaining != null && remaining > 1) {
            // a failed status write must not stop the retry (FR-012)
            final boolean current = markOrAssumeCurrent(row, version, HearingConfirmationStatus.RECEIVED, kind, code);
            next = current ? executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(true).build()
                    : runAgainNow(executionInfo, row);
        } else {
            next = park(executionInfo, row, version, kind, code);
        }
        return next;
    }

    /** Parks the job (FR-009); also when the status cannot be saved (FR-012), but not over a newer event's data. */
    private ExecutionInfo park(final ExecutionInfo executionInfo, final HearingConfirmationEntity row, final long version,
                               final FailureKind kind, final String code) {
        // the job row first, so a run that finds the row PARKED is always a restart by support (JobParking.parkRunningJob)
        parking.parkRunningJob(executionInfo);
        // a failed status write must not stop the park (FR-012)
        final boolean current = markOrAssumeCurrent(row, version, HearingConfirmationStatus.PARKED, kind, code);
        return current ? parking.park(executionInfo, EnforcementFlow.HEARING_CONFIRMED, row.getId(), kind, code)
                : runAgainNow(executionInfo, row);
    }

    /**
     * The version-checked status write of a retry or a park: false when a newer event changed the row meanwhile; true
     * also when the write itself fails (FR-012), so the retry or park still happens.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // a failed status write must not stop the retry or park (FR-012)
    private boolean markOrAssumeCurrent(final HearingConfirmationEntity row, final long version, final HearingConfirmationStatus status,
                                        final FailureKind kind, final String code) {
        boolean current = true;
        try {
            current = store.markStatus(row.getId(), version, status, kind, code);
        } catch (RuntimeException e) {
            log.error("Hearing confirmation {}: status {} ({}) could not be saved ({})", row.getId(), status, code,
                    e.getClass().getSimpleName());
        }
        return current;
    }

    /**
     * The row changed while this run worked on it (its version-checked write failed). It is read again: a newer event
     * (RECEIVED) runs again at once with the newer data; a row the stale sweeper parked meanwhile (this run took longer
     * than the threshold) stays parked and is never resent (outcome unknown, O-1); a finished row ends the job.
     */
    private ExecutionInfo runAgainNow(final ExecutionInfo executionInfo, final HearingConfirmationEntity row) {
        final HearingConfirmationStatus now = store.find(row.getId()).map(HearingConfirmationEntity::getStatus).orElse(null);
        final ExecutionInfo next;
        if (now == HearingConfirmationStatus.RECEIVED) {
            log.info("Hearing confirmation {} was changed by a newer event: runs again now", row.getId());
            next = executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(false)
                    .withAssignedTaskStartTime(ZonedDateTime.now(clock)).build();
        } else if (now == HearingConfirmationStatus.PARKED) {
            log.warn("Hearing confirmation {} was parked while this run worked on it: stays parked", row.getId());
            next = executionInfo().from(executionInfo).withExecutionStatus(INPROGRESS).withShouldRetry(false)
                    .withAssignedTaskStartTime(JobParking.PARKED_UNTIL).build();
        } else {
            log.info("Hearing confirmation {} is {}: nothing more to do", row.getId(), now);
            next = completed(executionInfo);
        }
        return next;
    }

    private static ExecutionInfo completed(final ExecutionInfo executionInfo) {
        return executionInfo().from(executionInfo).withExecutionStatus(COMPLETED).withShouldRetry(false).build();
    }
}
