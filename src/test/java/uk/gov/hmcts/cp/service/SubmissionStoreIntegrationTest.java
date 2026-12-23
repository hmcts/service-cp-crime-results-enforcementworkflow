package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.integration.IntegrationTestBase;
import uk.gov.hmcts.cp.mapper.MappingFailureReason;
import uk.gov.hmcts.cp.repository.GobSentOffenceRepository;
import uk.gov.hmcts.cp.repository.HearingResultSubmissionRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;

@ExtendWith(OutputCaptureExtension.class)
class SubmissionStoreIntegrationTest extends IntegrationTestBase {

    private static final Instant SHARED = Instant.parse("2026-05-03T14:30:00Z");
    private static final LocalDate HEARING_DAY = LocalDate.parse("2026-05-03");

    @Autowired
    private SubmissionStore store;

    @Autowired
    private HearingResultSubmissionRepository repository;

    @Autowired
    private GobSentOffenceRepository sentOffenceRepository;

    @Autowired
    private StaleSubmissionSweeper sweeper;

    @AfterEach
    void cleanUp() {
        sentOffenceRepository.deleteAll();
        repository.deleteAll();
    }

    // feature 002 FR-018: the submission and the items it sends are recorded together
    @Test
    void record_sending_should_record_the_sent_items_with_the_submission() {
        final Ids ids = new Ids();
        final UUID offence = UUID.randomUUID();
        final UUID defendantLevelResult = UUID.randomUUID();

        final UUID id = recorded(store.recordSending(ids.key(), "{}",
                List.of(SentItem.offence(offence), SentItem.judicialResult(defendantLevelResult))));

        assertThat(sentOffenceRepository.findAll()).hasSize(2).allSatisfy(row -> {
            assertThat(row.getSubmissionId()).isEqualTo(id);
            assertThat(row.getCaseId()).isEqualTo(ids.prosecutionCase);
        });
    }

    // a concurrent share already sent one of the offences: nothing of this share is recorded (no SENDING row)
    @Test
    void offence_already_sent_by_another_share_should_record_nothing() {
        final Ids ids = new Ids();
        final UUID offence = UUID.randomUUID();
        recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(offence))));

        final SendingRecord second = store.recordSending(ids.laterShare(), "{}", List.of(SentItem.offence(UUID.randomUUID()),
                SentItem.offence(offence)));

        assertThat(second).isInstanceOf(SendingRecord.ItemsAlreadySent.class);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(sentOffenceRepository.count()).isEqualTo(1);
    }

    // R20: a result not attached to an offence is kept from a second sending by its judicialResultId
    @Test
    void non_offence_result_already_sent_by_another_share_should_record_nothing() {
        final Ids ids = new Ids();
        final UUID defendantLevelResult = UUID.randomUUID();
        recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.judicialResult(defendantLevelResult))));

        final SendingRecord second = store.recordSending(ids.laterShare(), "{}", List.of(SentItem.judicialResult(defendantLevelResult)));

        assertThat(second).isInstanceOf(SendingRecord.ItemsAlreadySent.class);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(sentOffenceRepository.count()).isEqualTo(1);
    }

    @Test
    void a_later_share_of_the_same_hearing_should_get_its_own_submission() {
        final Ids ids = new Ids();
        recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))));

        assertThat(store.recordSending(ids.laterShare(), "{}", List.of(SentItem.offence(UUID.randomUUID()))))
                .isInstanceOf(SendingRecord.Recorded.class);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void record_skipped_nothing_new_should_insert_the_row_once() {
        final Ids ids = new Ids();

        assertThat(store.recordSkippedNothingNew(ids.key(), "nothing new to send to GOB: offences already sent 2")).isPresent();
        assertThat(store.recordSkippedNothingNew(ids.key(), "nothing new to send to GOB: offences already sent 2")).isEmpty();

        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SKIPPED_NOTHING_NEW);
            assertThat(row.getRequestPayload()).isNull();
        });
    }

    @Test
    void find_succeeded_should_return_accepted_submissions_most_recent_first() {
        final Ids ids = new Ids();
        final UUID first = recorded(store.recordSending(ids.key(), "{\"n\":1}", List.of()));
        store.recordSucceeded(first, "{\"nowsDataItems\":{}}", 200);
        final UUID failed = recorded(store.recordSending(new Ids().key(), "{}", List.of()));
        store.recordFailed(failed, 502, "x", FailureKind.OUTCOME_UNKNOWN);
        final UUID second = recorded(store.recordSending(ids.laterShare(), "{\"n\":2}", List.of()));
        store.recordSucceeded(second, "{\"nowsDataItems\":{}}", 200);

        assertThat(store.findSucceeded(ids.prosecutionCase, ids.defendant)).extracting(SucceededSubmission::id)
                .containsExactly(second, first);
    }

    @Test
    void find_existing_should_return_the_row_recorded_as_sending() {
        final Ids ids = new Ids();
        assertThat(store.findExisting(ids.correlation, ids.prosecutionCase, ids.defendant)).isEmpty();

        store.recordSending(ids.key(), "{}", List.of());

        assertThat(store.findExisting(ids.correlation, ids.prosecutionCase, ids.defendant))
                .hasValueSatisfying(existing -> assertThat(existing.status()).isEqualTo(SubmissionStatus.SENDING));
    }

    @Test
    void duplicate_record_sending_should_return_empty_instead_of_throwing() {
        final Ids ids = new Ids();
        final SendingRecord first = store.recordSending(ids.key(), "{}", List.of());

        final SendingRecord second = store.recordSending(ids.key(), "{}", List.of());

        assertThat(first).isInstanceOf(SendingRecord.Recorded.class);
        assertThat(second).isInstanceOf(SendingRecord.AlreadyRecorded.class);
        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void record_failed_should_set_status_http_status_and_detail() {
        final Ids ids = new Ids();
        final UUID id = recorded(store.recordSending(ids.key(), "{}", List.of()));

        store.recordFailed(id, 502, "{\"error\":\"LIBRA_CALL_FAILED\"}", FailureKind.OUTCOME_UNKNOWN);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
        assertThat(row.getHttpStatus()).isEqualTo(502);
        assertThat(row.getErrorDetail()).contains("LIBRA_CALL_FAILED");
    }

    @Test
    void record_succeeded_should_store_a_json_reply_as_it_is() {
        final UUID id = sendingRow();

        store.recordSucceeded(id, "{\"caseUrn\":\"E012345678\",\"nowsDataItems\":{}}", 200);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED);
        assertThat(row.getResponsePayload()).contains("\"caseUrn\"", "\"nowsDataItems\"");
    }

    // R24: a 2xx is a success even when the reply isn't JSON; response_payload is jsonb, so the raw text is kept as a JSON string
    @Test
    void record_succeeded_should_keep_a_reply_that_is_not_json_as_a_json_string() {
        final UUID id = sendingRow();

        store.recordSucceeded(id, "not json", 200);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED);
        assertThat(row.getHttpStatus()).isEqualTo(200);
        assertThat(row.getResponsePayload()).isEqualTo("\"not json\"");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void record_succeeded_without_a_reply_body_should_store_no_payload(final String body) {
        final UUID id = sendingRow();

        store.recordSucceeded(id, body, 200);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED);
        assertThat(row.getResponsePayload()).isNull();
    }

    @Test
    void record_mapping_failed_should_insert_row_without_request_payload() {
        final Ids ids = new Ids();

        store.recordMappingFailed(ids.key(),
                MappingFailureReason.PROSECUTOR_DEFENDANT_ID_MISSING, "defendant prosecutionAuthorityReference blank");

        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.MAPPING_FAILED);
            assertThat(row.getRequestPayload()).isNull();
            assertThat(row.getErrorDetail()).startsWith("PROSECUTOR_DEFENDANT_ID_MISSING");
        });
    }

    @Test
    void record_mapping_failed_should_not_store_an_invalid_case_urn() {
        final Ids ids = new Ids();

        store.recordMappingFailed(ids.key("E".repeat(40)),
                MappingFailureReason.CASE_URN_INVALID, "caseUrn blank or longer than 36");

        assertThat(repository.findAll()).singleElement().satisfies(row -> assertThat(row.getCaseUrn()).isEmpty());
    }

    // boundary: a caseUrn of exactly 36 characters is kept as it is; a missing one is stored empty (the column is NOT NULL)
    @Test
    void case_urn_of_exactly_36_should_be_kept_and_a_missing_one_stored_empty() {
        final Ids longest = new Ids();
        final Ids missing = new Ids();

        store.recordSkippedNoResultCode(longest.key("E".repeat(36)), List.of());
        store.recordMappingFailed(missing.key(null), MappingFailureReason.CASE_URN_INVALID, "caseUrn blank or longer than 36");

        assertThat(store.findExisting(longest.correlation, longest.prosecutionCase, longest.defendant)).isPresent();
        assertThat(repository.findByCorrelationId(longest.correlation)).singleElement()
                .satisfies(row -> assertThat(row.getCaseUrn()).isEqualTo("E".repeat(36)));
        assertThat(repository.findByCorrelationId(missing.correlation)).singleElement()
                .satisfies(row -> assertThat(row.getCaseUrn()).isEmpty());
    }

    // R19 end to end on the database: the sweeper fails only SENDING rows older than the threshold, never resends
    @Test
    void stale_sweep_should_fail_only_old_sending_rows() {
        final Ids stale = new Ids();
        final Ids fresh = new Ids();
        final Ids oldSucceeded = new Ids();
        insert(stale, SubmissionStatus.SENDING, Instant.now().minus(Duration.ofMinutes(10)));
        insert(fresh, SubmissionStatus.SENDING, Instant.now());
        insert(oldSucceeded, SubmissionStatus.SUCCEEDED, Instant.now().minus(Duration.ofMinutes(10)));

        sweeper.sweep();

        assertThat(repository.findByCorrelationId(stale.correlation)).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
            assertThat(row.getErrorDetail()).isEqualTo(SubmissionStore.OUTCOME_UNKNOWN_INTERRUPTED);
            assertThat(row.getUpdatedAt()).isAfter(Instant.now().minus(Duration.ofMinutes(1)));
        });
        assertThat(repository.findByCorrelationId(fresh.correlation)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SENDING));
        assertThat(repository.findByCorrelationId(oldSucceeded.correlation)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED));
    }

    // R12: a failure with an unknown outcome keeps what was sent, so support can see it; nothing is resent
    @Test
    void record_failed_should_keep_the_request_payload_and_items_sent() {
        final Ids ids = new Ids();
        final UUID offence = UUID.randomUUID();
        final UUID id = recorded(store.recordSending(ids.key(), "{\"caseUrn\":\"E012345678\"}", List.of(SentItem.offence(offence))));

        store.recordFailed(id, null, "TIMEOUT – outcome at GOB unknown", FailureKind.OUTCOME_UNKNOWN);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
        assertThat(row.getHttpStatus()).isNull();
        assertThat(row.getRequestPayload()).contains("E012345678");
        // the offence stays recorded as sent: its outcome at GOB is unknown, so it is never sent again by a later share
        assertThat(sentOffenceRepository.findAll()).singleElement().satisfies(sent -> assertThat(sent.getOffenceId()).isEqualTo(offence));
    }

    // ---- Feature 008 (CIMD-4635, research R3; tasks T023): a share that was not delivered is really resent ----

    @Test
    void not_delivered_should_release_the_offences_in_the_same_change() {
        final Ids ids = new Ids();
        final UUID id = recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))));

        store.markNotDelivered(id, 503, "error=LIBRA_NOT_DELIVERED; libraStatus=503; errorCode=");

        assertThat(repository.findById(id)).get().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.NOT_DELIVERED);
            assertThat(row.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
            assertThat(row.getHttpStatus()).isEqualTo(503);
        });
        assertThat(sentOffenceRepository.findAll()).isEmpty();
    }

    @Test
    void the_next_attempt_should_reuse_the_not_delivered_row_and_record_its_offences_again() {
        final Ids ids = new Ids();
        final UUID offence = UUID.randomUUID();
        final UUID id = recorded(store.recordSending(ids.key(), "{\"attempt\":1}", List.of(SentItem.offence(offence))));
        store.markNotDelivered(id, 503, "x");

        final UUID again = recorded(store.recordSending(ids.key(), "{\"attempt\":2}", List.of(SentItem.offence(offence))));

        assertThat(again).isEqualTo(id);
        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SENDING);
            assertThat(row.getAttemptCount()).isEqualTo(2);
            assertThat(row.getRequestPayload()).contains("\"attempt\": 2");
            assertThat(row.getFailureKind()).isNull();
            assertThat(row.getHttpStatus()).isNull();
            assertThat(row.getErrorDetail()).isNull();
        });
        assertThat(sentOffenceRepository.findAll()).singleElement().satisfies(sent -> {
            assertThat(sent.getOffenceId()).isEqualTo(offence);
            assertThat(sent.getSubmissionId()).isEqualTo(id);
        });
    }

    @Test
    void a_succeeded_or_failed_row_should_never_be_reused() {
        final Ids succeeded = new Ids();
        final Ids failed = new Ids();
        insert(succeeded, SubmissionStatus.SUCCEEDED, Instant.now());
        insert(failed, SubmissionStatus.FAILED, Instant.now());

        assertThat(store.recordSending(succeeded.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))))
                .isInstanceOf(SendingRecord.AlreadyRecorded.class);
        assertThat(store.recordSending(failed.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))))
                .isInstanceOf(SendingRecord.AlreadyRecorded.class);
        assertThat(repository.count()).isEqualTo(2);
    }

    // another share sent one of the offences meanwhile: the row stays NOT_DELIVERED and nothing is recorded
    @Test
    void reuse_should_record_nothing_when_another_share_sent_an_offence_meanwhile() {
        final Ids ids = new Ids();
        final UUID offence = UUID.randomUUID();
        final UUID id = recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(offence))));
        store.markNotDelivered(id, 503, "x");
        recorded(store.recordSending(ids.laterShare(), "{}", List.of(SentItem.offence(offence))));

        assertThat(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(offence))))
                .isInstanceOf(SendingRecord.ItemsAlreadySent.class);
        assertThat(repository.findById(id)).get().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.NOT_DELIVERED);
            assertThat(row.getAttemptCount()).isEqualTo(1);
        });
    }

    // FR-003 / FR-006: reference data unavailable before the call: NOT_DELIVERED, no payload, nothing recorded as sent
    @Test
    void record_not_delivered_should_keep_one_row_and_a_later_outcome_should_take_it_over() {
        final Ids ids = new Ids();
        store.recordNotDelivered(ids.key(), "reference data unavailable (ResourceAccessException)");
        store.recordNotDelivered(ids.key(), "reference data unavailable (ResourceAccessException)");

        // each attempt that was not delivered counts on the same row
        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.NOT_DELIVERED);
            assertThat(row.getFailureKind()).isEqualTo(FailureKind.NOT_DELIVERED);
            assertThat(row.getRequestPayload()).isNull();
            assertThat(row.getAttemptCount()).isEqualTo(2);
        });

        // the retry finds nothing new to send: the same row takes that outcome, and its id is returned
        assertThat(store.recordSkippedNothingNew(ids.key(), "nothing new")).isPresent();
        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SKIPPED_NOTHING_NEW);
            assertThat(row.getFailureKind()).isNull();
            assertThat(row.getAttemptCount()).isEqualTo(3);
        });
        assertThat(sentOffenceRepository.findAll()).isEmpty();
    }

    @Test
    void a_failed_send_should_record_its_failure_kind() {
        final Ids ids = new Ids();
        final UUID id = recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))));

        store.recordFailed(id, 422, "error=LIBRA_REJECTED; libraStatus=422; errorCode=E422", FailureKind.REJECTED);

        assertThat(repository.findById(id)).get().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
            assertThat(row.getFailureKind()).isEqualTo(FailureKind.REJECTED);
        });
        // rejected: the offences stay recorded (never resent automatically)
        assertThat(sentOffenceRepository.findAll()).hasSize(1);
    }

    // ---- Feature 008 (R4; tasks T037): a restart by support reopens failed submissions, never a succeeded one ----

    @Test
    void a_restart_should_reopen_a_failed_submission_and_release_its_offences() {
        final Ids ids = new Ids();
        final UUID id = recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))));
        store.recordFailed(id, null, "TIMEOUT – outcome at GOB unknown", FailureKind.OUTCOME_UNKNOWN);

        assertThat(store.reopenForRestart(ids.correlation)).isEqualTo(1);

        assertThat(repository.findById(id)).get().satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.NOT_DELIVERED));
        assertThat(sentOffenceRepository.findAll()).isEmpty();
        // the next attempt reuses the row, as for a share that was not delivered
        assertThat(recorded(store.recordSending(ids.key(), "{}", List.of(SentItem.offence(UUID.randomUUID()))))).isEqualTo(id);
    }

    @Test
    void a_restart_should_reopen_a_mapping_failure() {
        final Ids ids = new Ids();
        store.recordMappingFailed(ids.key(), MappingFailureReason.ADDRESS1_MISSING, "x");

        assertThat(store.reopenForRestart(ids.correlation)).isEqualTo(1);

        assertThat(repository.findAll()).singleElement().satisfies(row -> assertThat(row.getStatus()).isEqualTo(SubmissionStatus.NOT_DELIVERED));
    }

    @Test
    void a_restart_should_never_reopen_a_succeeded_submission_or_another_share() {
        final Ids succeeded = new Ids();
        final Ids other = new Ids();
        insert(succeeded, SubmissionStatus.SUCCEEDED, Instant.now());
        insert(other, SubmissionStatus.FAILED, Instant.now());

        assertThat(store.reopenForRestart(succeeded.correlation)).isZero();

        assertThat(repository.findAll()).extracting(HearingResultSubmissionEntity::getStatus)
                .containsExactlyInAnyOrder(SubmissionStatus.SUCCEEDED, SubmissionStatus.FAILED);
    }

    @Test
    void record_skipped_no_result_code_should_list_dropped_codes() {
        final Ids ids = new Ids();

        store.recordSkippedNoResultCode(ids.key(), List.of("PGPAY"));

        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(SubmissionStatus.SKIPPED_NO_RESULT_CODE);
            assertThat(row.getRequestPayload()).isNull();
            assertThat(row.getErrorDetail()).contains("PGPAY");
        });
    }

    // feature 002 FR-020: the new row's id records the reuse hand-over; a repeated delivery gets none, so it hands over nothing
    @Test
    void record_skipped_no_result_code_should_insert_the_row_once() {
        final Ids ids = new Ids();

        assertThat(store.recordSkippedNoResultCode(ids.key(), List.of("PGPAY"))).isPresent();
        assertThat(store.recordSkippedNoResultCode(ids.key(), List.of("PGPAY"))).isEmpty();

        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void find_stale_sending_should_return_only_old_sending_rows() {
        final Ids stale = new Ids();
        final Ids fresh = new Ids();
        final Ids oldFinal = new Ids();
        insert(stale, SubmissionStatus.SENDING, Instant.now().minus(Duration.ofMinutes(10)));
        insert(fresh, SubmissionStatus.SENDING, Instant.now());
        insert(oldFinal, SubmissionStatus.SUCCEEDED, Instant.now().minus(Duration.ofMinutes(10)));

        final List<UUID> ids = store.findStaleSending(Instant.now().minus(Duration.ofMinutes(5)));

        assertThat(ids).containsExactly(store.findExisting(stale.correlation, stale.prosecutionCase, stale.defendant).orElseThrow().id());
    }

    @Test
    void mark_interrupted_should_fail_a_sending_row_with_unknown_outcome() {
        final Ids ids = new Ids();
        insert(ids, SubmissionStatus.SENDING, Instant.now().minus(Duration.ofMinutes(10)));
        final UUID id = store.findExisting(ids.correlation, ids.prosecutionCase, ids.defendant).orElseThrow().id();

        store.markInterrupted(id);

        final HearingResultSubmissionEntity row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SubmissionStatus.FAILED);
        assertThat(row.getErrorDetail()).isEqualTo("INTERRUPTED – outcome at GOB unknown");
    }

    @Test
    void mark_interrupted_should_not_touch_a_final_row() {
        final Ids ids = new Ids();
        insert(ids, SubmissionStatus.SUCCEEDED, Instant.now().minus(Duration.ofMinutes(10)));
        final UUID id = store.findExisting(ids.correlation, ids.prosecutionCase, ids.defendant).orElseThrow().id();

        store.markInterrupted(id);

        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(SubmissionStatus.SUCCEEDED);
    }

    @Test
    void integrity_violation_other_than_the_unique_key_should_not_be_treated_as_duplicate(final CapturedOutput output) {
        final Ids ids = new Ids();
        final String payload = "{\"defendantDetails\":{\"forename\":\"Edward\",\"nationalInsuranceNumber\":\"QQ123456C\"}}";

        assertThatThrownBy(() -> store.recordSending(ids.keyWithoutSharedTime(), payload, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("Edward");
        // Postgres reports the whole failing row, request_payload included; it must not reach the logs (FR-017)
        assertThat(withoutTempDiagnostics(output.getAll())).doesNotContain("Edward", "QQ123456C");
    }

    private UUID sendingRow() {
        final Ids ids = new Ids();
        return recorded(store.recordSending(ids.key(), "{}", List.of()));
    }

    private void insert(final Ids ids, final SubmissionStatus status, final Instant updatedAt) {
        final HearingResultSubmissionEntity entity = new HearingResultSubmissionEntity();
        entity.setId(UUID.randomUUID());
        entity.setCorrelationId(ids.correlation);
        entity.setHearingId(ids.hearing);
        entity.setCaseId(ids.prosecutionCase);
        entity.setDefendantId(ids.defendant);
        entity.setCaseUrn("E012345678");
        entity.setSharedTime(SHARED);
        entity.setStatus(status);
        entity.setCreatedAt(updatedAt);
        entity.setUpdatedAt(updatedAt);
        repository.saveAndFlush(entity);
    }

    private static UUID recorded(final SendingRecord record) {
        assertThat(record).isInstanceOf(SendingRecord.Recorded.class);
        return ((SendingRecord.Recorded) record).submissionId();
    }

    private static final class Ids {
        private final UUID hearing = UUID.randomUUID();
        private final UUID correlation = UUID.randomUUID();
        private final UUID prosecutionCase = UUID.randomUUID();
        private final UUID defendant = UUID.randomUUID();

        private SubmissionKey key() {
            return key("E012345678");
        }

        private SubmissionKey key(final String caseUrn) {
            return new SubmissionKey(correlation, hearing, HEARING_DAY, prosecutionCase, defendant, caseUrn, SHARED);
        }

        private SubmissionKey keyWithoutSharedTime() {
            return new SubmissionKey(correlation, hearing, HEARING_DAY, prosecutionCase, defendant, "E012345678", null);
        }

        /** Another share (another hearing day) of the same hearing, case and defendant. */
        private SubmissionKey laterShare() {
            return new SubmissionKey(UUID.randomUUID(), hearing, HEARING_DAY.plusDays(7), prosecutionCase, defendant, "E012345678", SHARED);
        }
    }
}
