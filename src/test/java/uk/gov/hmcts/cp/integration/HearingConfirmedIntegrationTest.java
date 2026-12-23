package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingConfirmationEntity;
import uk.gov.hmcts.cp.entity.HearingConfirmationStatus;
import uk.gov.hmcts.cp.repository.HearingConfirmationRepository;
import uk.gov.hmcts.cp.service.HearingConfirmationSweeper;

import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Feature 008 (US3, FR-018 to FR-021, research R8, R16; tasks T063): hearing confirmed end to end with the embedded
 * broker and WireMock (Progression, Reference Data, the gateway): saved before the message is acknowledged, retried,
 * parked, restarted, newer wins, and redelivered when the save fails. Each test uses its own hearing and case ids.
 */
@ExtendWith(OutputCaptureExtension.class)
class HearingConfirmedIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String REFERENCEDATA_MAPPINGS = "/referencedata-query-api/query/api/rest/referencedata/police-opt-courtroom-mappings";
    private static final String RESTART_PARKED_JOB = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL,"
            + " worker_lock_time = NULL WHERE job_data::jsonb ->> 'hearingConfirmationId' = ? AND assigned_task_start_time = '2050-01-01T00:00:00Z'";

    @Autowired
    private HearingConfirmationRepository confirmations;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private HearingConfirmationSweeper sweeper;

    private final UUID hearingId = UUID.randomUUID();
    private final UUID caseId = UUID.randomUUID();
    private final String caseUrn = "HC" + caseId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);

    @AfterEach
    void dropTheFailingTrigger() {
        jdbc.execute("DROP TRIGGER IF EXISTS hc_fail_first_saves ON hearing_confirmation");
        jdbc.execute("DROP FUNCTION IF EXISTS hc_fail_first_saves()");
        jdbc.execute("DROP SEQUENCE IF EXISTS hc_fail_seq");
        jdbc.execute("DROP TABLE IF EXISTS hc_fail_case");
    }

    @Test
    void anEnforcementCaseShouldBeSavedThenSentOnce(final CapturedOutput output) {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(200);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(row()).satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(HearingConfirmationStatus.SENT);
            assertThat(row.getAttemptCount()).isEqualTo(1);
            assertThat(row.getCaseUrn()).isEqualTo(caseUrn);
            assertThat(row.getCourtHearingLocation()).isEqualTo("B01LY00");
            assertThat(row.getFailureKind()).isNull();
        });
        assertThat(callbacks()).singleElement().satisfies(body -> assertThat(body).contains("\"timeOfHearing\":\"10:30\""));
        // FR-029, R15: the message's lines carry the hearing id and the JMS message id; the job's lines the row id and task
        final String rowId = row().getId().toString();
        assertThat(output.getAll().lines().filter(line -> line.contains("Hearing confirmed event received") && line.contains(hearingId.toString())))
                .singleElement().satisfies(line -> assertThat(line).contains("\"correlationId\":\"" + hearingId + "\"").contains("\"jmsMessageId\":\"ID:"));
        assertThat(output.getAll().lines().filter(line -> line.contains("confirmedHearing accepted for caseUrn " + caseUrn)))
                .singleElement().satisfies(line -> assertThat(line).contains("\"correlationId\":\"" + rowId + "\"")
                        .contains("\"taskName\":\"CONFIRM_HEARING\""));
        // FR-025: the job data holds the row id only
        assertThat(jobData()).allMatch(data -> data.replaceAll("\\s", "").equals("{\"hearingConfirmationId\":\"" + rowId + "\"}"));
    }

    // FR-020: a Progression outage is retried, never read as "not an enforcement case"
    @Test
    void aProgressionOutageShouldBeRetriedThenSent() {
        STUBS.stubFor(get(urlEqualTo(PROGRESSION_CASES_PATH + caseId)).atPriority(1).inScenario("progression-" + caseId)
                .whenScenarioStateIs(Scenario.STARTED).willReturn(aResponse().withStatus(503)).willSetStateTo("up"));
        STUBS.stubFor(get(urlEqualTo(PROGRESSION_CASES_PATH + caseId)).atPriority(1).inScenario("progression-" + caseId)
                .whenScenarioStateIs("up").willReturn(progressionCase(ENFORCEMENT_OU_CODE)));
        gatewayAnswers(200);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(row().getStatus()).isEqualTo(HearingConfirmationStatus.SENT);
        assertThat(callbacks()).hasSize(1);
    }

    @Test
    void aCaseThatIsNotAnEnforcementCaseShouldEndNotEnforcementWithoutACall() {
        stubProgressionCase(caseId.toString(), "TFL", caseUrn);
        gatewayAnswers(200);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(row().getStatus()).isEqualTo(HearingConfirmationStatus.NOT_ENFORCEMENT);
        assertThat(callbacks()).isEmpty();
    }

    // FR-003: a courtroom lookup outage is retried, then sent with the courtroom's OU code (not the court centre's)
    @Test
    void aReferenceDataOutageShouldBeRetriedThenSentWithTheCourtroomOuCode() {
        final UUID roomId = UUID.randomUUID();
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        final String mapping = REFERENCEDATA_MAPPINGS + "?courtRoomUuid=" + roomId;
        STUBS.stubFor(get(urlEqualTo(mapping)).atPriority(1).inScenario("refdata-" + roomId).whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500)).willSetStateTo("up"));
        STUBS.stubFor(get(urlEqualTo(mapping)).atPriority(1).inScenario("refdata-" + roomId).whenScenarioStateIs("up")
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("{\"ouCourtRoomCodes\":[\"B01LY07\"]}")));
        gatewayAnswers(200);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", roomId);
        awaitHearingConfirmedProcessed();

        assertThat(row().getStatus()).isEqualTo(HearingConfirmationStatus.SENT);
        assertThat(callbacks()).singleElement().satisfies(body -> assertThat(body).contains("\"courtHearingLocation\":\"B01LY07\""));
    }

    // Q4, Q5: not delivered on every attempt → retried, then parked; support restarts it and it is sent once
    @Test
    void aConfirmationNotDeliveredShouldBeParkedThenSentOnceAfterARestart() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(503);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertParked(FailureKind.NOT_DELIVERED, "GATEWAY_NOT_DELIVERED_HTTP_503");
        assertThat(callbacks()).hasSize(4);

        gatewayAnswers(200);
        assertThat(jdbc.update(RESTART_PARKED_JOB, row().getId().toString())).isEqualTo(1);
        await().atMost(PROCESSING_TIMEOUT).until(() -> row().getStatus() == HearingConfirmationStatus.SENT);
        assertThat(callbacks()).hasSize(5);
    }

    // FR-025: the gateway's error body (it can echo personal data) is never logged or stored; the code only
    @Test
    void aRejectedConfirmationShouldBeParkedAtOnce(final CapturedOutput output) {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(422);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertParked(FailureKind.REJECTED, "GATEWAY_REJECTED_HTTP_422");
        assertThat(callbacks()).hasSize(1);
        assertThat(output.getAll()).doesNotContain("Edward", "Harrison");
    }

    // O-1: Libra may have it - parked at once and never resent automatically
    @Test
    void anOutcomeUnknownConfirmationShouldBeParkedAtOnceNotResent() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(504);

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertParked(FailureKind.OUTCOME_UNKNOWN, "GATEWAY_OUTCOME_UNKNOWN_HTTP_504");
        assertThat(callbacks()).hasSize(1);
    }

    // FR-021: a newer event replaces a parked one, and its data is sent
    @Test
    void aNewerEventShouldReplaceAParkedOne() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(422);
        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();
        assertParked(FailureKind.REJECTED, "GATEWAY_REJECTED_HTTP_422");

        gatewayAnswers(200);
        publish("2026-07-02T09:00:00Z", "2026-07-20T13:00:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(row()).satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(HearingConfirmationStatus.SENT);
            assertThat(row.getFailureKind()).isNull();
            assertThat(row.getLastError()).isNull();
        });
        assertThat(callbacks()).hasSize(2).last().satisfies(body -> assertThat(body).contains("\"dateOfHearing\":\"2026-07-20\"")
                .contains("\"timeOfHearing\":\"14:00\""));
        assertThat(confirmations.findAll()).filteredOn(row -> row.getCaseId().equals(caseId)).hasSize(1);
    }

    // FR-021: an older event is dropped
    @Test
    void anOlderEventShouldBeDropped() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(200);
        publish("2026-07-02T09:00:00Z", "2026-07-20T13:00:00.000Z", null);
        awaitHearingConfirmedProcessed();

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(callbacks()).singleElement().satisfies(body -> assertThat(body).contains("\"dateOfHearing\":\"2026-07-20\""));
        assertThat(row().getSittingDay()).isEqualTo(java.time.Instant.parse("2026-07-20T13:00:00Z"));
    }

    // FR-019: a save that fails is not acknowledged; Artemis redelivers the message and it is saved and sent once
    @Test
    void aMessageWhoseSaveFailsShouldBeRedeliveredAndSentOnce(final CapturedOutput output) {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(200);
        // the database refuses the first two saves of this case's row
        jdbc.execute("CREATE SEQUENCE hc_fail_seq");
        jdbc.execute("CREATE TABLE hc_fail_case (case_id text)");
        jdbc.update("INSERT INTO hc_fail_case (case_id) VALUES (?)", caseId.toString());
        jdbc.execute("CREATE FUNCTION hc_fail_first_saves() RETURNS trigger AS $$ BEGIN"
                + " IF NEW.case_id::text IN (SELECT case_id FROM hc_fail_case) AND nextval('hc_fail_seq') <= 2"
                + " THEN RAISE EXCEPTION 'database down'; END IF; RETURN NEW; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER hc_fail_first_saves BEFORE INSERT ON hearing_confirmation FOR EACH ROW EXECUTE FUNCTION hc_fail_first_saves()");

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();

        assertThat(row().getStatus()).isEqualTo(HearingConfirmationStatus.SENT);
        assertThat(callbacks()).hasSize(1);
        assertThat(output.getAll().lines().filter(line -> line.contains("Hearing confirmed event received")
                && line.contains("hearing=" + hearingId))).hasSize(3);
    }

    // Tech Lead review (2026-12-23): Libra accepted it, but the database refused the SENT write once. The answer is kept
    // in the job data and saved by the next run: the row ends SENT, never parked as outcome unknown, and nothing is resent
    @Test
    void anAcceptedConfirmationWhoseSentWriteFailsShouldEndSentNotParked(final CapturedOutput output) {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(200);
        // the database refuses the first SENT write of this case's row
        jdbc.execute("CREATE SEQUENCE hc_fail_seq");
        jdbc.execute("CREATE TABLE hc_fail_case (case_id text)");
        jdbc.update("INSERT INTO hc_fail_case (case_id) VALUES (?)", caseId.toString());
        jdbc.execute("CREATE FUNCTION hc_fail_first_saves() RETURNS trigger AS $$ BEGIN"
                + " IF NEW.status::text = 'SENT' AND NEW.case_id::text IN (SELECT case_id FROM hc_fail_case) THEN"
                + " IF nextval('hc_fail_seq') <= 1 THEN RAISE EXCEPTION 'database down'; END IF; END IF;"
                + " RETURN NEW; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER hc_fail_first_saves BEFORE UPDATE ON hearing_confirmation FOR EACH ROW EXECUTE FUNCTION hc_fail_first_saves()");

        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);

        await().atMost(PROCESSING_TIMEOUT).until(() -> row().getStatus() == HearingConfirmationStatus.SENT);
        assertThat(row()).satisfies(row -> {
            assertThat(row.getAttemptCount()).isEqualTo(1);
            assertThat(row.getFailureKind()).isNull();
            assertThat(row.getLastError()).isNull();
        });
        assertThat(callbacks()).hasSize(1);
        // two SENT writes: the one refused, then the next run's
        assertThat(jdbc.queryForObject("SELECT last_value FROM hc_fail_seq", Long.class)).isEqualTo(2L);
        assertThat(output.getAll()).contains("gateway answer SENT could not be saved");
        final String rowId = row().getId().toString();
        assertThat(output.getAll().lines().filter(line -> line.contains("PARKED flow=") && line.contains(rowId))).isEmpty();
    }

    // FR-005, R5: a confirmation left SENDING by a stopped pod is parked as outcome unknown with its job; a fresh lock
    // is left to its run
    @Test
    void aConfirmationInterruptedMidSendShouldBeParkedByTheSweeper() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(422);
        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();
        final UUID id = row().getId();
        interrupted(id, "10 minutes");

        sweeper.sweep();

        assertParked(FailureKind.OUTCOME_UNKNOWN, "INTERRUPTED");
        assertThat(jdbc.queryForMap("SELECT worker_id, retry_attempts_remaining FROM jobs WHERE job_data::jsonb ->> 'hearingConfirmationId' = ?"
                + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'", id.toString()))
                .containsEntry("worker_id", null).containsEntry("retry_attempts_remaining", 1);

        interrupted(id, "0 minutes");
        sweeper.sweep();

        assertThat(row().getStatus()).isEqualTo(HearingConfirmationStatus.SENDING);
    }

    // feature 008 review: a newer event arrived while the row was SENDING under a pod that then stopped: the row is
    // RECEIVED with the newer data, but its job is still locked by the stopped pod (cp-task-manager never releases it).
    // The sweeper releases the job and the newer confirmation is sent
    @Test
    void newerDataStuckUnderAStoppedPodsLockShouldBeSentAfterTheSweep() {
        stubProgressionCase(caseId.toString(), ENFORCEMENT_OU_CODE, caseUrn);
        gatewayAnswers(422);
        publish("2026-07-01T09:00:00Z", "2026-07-15T09:30:00.000Z", null);
        awaitHearingConfirmedProcessed();
        final UUID id = row().getId();
        gatewayAnswers(200);
        jdbc.update("UPDATE hearing_confirmation SET status = 'RECEIVED', failure_kind = NULL, last_error = NULL,"
                + " sitting_day = '2026-07-20T13:00:00Z', updated_at = now() - interval '10 minutes' WHERE id = ?", id);
        jdbc.update("UPDATE jobs SET worker_id = ?, worker_lock_time = now() - interval '10 minutes',"
                + " assigned_task_start_time = now() - interval '10 minutes' WHERE job_data::jsonb ->> 'hearingConfirmationId' = ?",
                UUID.randomUUID(), id.toString());

        sweeper.sweep();

        await().atMost(PROCESSING_TIMEOUT).until(() -> row().getStatus() == HearingConfirmationStatus.SENT);
        assertThat(callbacks()).last().satisfies(body -> assertThat(body).contains("\"dateOfHearing\":\"2026-07-20\""));
    }

    /** As a stopped pod leaves it: SENDING for 10 minutes, its job locked by a worker since {@code lockAge} ago. */
    private void interrupted(final UUID id, final String lockAge) {
        jdbc.update("UPDATE hearing_confirmation SET status = 'SENDING', updated_at = now() - interval '10 minutes' WHERE id = ?", id);
        jdbc.update("UPDATE jobs SET worker_id = ?, worker_lock_time = now() - CAST(? AS interval),"
                + " assigned_task_start_time = now() - interval '10 minutes' WHERE job_data::jsonb ->> 'hearingConfirmationId' = ?",
                UUID.randomUUID(), lockAge, id.toString());
    }

    private void publish(final String createdAt, final String sittingDay, final UUID roomId) {
        publishPublicEvent(HEARING_CONFIRMED, "{\"_metadata\":{\"name\":\"" + HEARING_CONFIRMED + "\",\"createdAt\":\"" + createdAt + "\"},"
                + "\"confirmedHearing\":{\"id\":\"" + hearingId + "\",\"courtCentre\":{\"code\":\"B01LY00\""
                + (roomId == null ? "" : ",\"roomId\":\"" + roomId + "\"") + "},\"hearingDays\":[{\"sittingDay\":\"" + sittingDay + "\"}],"
                + "\"prosecutionCases\":[{\"id\":\"" + caseId + "\"}]}}");
    }

    /** The gateway's answer, with its error code for the status (contracts/gateway-failure-responses.md). */
    private static void gatewayAnswers(final int status) {
        final String error = switch (status) {
            case 503 -> "LIBRA_NOT_DELIVERED";
            case 422 -> "LIBRA_REJECTED";
            default -> "LIBRA_OUTCOME_UNKNOWN";
        };
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).atPriority(5).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(status == 200 ? "" : "{\"error\":\"" + error + "\",\"message\":\"defendant Edward Harrison\"}")));
    }

    private com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder progressionCase(final String ouCode) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/vnd.progression.query.case+json")
                .withBody("{\"prosecutionCase\":{\"prosecutionCaseIdentifier\":{\"prosecutionAuthorityOUCode\":\"" + ouCode
                        + "\",\"caseURN\":\"" + caseUrn + "\"}}}");
    }

    private HearingConfirmationEntity row() {
        return confirmations.findByCaseIdAndHearingId(caseId, hearingId).orElseThrow();
    }

    private void assertParked(final FailureKind kind, final String code) {
        assertThat(row()).satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(HearingConfirmationStatus.PARKED);
            assertThat(row.getFailureKind()).isEqualTo(kind);
            assertThat(row.getLastError()).isEqualTo(code);
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jobs WHERE job_data::jsonb ->> 'hearingConfirmationId' = ?"
                + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'", Integer.class, row().getId().toString())).isEqualTo(1);
    }

    /** The gateway calls of this test's case. */
    private List<String> callbacks() {
        return confirmedHearingCallbacks().stream().map(request -> request.getBodyAsString())
                .filter(body -> body.contains(caseUrn)).toList();
    }

    private List<String> jobData() {
        return jdbc.queryForList("SELECT job_data FROM jobs WHERE job_data::jsonb ->> 'hearingConfirmationId' = ?", String.class,
                row().getId().toString());
    }
}
