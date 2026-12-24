package uk.gov.hmcts.cp.integration;

import com.azure.messaging.servicebus.ServiceBusMessage;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import uk.gov.hmcts.cp.entity.CaseMaterialStatus;
import uk.gov.hmcts.cp.entity.EnforcementResultNotificationEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.service.ResultNotificationParker;
import uk.gov.hmcts.cp.service.ResultNotificationReplyListener;
import uk.gov.hmcts.cp.service.ResultNotificationTasks;
import uk.gov.hmcts.cp.service.ResultNotificationWaitSweeper;

import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;

/**
 * Feature 005 (CIMD-4548) end to end: a share with a trigger shortCode reaches {@code DOC_REQUESTED}, the doc
 * generator's own completion event (simulated on the embedded broker, same as {@code PublicEventLoggingListener}'s
 * single subscription) drives {@code DOC_READY}/{@code DOC_FAILED}, and the gateway's own result event (simulated
 * by calling {@link ResultNotificationReplyListener#handle} directly - research.md R12: no embedded-broker
 * equivalent exists for Azure Service Bus) drives {@code SENT}/{@code EMAIL_FAILED}. Blob and Service Bus SDK
 * clients are faked ({@link ResultNotificationTestFakesConfig}), not real Azure/Azurite. FR-020's Case Material
 * attachment is also exercised here, queued off the same {@code document-available} event, independently of the
 * email path (FR-010 extended).
 */
@ExtendWith(OutputCaptureExtension.class)
class ResultNotificationFlowIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String FIXTURE = "events/hearing-resulted-result-notification.json";
    private static final String RELATED_REFERENCE_NUMBER = "1230050001A";
    private static final String TRIGGER_SHORT_CODE_DEFINITION_ID = "7b1c2d3e-0000-4000-8000-000000000506";
    private static final String DOC_GENERATOR_PATH =
            "/systemdocgenerator-command-api/command/api/rest/systemdocgenerator/documents/generate-document";
    private static final String ORIGINATING_SOURCE = "service-cp-crime-results-enforcementworkflow";
    // CIMD-4831 confirmed this is the same enforcement-area lookup CIMD-4640 uses, by accountDivisionCode, not a
    // separate /internal/{divisionCode} path; the team inbox is the area's own "email" field, not "teamEmail"
    private static final String ENFORCEMENT_AREA_PATH = "/referencedata-query-api/query/api/rest/referencedata/enforcement-area";
    private static final String CPPNAME_DOCUMENT_AVAILABLE = "public.systemdocgenerator.events.document-available";
    private static final String CPPNAME_GENERATION_FAILED = "public.systemdocgenerator.events.generation-failed";
    // FR-020: materialId is generated at runtime, so the stub matches any UUID in the path
    private static final String PROGRESSION_COURT_DOCUMENT_PATH_PATTERN =
            "/progression-command-api/command/api/rest/progression/courtdocument/.*";

    @Autowired
    private ResultNotificationReplyListener replyListener;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ResultNotificationWaitSweeper waitSweeper;

    @Autowired
    private ServiceBusSenderClient emailSenderClient;

    /** contracts/parked-job.md: one row's parked job, by its result notification id. */
    private static final String RESTART_PARKED_JOB = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL,"
            + " worker_lock_time = NULL WHERE job_data::jsonb ->> 'resultNotificationId' = ? AND assigned_task_start_time = '2050-01-01T00:00:00Z'";

    @Value("${cp.messaging.public-event-topic}")
    private String publicEventTopic;

    @BeforeEach
    void stubFeature005Dependencies() {
        stubShortCode(TRIGGER_SHORT_CODE_DEFINITION_ID, "CW");
        STUBS.stubFor(get(urlPathEqualTo(ENFORCEMENT_AREA_PATH))
                .withQueryParam("accountDivisionCode", equalTo("123"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"accountDivisionCode\":123,\"email\":\"enforcement-team@example.gov.uk\"}")));
        STUBS.stubFor(post(urlEqualTo(DOC_GENERATOR_PATH)).willReturn(aResponse().withStatus(202)));
        // FR-020: succeeds by default for every test; case_material_failure_should_not_affect_the_independent_email_dispatch
        // below overrides this to fail only the Case Material path
        STUBS.stubFor(post(urlPathMatching(PROGRESSION_COURT_DOCUMENT_PATH_PATTERN)).willReturn(aResponse().withStatus(202)));
    }

    @Test
    void positive_path_should_reach_sent_and_purge_both_blobs(final CapturedOutput output) {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-positive");

        final EnforcementResultNotificationEntity docRequested = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);
        assertThat(docRequested.getTeamEmail()).isEqualTo("enforcement-team@example.gov.uk");
        assertThat(docRequested.getDivisionCode()).isEqualTo("123");

        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, docRequested.getId(), null);
        awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_REQUESTED);

        replyListener.handle("notification-sent", "{\"notificationId\":\"" + docRequested.getId()
                + "\",\"sentTime\":\"2026-05-03T14:35:00Z\"}");

        final EnforcementResultNotificationEntity sent = awaitStatus(triggerNotificationId, ResultNotificationStatus.SENT);
        // FR-018, feature 008 review: purged once the email is SENT and the case material attached, by whichever is last
        await().atMost(PROCESSING_TIMEOUT).until(() -> rowFor(triggerNotificationId).orElseThrow().getPurgedAt() != null);
        // feature 008 (FR-011): one email, even when the case material task writes the same row at the same time
        assertThat(emailsTo(sent.getId())).isEqualTo(1);
        // FR-016: every SENT outcome is logged with caseUrn, Division Code, team email, shortCodes, sharing user, timestamp
        assertThat(withoutTempDiagnostics(output.getAll())).contains(sent.getId().toString())
                .contains("SENT: caseUrn=E005000501", "divisionCode=123", "teamEmail=enforcement-team@example.gov.uk")
                .contains("CW");
        // FR-020: the Case Material attachment reaches ATTACHED independently, alongside the email outcome
        assertThat(awaitCaseMaterialStatus(triggerNotificationId, CaseMaterialStatus.ATTACHED).getMaterialId()).isNotNull();
    }

    // FR-010/FR-020: a Case Material failure must never affect email dispatch, and vice versa
    @Test
    void case_material_failure_should_not_affect_the_independent_email_dispatch() {
        STUBS.stubFor(post(urlPathMatching(PROGRESSION_COURT_DOCUMENT_PATH_PATTERN)).willReturn(aResponse().withStatus(503)));
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-case-material-failed");
        final EnforcementResultNotificationEntity docRequested = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);

        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, docRequested.getId(), null);

        final EnforcementResultNotificationEntity caseMaterialFailed =
                awaitCaseMaterialStatus(triggerNotificationId, CaseMaterialStatus.UPLOAD_FAILED);
        assertThat(caseMaterialFailed.getStatus()).isNotEqualTo(ResultNotificationStatus.EMAIL_FAILED);

        replyListener.handle("notification-sent", "{\"notificationId\":\"" + docRequested.getId()
                + "\",\"sentTime\":\"2026-05-03T14:35:00Z\"}");

        final EnforcementResultNotificationEntity sent = awaitStatus(triggerNotificationId, ResultNotificationStatus.SENT);
        assertThat(sent.getCaseMaterialStatus()).isEqualTo(CaseMaterialStatus.UPLOAD_FAILED);
    }

    // feature 008 (FR-023, design gap 012; tasks T051): parked with a MATCH job, a code only (the reason is not kept)
    @Test
    void doc_generation_failure_should_end_doc_failed_and_parked_without_an_email_or_a_purge() {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-doc-failed");
        final EnforcementResultNotificationEntity docRequested = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);

        publishDocGeneratorEvent(CPPNAME_GENERATION_FAILED, docRequested.getId(), "TEMPLATE_NOT_FOUND");

        final EnforcementResultNotificationEntity failed = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_FAILED);
        assertThat(failed.getLastError()).isEqualTo(ResultNotificationParker.DOC_GENERATION_FAILED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
        assertThat(failed.getPurgedAt()).isNull();
        assertParkedJob(failed.getId(), ResultNotificationTasks.MATCH_RESULT_NOTIFICATION);
    }

    // feature 008 (FR-023, FR-025, design gap 012; tasks T051): parked with a DISPATCH job; Notify's text is not kept
    @Test
    void email_send_failure_after_acceptance_should_end_email_failed_and_parked_without_a_purge(final CapturedOutput output) {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-email-failed");
        final EnforcementResultNotificationEntity docRequested = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);
        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, docRequested.getId(), null);
        awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_REQUESTED);

        replyListener.handle("notification-failed", "{\"notificationId\":\"" + docRequested.getId()
                + "\",\"failedTime\":\"2026-05-03T14:35:00Z\",\"errorMessage\":\"mailbox someone@example.com full\"}");

        final EnforcementResultNotificationEntity failed = awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_FAILED);
        assertThat(failed.getLastError()).isEqualTo(ResultNotificationParker.EMAIL_NOT_DELIVERED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
        assertThat(failed.getPurgedAt()).isNull();
        assertParkedJob(failed.getId(), ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL);
        assertThat(output.getAll()).doesNotContain("someone@example.com");
    }

    // the gateway's own schema validation rejects the command outright, before ever attempting to send - no
    // notificationId of its own; correlates via its echoed originalEventPayload (research.md R1)
    @Test
    void email_validation_rejection_should_end_email_failed_correlated_via_the_original_payload() {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-validation-failed");
        final EnforcementResultNotificationEntity docRequested = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);
        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, docRequested.getId(), null);
        awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_REQUESTED);

        final String originalCommand = "{\"notificationId\":\"" + docRequested.getId()
                + "\",\"templateId\":\"t\",\"sendToAddress\":\"bad\"}";
        final String escapedOriginalCommand = originalCommand.replace("\"", "\\\"");
        replyListener.handle("notification-validation-failed", "{\"reason\":\"PAYLOAD_VALIDATION_FAILED\","
                + "\"details\":\"sendToAddress: must be a valid email\",\"originalEventPayload\":\"" + escapedOriginalCommand + "\"}");

        // feature 008 (design gap 012): parked as rejected; the reason and details are not kept
        final EnforcementResultNotificationEntity failed = awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_FAILED);
        assertThat(failed.getLastError()).isEqualTo(ResultNotificationParker.EMAIL_REJECTED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.REJECTED);
        assertThat(failed.getPurgedAt()).isNull();
        // feature 008 review: a rejected email restarts from MATCH, which reads the inbox again once it is fixed
        assertParkedJob(failed.getId(), ResultNotificationTasks.MATCH_RESULT_NOTIFICATION);
    }

    // ---- Feature 008 (US4, FR-022, FR-023; tasks T051): every failed step is parked and a restart completes it ----

    @Test
    void document_service_down_on_every_retry_should_park_and_a_restart_should_send_one_email(final CapturedOutput output) {
        STUBS.stubFor(post(urlEqualTo(DOC_GENERATOR_PATH)).willReturn(aResponse().withStatus(503)));
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-doc-service-down");

        final EnforcementResultNotificationEntity failed = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_FAILED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
        assertThat(failed.getLastError()).isEqualTo("DocGenerationUnavailableException");
        awaitParkedJob(failed.getId(), ResultNotificationTasks.MATCH_RESULT_NOTIFICATION);
        // FR-029: the PARKED line carries the row id and the task name in its log context
        assertThat(output.getAll().lines().filter(line -> line.contains("PARKED flow=RESULT_NOTIFICATION")
                && line.contains(failed.getId().toString())))
                .anyMatch(line -> line.contains("\"correlationId\":\"" + failed.getId() + "\"")
                        && line.contains("\"taskName\":\"" + ResultNotificationTasks.MATCH_RESULT_NOTIFICATION + "\""));

        STUBS.stubFor(post(urlEqualTo(DOC_GENERATOR_PATH)).willReturn(aResponse().withStatus(202)));
        restartAndSend(triggerNotificationId, failed.getId());
    }

    @Test
    void document_never_answered_should_be_parked_by_the_wait_sweeper_and_a_restart_should_send_one_email() {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-doc-timeout");
        final UUID id = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED).getId();
        awaitNoJob(id);
        waitedSinceAnHourAgo(id);

        waitSweeper.sweep();

        final EnforcementResultNotificationEntity failed = rowFor(triggerNotificationId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(ResultNotificationStatus.DOC_FAILED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
        assertThat(failed.getLastError()).isEqualTo(ResultNotificationParker.DOC_TIMEOUT);
        assertParkedJob(id, ResultNotificationTasks.MATCH_RESULT_NOTIFICATION);

        // a late answer from the document service for the parked row changes nothing: one parked job only
        publishDocGeneratorEvent(CPPNAME_GENERATION_FAILED, id, "LATE");
        org.awaitility.Awaitility.await().during(java.time.Duration.ofSeconds(2)).atMost(java.time.Duration.ofSeconds(4))
                .until(() -> parkedJobs(id) == 1);

        restartAndSend(triggerNotificationId, id);
    }

    @Test
    void email_never_answered_should_be_parked_as_outcome_unknown_by_the_wait_sweeper() {
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-email-timeout");
        final UUID id = awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED).getId();
        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, id, null);
        awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_REQUESTED);
        awaitNoJob(id);
        waitedSinceAnHourAgo(id);

        waitSweeper.sweep();

        final EnforcementResultNotificationEntity failed = rowFor(triggerNotificationId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(ResultNotificationStatus.EMAIL_FAILED);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.OUTCOME_UNKNOWN);
        assertThat(failed.getLastError()).isEqualTo(ResultNotificationParker.EMAIL_OUTCOME_UNKNOWN);
        assertParkedJob(id, ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL);

        // Notify did send it after all: a late notification-sent still marks it SENT
        replyListener.handle("notification-sent", "{\"notificationId\":\"" + id + "\",\"sentTime\":\"2026-05-03T14:35:00Z\"}");
        assertThat(rowFor(triggerNotificationId).orElseThrow().getStatus()).isEqualTo(ResultNotificationStatus.SENT);
    }

    @Test
    void inbox_not_found_should_be_parked_at_once_as_rejected() {
        STUBS.stubFor(get(urlPathEqualTo(ENFORCEMENT_AREA_PATH))
                .withQueryParam("accountDivisionCode", equalTo("123"))
                .willReturn(aResponse().withStatus(404)));
        final UUID triggerNotificationId = notifyShare(FIXTURE, "result-notif-inbox-not-found");

        final EnforcementResultNotificationEntity failed = awaitStatus(triggerNotificationId, ResultNotificationStatus.INBOX_NOT_FOUND);
        assertThat(failed.getFailureKind()).isEqualTo(FailureKind.REJECTED);
        assertThat(failed.getLastError()).isEqualTo("INBOX_NOT_FOUND");
        awaitParkedJob(failed.getId(), ResultNotificationTasks.MATCH_RESULT_NOTIFICATION);
    }

    /** contracts/parked-job.md: support restarts the row's parked job; the email is then sent exactly once. */
    private void restartAndSend(final UUID triggerNotificationId, final UUID id) {
        final int emailsBefore = emailsTo(id);
        assertThat(jdbc.update(RESTART_PARKED_JOB, id.toString())).isEqualTo(1);

        awaitStatus(triggerNotificationId, ResultNotificationStatus.DOC_REQUESTED);
        publishDocGeneratorEvent(CPPNAME_DOCUMENT_AVAILABLE, id, null);
        awaitStatus(triggerNotificationId, ResultNotificationStatus.EMAIL_REQUESTED);
        replyListener.handle("notification-sent", "{\"notificationId\":\"" + id + "\",\"sentTime\":\"2026-05-03T14:35:00Z\"}");

        final EnforcementResultNotificationEntity sent = awaitStatus(triggerNotificationId, ResultNotificationStatus.SENT);
        assertThat(sent.getFailureKind()).isNull();
        assertThat(emailsTo(id)).isEqualTo(emailsBefore + 1);
        assertThat(parkedJobs(id)).isZero();
        // job data holds the row id only (FR-025)
        assertThat(jdbc.queryForList("SELECT job_data FROM jobs WHERE job_data::jsonb ->> 'resultNotificationId' = ?", String.class,
                id.toString())).allMatch(data -> data.replaceAll("\\s", "").equals("{\"resultNotificationId\":\"" + id + "\"}"));
    }

    /** The row's step jobs have finished (cp-task-manager removes a completed job), as after a real 30-minute wait. */
    private void awaitNoJob(final UUID id) {
        await().atMost(PROCESSING_TIMEOUT).until(() -> jdbc.queryForObject("SELECT count(*) FROM jobs WHERE"
                + " job_data::jsonb ->> 'resultNotificationId' = ? AND assigned_task_name IN (?, ?)", Integer.class, id.toString(),
                ResultNotificationTasks.MATCH_RESULT_NOTIFICATION, ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL) == 0);
    }

    private void waitedSinceAnHourAgo(final UUID id) {
        jdbc.update("UPDATE enforcement_result_notification SET waiting_since = now() - interval '1 hour' WHERE id = ?", id);
    }

    private void assertParkedJob(final UUID id, final String task) {
        assertThat(jdbc.queryForList("SELECT assigned_task_name FROM jobs WHERE job_data::jsonb ->> 'resultNotificationId' = ?"
                + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'", String.class, id.toString())).containsExactly(task);
    }

    private void awaitParkedJob(final UUID id, final String task) {
        await().atMost(PROCESSING_TIMEOUT).until(() -> parkedJobs(id) == 1);
        assertParkedJob(id, task);
    }

    private int parkedJobs(final UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM jobs WHERE job_data::jsonb ->> 'resultNotificationId' = ?"
                + " AND assigned_task_start_time = '2050-01-01T00:00:00Z'", Integer.class, id.toString());
    }

    private int emailsTo(final UUID id) {
        return (int) org.mockito.Mockito.mockingDetails(emailSenderClient).getInvocations().stream()
                .filter(invocation -> "sendMessage".equals(invocation.getMethod().getName()))
                .map(invocation -> (ServiceBusMessage) invocation.getArgument(0))
                .filter(message -> id.toString().equals(message.getCorrelationId())).count();
    }

    private void publishDocGeneratorEvent(final String cppname, final UUID sourceCorrelationId, final String reason) {
        final StringBuilder body = new StringBuilder("{\"sourceCorrelationId\":\"").append(sourceCorrelationId)
                .append("\",\"originatingSource\":\"").append(ORIGINATING_SOURCE).append('"');
        if (reason != null) {
            body.append(",\"reason\":\"").append(reason).append('"');
        }
        body.append('}');
        jmsTemplate.send(publicEventTopic, session -> {
            final TextMessage message = session.createTextMessage(body.toString());
            message.setStringProperty("CPPNAME", cppname);
            return message;
        });
    }

    private EnforcementResultNotificationEntity awaitStatus(final UUID triggerNotificationId, final ResultNotificationStatus status) {
        await().atMost(PROCESSING_TIMEOUT).until(() -> rowFor(triggerNotificationId).filter(row -> row.getStatus() == status).isPresent());
        return rowFor(triggerNotificationId).orElseThrow();
    }

    // FR-020: polled independently of awaitStatus - the two state machines never gate on each other
    private EnforcementResultNotificationEntity awaitCaseMaterialStatus(final UUID triggerNotificationId,
                                                                        final CaseMaterialStatus caseMaterialStatus) {
        await().atMost(PROCESSING_TIMEOUT)
                .until(() -> rowFor(triggerNotificationId).filter(row -> row.getCaseMaterialStatus() == caseMaterialStatus).isPresent());
        return rowFor(triggerNotificationId).orElseThrow();
    }

    private java.util.Optional<EnforcementResultNotificationEntity> rowFor(final UUID triggerNotificationId) {
        return resultNotificationRepository.findByTriggerNotificationIdAndRelatedReferenceNumber(triggerNotificationId,
                RELATED_REFERENCE_NUMBER);
    }
}
