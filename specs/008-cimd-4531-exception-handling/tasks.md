---

description: "Tasks for feature 008: enforcement exception handling (CIMD-4531, with CIMD-4635)"
---

# Tasks: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Input**: Design documents from `specs/008-cimd-4531-exception-handling/`
**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

> **On hold (2026-12-17): moving hearing confirmed to the workflow is not part of 008.** By the developer's decision,
> the hearing-confirmed logic moves from the enforcement gateway to the workflow **as is, with no behaviour change**,
> in a separate feature first: [`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/).
> Feature 007 adds the gateway's `POST /confirmedHearing` forward, the workflow intake behind a flag, and removes the
> gateway listener and its parts. After 007 is merged in the workflow and the gateway, 008 is regenerated
> (`/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`) and delivered in its own PR. Until
> then, the hearing-confirmed parts of this folder (User Story 3, R8, data-model §4, the `/confirmedHearing` and
> intake contracts, FR-018/019/027 and their tasks) describe work that 007 takes over; only the exception handling of
> hearing confirmed (retries, parking, newer wins, Progression errors retried) stays in 008's scope.

**Tests**: MANDATORY (constitution VII). Within each story, write the tests first and see them fail before the
implementation. An integration test per failure kind per flow (SC-007), and one per new endpoint (CLAUDE.md).

**Organization**: grouped by user story (spec.md). Phases follow the plan's delivery phases: US1 and US2 together
close CIMD-4635.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task).
- **[Story]**: the user story the task serves (US1–US6).

## Path conventions

- **Workflow** (this repo): `src/main/java/uk/gov/hmcts/cp/…`, `src/test/java/uk/gov/hmcts/cp/…`,
  `src/main/resources/…`, `src/test/resources/…`.
- **Gateway**: `../service-cp-crime-results-enforcementgateway/…`
- **Contract repo**: `../api-cp-crime-results-enforcementgateway/…`
- **hearing-nows**: `../cpp-context-hearing-nows/…`
- No branch is created or switched; work happens on the branch the developer has checked out in each repo. Nothing is
  committed by these tasks.

---

## Phase 1: Setup

**Purpose**: the gates CLAUDE.md requires before code, and the shared contract change.

- [ ] T001 Export the implementation-plan HTML artifact for this feature with `skills/export-design-artifact/` to `docs/pipeline/artifacts/008-cimd-4531-exception-handling-plan.html` (summarise plan.md phases, decisions R1–R13 and the open points), and surface it for review. No code starts before it exists (CLAUDE.md hard rule).
- [ ] T002 In the contract repo, add the failure responses of [contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md) to `POST /hearingResulted` (422, 502, 503, 504 with `ErrorResponse`) and change `POST /confirmedHearing` responses to `200, 400, 422, 502, 503, 504`; set `info.version` 0.3.0 and fix the stale "v0.4.0" note in `../api-cp-crime-results-enforcementgateway/src/main/resources/openapi/openapi-spec.yml`.
- [ ] T003 Publish the contract draft and update the API dependency to it in `../service-cp-crime-results-enforcementgateway/build.gradle` and `build.gradle` (workflow), checking `./gradlew build` still passes in both.

---

## Phase 2: Foundational (blocks every story)

**Purpose**: failure kinds, parking and the replay removal, shared by every flow.

### Tests first

- [ ] T004 [P] Unit test `JobParking`: the park result is INPROGRESS, same task name, `shouldRetry=false`, start time 2050-01-01T00:00Z; one `ERROR` line `PARKED flow=… stage=… id=… job=… kind=… code=…` with no other content; counter `enforcement_jobs_parked_total{flow,kind}` incremented; `parkAfter(statusWrite, …)` still returns the park result, logs and counts when the status write throws, and logs the exception class name only (FR-012), in `src/test/java/uk/gov/hmcts/cp/service/JobParkingTest.java`.
- [ ] T005 [P] Integration test: a job parked by a test task keeps `retry_attempts_remaining = 1`, is not picked while its start time is 2050-01-01, and runs once after the restart SQL of [contracts/parked-job.md](contracts/parked-job.md), in `src/test/java/uk/gov/hmcts/cp/integration/JobParkingIntegrationTest.java`.
- [ ] T006 [P] Migration test: after `V1.015`, `enforcement_notification` has no `next_replay_at` or `replay_count` and the app starts with `ddl-auto: validate`, in `src/test/java/uk/gov/hmcts/cp/integration/NotificationReplayRemovalIntegrationTest.java`.

### Implementation

- [ ] T007 [P] Create enum `FailureKind` (`NOT_DELIVERED`, `REJECTED`, `OUTCOME_UNKNOWN`) in `src/main/java/uk/gov/hmcts/cp/entity/FailureKind.java`.
- [ ] T008 Create `JobParking` (park result, log line, Micrometer counter; ids and codes only; `parkAfter(statusWrite, …)` runs the status write and parks even if it fails, FR-012) in `src/main/java/uk/gov/hmcts/cp/service/JobParking.java`.
- [ ] T009 Add migration `src/main/resources/db/migration/V1.015__drop_notification_replay_columns.sql` (drop index `idx_en_replay_due`, columns `next_replay_at`, `replay_count`).
- [ ] T010 Remove the replay fields and logic: `EnforcementNotificationEntity` (`nextReplayAt`, `replayCount`), `NotificationProperties.replaySchedule` and its validation, `NotificationRetries.nextReplayAt`, the `nextReplayAt` parameter of `NotificationStore.markStoredFailure`, `EnforcementNotificationRepository.findByStatusAndNextReplayAtLessThanEqual`, and `cp.notification.replay-schedule` in `src/main/resources/application.yaml`; update `NotificationPropertiesTest`, `NotificationRetriesTest`, `NotificationStoreIntegrationTest`, `NotificationFlowIntegrationTest` accordingly (R7).
- [ ] T011 Add migration `src/main/resources/db/migration/V1.016__add_notification_failure_kind.sql` and field `failureKind` on `src/main/java/uk/gov/hmcts/cp/entity/EnforcementNotificationEntity.java`; `NotificationStore.markStoredFailure` stores it.

**Checkpoint**: parking works on its own (T005 green); no flow uses it yet.

---

## Phase 3: User Story 1 - A hearing result reaches GOB despite a short Libra outage (Priority: P1) 🎯 MVP, CIMD-4635 (plan delivery phase 1)

**Goal**: "not delivered" is retried and really resent; "rejected" and "outcome unknown" are parked at once.

**Independent Test**: quickstart §3: gateway 503 once then 200 → sent once, `attempt_count = 2`, GOB data published; 504 → parked at once; 422 → parked at once.

### Tests first (gateway)

- [ ] T012 [P] [US1] Unit tests for the failure mapping in `LibraClient.resultHearing`: `ConnectException`/`HttpConnectTimeoutException`/`UnknownHostException` → not delivered; `HttpTimeoutException` and other `ResourceAccessException` → outcome unknown; Libra 429/5xx → not delivered; other 4xx → rejected; invalid 2xx → invalid response, in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/LibraClientTest.java`.
- [ ] T013 [P] [US1] Unit tests for `GlobalExceptionHandler`: 503 `LIBRA_NOT_DELIVERED`, 422 `LIBRA_REJECTED`, 504 `LIBRA_OUTCOME_UNKNOWN`, 502 `LIBRA_INVALID_RESPONSE`, 400 `INVALID_PAYLOAD` unchanged, `details` kept, in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/controller/GlobalExceptionHandlerTest.java`.
- [ ] T014 [P] [US1] Gateway integration scenarios, one per status above, under `../service-cp-crime-results-enforcementgateway/src/test/resources/scenarios/hearing-resulted/` (APIM stubbed with WireMock), and update `HearingResultedApimUnreachableIntegrationTest` from 502 to 503.

### Tests first (workflow)

- [ ] T015 [P] [US1] Unit tests for `EnforcementGatewayClient`: gateway unreachable / 503 → `NOT_DELIVERED`; 400 / 422 → `REJECTED`; 504 / 502 / read timeout / 3xx / other → `OUTCOME_UNKNOWN`, in `src/test/java/uk/gov/hmcts/cp/client/EnforcementGatewayClientTest.java`.
- [ ] T016 [P] [US1] Store tests: `markNotDelivered` moves SENDING → NOT_DELIVERED and deletes the submission's `gob_sent_offence` rows in one transaction; `recordSending` on a NOT_DELIVERED row reuses it (SENDING, `attempt_count + 1`, offences inserted again); a SUCCEEDED row is never reused; the unique key still holds, in `src/test/java/uk/gov/hmcts/cp/service/SubmissionStoreIntegrationTest.java`.
- [ ] T017 [P] [US1] Processor and task tests: not delivered raises `GobNotDeliveredException` and Task 1 retries (10/60/300 s), then parks; rejected / outcome unknown record FAILED with the kind and park at once (no GOB_FAILED, job not completed), in `src/test/java/uk/gov/hmcts/cp/service/HearingResultedProcessorTest.java` and `ProcessNotificationTaskTest.java`.
- [ ] T018 [P] [US1] Scenario `63-not-delivered-then-sent`: gateway 503 once then 200 → one SUCCEEDED submission with `attempt_count = 2`, two gateway POSTs, notification PUBLISHED, in `src/test/resources/scenarios/63-not-delivered-then-sent/` (extend `ScenarioIntegrationTest` with a "first answers, then" gateway reply if needed).
- [ ] T019 [P] [US1] Scenario `64-outcome-unknown-parked`: gateway 504 → one POST, submission FAILED `OUTCOME_UNKNOWN`, notification STORED_FAILURE with `failure_kind = OUTCOME_UNKNOWN` (V1.016, T011), job parked, in `src/test/resources/scenarios/64-outcome-unknown-parked/` (allow `STORED_FAILURE` for this scenario's expectation in `ScenarioIntegrationTest`).
- [ ] T020 [P] [US1] Scenario `65-rejected-parked`: gateway 422 → one POST, FAILED `REJECTED` with Libra's error code only, parked, in `src/test/resources/scenarios/65-rejected-parked/`.
- [ ] T021 [P] [US1] Log test: none of the scenarios 63–65 writes payload text, personal data or Libra's `errorDescription` to logs, job data or error columns (FR-025), in `src/test/java/uk/gov/hmcts/cp/integration/FailureOutcomesIntegrationTest.java`.

### Implementation (gateway)

- [ ] T022 [US1] Add the failure kind to `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/LibraCallException.java` and set it in `LibraClient.resultHearing` by cause and status (research R2).
- [ ] T023 [US1] Map the kinds to 503/422/504/502 in `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/controller/GlobalExceptionHandler.java`; retire `LIBRA_CALL_FAILED`.

### Implementation (workflow)

- [ ] T024 [US1] Add `FailureKind` to `GatewayResult.Failure` and map statuses and exceptions in `src/main/java/uk/gov/hmcts/cp/client/EnforcementGatewayClient.java` ([contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md)).
- [ ] T025 [US1] Add migration `src/main/resources/db/migration/V1.017__add_submission_failure_kind_and_attempts.sql`, `NOT_DELIVERED` to `SubmissionStatus`, fields `failureKind`, `attemptCount` to `HearingResultSubmissionEntity`.
- [ ] T026 [US1] Implement `markNotDelivered` (release offences in the same transaction) and row reuse in `recordSending`/`onExisting` in `src/main/java/uk/gov/hmcts/cp/service/SubmissionStore.java`; add a delete-by-submission method to `src/main/java/uk/gov/hmcts/cp/repository/GobSentOffenceRepository.java`.
- [ ] T027 [US1] Create `src/main/java/uk/gov/hmcts/cp/service/GobNotDeliveredException.java`; in `HearingResultedProcessor.send` call `markNotDelivered` and throw it on `NOT_DELIVERED`, record FAILED with the kind otherwise.
- [ ] T028 [US1] In `src/main/java/uk/gov/hmcts/cp/service/ProcessNotificationTask.java` and `NotificationRetries.java`: retry `GobNotDeliveredException` like other retryable failures; park (via `JobParking.parkAfter`, `STORED_FAILURE`, `failed_stage=PROCESS`, kind) after the last retry, and at once when the processing ended with a FAILED submission (rejected / outcome unknown) instead of ending GOB_FAILED.

**Checkpoint**: CIMD-4635 acceptance scenarios 1, 4, 5, 6 pass (spec US1); scenario 2–3 need US2's restart.

---

## Phase 4: User Story 2 - Every failure that needs a person is visible and can be restarted (Priority: P1) (plan delivery phase 1)

**Goal**: the common end state for hearing resulted (Task 1, Task 2): parked, alerted, restartable, never resending what reached GOB.

**Independent Test**: park Task 1 and Task 2; each has a PARKED log line, a counter increment and a 2050 job; the restart SQL runs it again; a SUCCEEDED submission is never resent.

### Tests first

- [ ] T029 [P] [US2] Scenario `66-not-delivered-parked-then-restarted`: gateway 503 every time → parked after the last retry; then gateway 200 and the restart SQL → sent once, notification PUBLISHED, in `src/test/resources/scenarios/66-not-delivered-parked-then-restarted/` (add a "restart parked jobs" step to `ScenarioIntegrationTest`).
- [ ] T030 [P] [US2] Restart tests: restarting a `STORED_FAILURE` (PROCESS) notification reopens its FAILED and NOT_DELIVERED submissions, never a SUCCEEDED one, and skips offences another share sent meanwhile, in `src/test/java/uk/gov/hmcts/cp/service/ProcessNotificationTaskTest.java` and `SubmissionStoreIntegrationTest.java`.
- [ ] T031 [P] [US2] Task 2 tests: publish retries 5/10/20 s (`cp.notification.publish-retry-durations`), then parks with `failed_stage=PUBLISH`; a restart publishes once, in `src/test/java/uk/gov/hmcts/cp/service/PublishGobDataTaskTest.java`.
- [ ] T032 [P] [US2] Sweeper test: a SENDING row older than the threshold becomes FAILED `OUTCOME_UNKNOWN` code `INTERRUPTED`; in the same transaction the notification becomes STORED_FAILURE (`PROCESS`, `OUTCOME_UNKNOWN`) and its job, when its `worker_lock_time` is older than the threshold, is parked (2050-01-01, `worker_id`/`worker_lock_time` cleared, one attempt) with a `PARKED` line and counter; a job with a fresh lock is left alone (FR-005, R5), in `src/test/java/uk/gov/hmcts/cp/service/StaleSubmissionSweeperTest.java`.
- [ ] T033 [P] [US2] Scenario `68-stale-sending-parked`: a submission left SENDING with its job locked by a stopped worker → after the sweep, FAILED `OUTCOME_UNKNOWN` `INTERRUPTED`, notification STORED_FAILURE, job parked; the restart SQL then sends the share once, in `src/test/resources/scenarios/68-stale-sending-parked/` (add a "seed stale sending" step to `ScenarioIntegrationTest`).
- [ ] T034 [P] [US2] Scenario `69-publish-failed-parked-then-restarted`: publishing GOB data fails on every attempt (publisher stubbed to throw in the test configuration) → notification STORED_FAILURE `failed_stage=PUBLISH`, job parked after 5/10/20 s; the publisher recovers and the restart SQL publishes once; the submission is not resent, in `src/test/resources/scenarios/69-publish-failed-parked-then-restarted/`.
- [ ] T035 [P] [US2] Scenario `67-reshare-waits-for-parked-first-share`: first share parked → reshare retries `FIRST_SHARE_IN_PROGRESS` then parks; restarting the first share, then the reshare, sends each once, in `src/test/resources/scenarios/67-reshare-waits-for-parked-first-share/`.
- [ ] T036 [P] [US2] Metric test: `enforcement_jobs_parked_total` appears on `/actuator/prometheus` after a park, in `src/test/java/uk/gov/hmcts/cp/integration/ActuatorIntegrationTest.java`.

### Implementation

- [ ] T037 [US2] Implement the restart path (R4): on a `STORED_FAILURE` notification with `failed_stage=PROCESS`, reopen FAILED/NOT_DELIVERED submissions (release offences, same transaction) before processing, in `src/main/java/uk/gov/hmcts/cp/service/ProcessNotificationTask.java` and `SubmissionStore.java`.
- [ ] T038 [US2] Add `publishRetryDurations` (default `5s,10s,20s`, env `NOTIFICATION_PUBLISH_RETRY_DURATIONS`) to `src/main/java/uk/gov/hmcts/cp/config/NotificationProperties.java` and `application.yaml`; use it for `PublishGobDataTask`'s retry durations; park via `JobParking` in `src/main/java/uk/gov/hmcts/cp/service/PublishGobDataTask.java`.
- [ ] T039 [US2] In `src/main/java/uk/gov/hmcts/cp/service/StaleSubmissionSweeper.java`: set kind `OUTCOME_UNKNOWN` and code `INTERRUPTED`, mark the notification STORED_FAILURE (`PROCESS`), and park its `PROCESS_NOTIFICATION` job when its lock is older than the threshold (data-model §3, R5), logging and counting through `JobParking`; add the job update query to a small repository next to `StaleSubmissionSweeper`.
- [ ] T040 [US2] Use `JobParking.parkAfter` for every park in `src/main/java/uk/gov/hmcts/cp/service/NotificationRetries.java` and `PublishGobDataTask.java`, so the job is parked even when saving the status fails (FR-012); add a store-failure case to `NotificationRetriesTest`.

**Checkpoint**: US1 + US2 complete → CIMD-4635 closed; deployable on its own (quickstart §4 steps 1–3).

---

## Phase 5: User Story 4 - A failed team email can be restarted (Priority: P2) (plan delivery phase 2)

**Goal**: spec 005's team email ends parked, never only logged, and never waits for ever.

**Independent Test**: make a team email step fail on every retry → failed state + code, job parked; restart runs only that step; no duplicate email.

### Tests first

- [ ] T041 [P] [US4] `ResultNotificationRetries` test: after the last retry the failure callback runs and the job is parked (not completed); when the callback's status write throws, the job is still parked (FR-012), in `src/test/java/uk/gov/hmcts/cp/service/ResultNotificationRetriesTest.java`.
- [ ] T042 [P] [US4] Task tests: resolve exhaustion parks with `RESOLVE_FAILED`; `INBOX_NOT_FOUND` parks at once as `REJECTED`; a restarted MATCH/DISPATCH/UPLOAD task does not repeat a completed step, in `ResolveResultNotificationTaskTest.java`, `MatchResultNotificationTaskTest.java`, `DispatchResultNotificationEmailTaskTest.java`, `UploadCaseMaterialTaskTest.java` under `src/test/java/uk/gov/hmcts/cp/service/`.
- [ ] T043 [P] [US4] Wait sweeper test: DOC_REQUESTED longer than the limit → DOC_FAILED `DOC_TIMEOUT` + a parked MATCH job; EMAIL_REQUESTED longer than the limit → EMAIL_FAILED `OUTCOME_UNKNOWN`/`EMAIL_OUTCOME_UNKNOWN` + a parked DISPATCH job; younger rows untouched, in `src/test/java/uk/gov/hmcts/cp/service/ResultNotificationWaitSweeperTest.java`.
- [ ] T044 [P] [US4] Integration tests: document service 503 on every retry → DOC_FAILED `NOT_DELIVERED`, parked, and a restart completes it with one email; document timeout, email outcome unknown, inbox not found → each parked with its code, and a restart completes the document timeout case with one email; no personal data or payload text in logs, job data or error columns (constitution IV, FR-025), in `src/test/java/uk/gov/hmcts/cp/integration/ResultNotificationFlowIntegrationTest.java`.

### Implementation

- [ ] T045 [US4] Add migration `src/main/resources/db/migration/V1.018__add_result_notification_failure_kind.sql` and fields `failureKind`, `lastError`, `waitingSince` to `src/main/java/uk/gov/hmcts/cp/entity/EnforcementResultNotificationEntity.java`; set `waitingSince` on entering DOC_REQUESTED / EMAIL_REQUESTED in `ResultNotificationStore.java`.
- [ ] T046 [US4] Park instead of complete in `src/main/java/uk/gov/hmcts/cp/service/ResultNotificationRetries.java` (via `JobParking.parkAfter`, flow `RESULT_NOTIFICATION`).
- [ ] T047 [US4] Park on exhaustion in `ResolveResultNotificationTask.java`; park `INBOX_NOT_FOUND` at once (`REJECTED`) in `MatchResultNotificationTask.java`; make MATCH, DISPATCH and UPLOAD tasks skip work already recorded as done on a restart (files in `src/main/java/uk/gov/hmcts/cp/service/`).
- [ ] T048 [US4] Add `docWaitLimit`, `emailWaitLimit` (default PT30M) to `src/main/java/uk/gov/hmcts/cp/config/ResultNotificationProperties.java` and `application.yaml`; create `src/main/java/uk/gov/hmcts/cp/service/ResultNotificationWaitSweeper.java` (`@Scheduled`, like `StaleSubmissionSweeper`).

**Checkpoint**: US4 complete; CIMD-4548/4543 FR-017 gap closed.

---

## Phase 6: User Story 3 - Hearing confirmations reach Libra reliably (Priority: P2) (plan delivery phase 3)

**Goal**: hearing confirmed runs in the workflow (Q1): saved before ack, retried, parked, newer wins; the gateway only forwards.

**Independent Test**: confirm a hearing with Libra unreachable then reachable → one confirmation at Libra; an older event after a newer one is dropped.

### Tests first (gateway)

- [ ] T049 [P] [US3] Unit tests for `LibraClient.confirmHearing` (throws `LibraCallException` with the kind instead of returning false) and `ConfirmedHearingController` (forwards the body unchanged; 200 on success), in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/LibraClientTest.java` and `.../controller/ConfirmedHearingControllerTest.java`.
- [ ] T050 [P] [US3] Integration test for the new endpoint `POST /confirmedHearing`: 200 forward, and 400/422/502/503/504 per [contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md), in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/integration/ConfirmedHearingGatewayIntegrationTest.java` (CLAUDE.md: an IT per new endpoint).

### Tests first (workflow)

- [ ] T051 [P] [US3] `ProgressionClient` case query tests: 200 → case URN and OU code; 404 → empty; 5xx/timeout → `ProgressionUnavailableException`, in `src/test/java/uk/gov/hmcts/cp/client/ProgressionClientTest.java`.
- [ ] T052 [P] [US3] `HearingConfirmedIntake` tests: one row per case; save fails → exception (no ack); older/equal event dropped; newer event replaces data and restarts a pending or parked job, creates a job for a completed row, leaves a SENDING row's job alone; flag off → ignored, in `src/test/java/uk/gov/hmcts/cp/messaging/HearingConfirmedIntakeTest.java`.
- [ ] T053 [P] [US3] `ConfirmHearingTask` tests: not enforcement / Progression 404 → NOT_ENFORCEMENT, completed; Progression unavailable → retried then parked; SENDING → SENT; not delivered → retry 5/10/20 s then parked; rejected / outcome unknown → parked at once; status write fails → still parked (FR-012); version clash after send → runs again now, in `src/test/java/uk/gov/hmcts/cp/service/ConfirmHearingTaskTest.java`.
- [ ] T054 [P] [US3] `EnforcementGatewayClient.confirmHearing` tests (same status and exception mapping as T015) in `src/test/java/uk/gov/hmcts/cp/client/EnforcementGatewayClientTest.java`, and `HearingConfirmedProperties` defaults and validation (`5s,10s,20s`, PT5M; empty durations rejected) in `src/test/java/uk/gov/hmcts/cp/config/HearingConfirmedPropertiesTest.java`.
- [ ] T055 [P] [US3] `HearingConfirmationSweeper` test: SENDING older than the threshold → PARKED `OUTCOME_UNKNOWN` `INTERRUPTED`, and its `CONFIRM_HEARING` job parked (lock older than the threshold cleared, as in R5) with a `PARKED` line; a fresh lock is left alone, in `src/test/java/uk/gov/hmcts/cp/service/HearingConfirmationSweeperTest.java`.
- [ ] T056 [P] [US3] Integration test with embedded Artemis and WireMock (Progression, reference data, gateway): sent; Progression unavailable then sent; not enforcement; gateway 503 until parked, then restarted and sent once; gateway 422 → parked at once; gateway 504 → parked at once, not resent; newer replaces a parked one; older dropped; database failure → message redelivered; no personal data in logs, job data or error columns, in `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedIntegrationTest.java`.

### Implementation (gateway)

- [ ] T057 [US3] Make `LibraClient.confirmHearing` throw `LibraCallException` with the failure kind (same rules as T022) in `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/LibraClient.java`; keep the existing listener working with it (it catches and logs, as today) until cut-over.
- [ ] T058 [US3] Create `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/controller/ConfirmedHearingController.java` implementing the generated `postConfirmedHearing` (forward only; errors via `GlobalExceptionHandler`).

### Implementation (workflow)

- [ ] T059 [US3] Add migration `src/main/resources/db/migration/V1.019__create_hearing_confirmation.sql` (data-model §4, `UNIQUE (case_id, hearing_id)`, index `(status, updated_at)`); create `src/main/java/uk/gov/hmcts/cp/entity/HearingConfirmationEntity.java` (with `@Version`), `HearingConfirmationStatus.java`, and `src/main/java/uk/gov/hmcts/cp/repository/HearingConfirmationRepository.java`.
- [ ] T060 [US3] Add the case query (`GET /progression-query-api/query/api/rest/progression/prosecutioncases/{caseId}`, Accept `application/vnd.progression.query.case+json`, CJSCPPUID; 404 → empty, else `ProgressionUnavailableException`) to `src/main/java/uk/gov/hmcts/cp/client/ProgressionClient.java`, with its base URL and 5 s/10 s timeouts in `ClientProperties.java`, `RestClientConfig.java` and `application.yaml`.
- [ ] T061 [US3] Add `confirmHearing(ConfirmedHearing)` to `src/main/java/uk/gov/hmcts/cp/client/EnforcementGatewayClient.java`, returning a `GatewayResult` with the failure kind (same mapping as T024).
- [ ] T062 [US3] Create `src/main/java/uk/gov/hmcts/cp/config/HearingConfirmedProperties.java` (no intake flag: FR-028 replaces it; `retry-durations` 5s,10s,20s, `stale-sending-threshold` PT5M) and its `application.yaml` entries.
- [ ] T063 [US3] Create `src/main/java/uk/gov/hmcts/cp/messaging/HearingConfirmedIntake.java` (event fields per [contracts/hearing-confirmed-intake.md](contracts/hearing-confirmed-intake.md); save rows and `CONFIRM_HEARING` jobs in one transaction; newer wins per data-model §4).
- [ ] T064 [US3] Widen `cp.messaging.selector` in `application.yaml` with the two listing events and dispatch them from `src/main/java/uk/gov/hmcts/cp/messaging/PublicEventLoggingListener.java` to the intake (rethrow on failure so the message is redelivered).
- [ ] T065 [US3] Create `src/main/java/uk/gov/hmcts/cp/service/ConfirmHearingTask.java` (task name `CONFIRM_HEARING` in `NotificationTasks.java` or a new `HearingConfirmationTasks.java`): Progression lookup → `EnforcementCaseSelector` rule → `CourtHearingLocationResolver` → SENDING → gateway → SENT/park (via `JobParking.parkAfter`); version-checked outcome update.
- [ ] T066 [US3] Create `src/main/java/uk/gov/hmcts/cp/service/HearingConfirmationSweeper.java` (`@Scheduled`; stale SENDING → PARKED and its job parked through the same job update as T039, R5).

**Checkpoint**: US3 complete with the intake flag off by default; cut-over per quickstart §5 is an operations step.

---

## Phase 7: User Story 5 - Held NOWs show that GOB data will not come (Priority: P3) (plan delivery phase 5)

**Goal**: a parked Task 1 or Task 2 tells hearing-nows, which marks the share's held NOWs FAILED (Q7, flagged).

**Independent Test**: park Task 1 of a share with the flag on → one failure event, valid against the schema copy; hearing-nows IT marks WAITING_FOR_GOB requests FAILED; a later data-ready event completes them.

### Tests first

- [ ] T067 [P] [US5] Copy the draft schema [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json) verbatim to `src/test/resources/contracts/hearingnows/public.enforcementworkflow.enforcement-nows-data-failed.json` ("keep in sync; do not edit independently"). Re-sync it if T070 changes the schema in hearing-nows.
- [ ] T068 [P] [US5] Publisher test: on park of PROCESS or PUBLISH with `NOWS_DATA_FAILED_EVENT_ENABLED=true`, one `public.enforcementworkflow.enforcement-nows-data-failed` message, `CPPNAME` set, payload valid against `src/test/resources/contracts/hearingnows/public.enforcementworkflow.enforcement-nows-data-failed.json`; flag off → none; the payload and the log line carry request ids and the reason code only, no personal data (constitution IV), in `src/test/java/uk/gov/hmcts/cp/messaging/GobDataEventPublisherTest.java`.
- [ ] T069 [P] [US5] hearing-nows IT: failure event → matching WAITING_FOR_GOB requests FAILED; later data-ready event for the same request ids → completed, in `../cpp-context-hearing-nows/hearingnows-integration-test/src/test/java/uk/gov/moj/cpp/hearing/nows/it/EnforcementNowsIT.java`.

### Implementation

- [ ] T070 [US5] In hearing-nows: add the schema `../cpp-context-hearing-nows/hearingnows-event-processor/src/yaml/json/schema/public.enforcementworkflow.enforcement-nows-data-failed.json` (from [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json)), the subscription in `subscriptions-descriptor.yaml`, a handler that marks WAITING_FOR_GOB requests FAILED, and accept FAILED-by-event requests in `EnforcementNowsDataService.java` (that repo's conventions, CODEOWNERS review).
- [ ] T071 [US5] Add `publishNowsDataFailed` to `src/main/java/uk/gov/hmcts/cp/messaging/GobDataEventPublisher.java` (flag `cp.notification.nows-data-failed-event-enabled`, event name in `application.yaml`) and call it from the park paths of Task 1 and Task 2 (`NotificationRetries.java`).

**Checkpoint**: US5 complete; turn the flag on only after hearing-nows is deployed (quickstart §4 step 6).

---

## Phase 8: User Story 6 - A share is not lost when this service is down (Priority: P3) (separate Function App ticket)

**Goal**: this service's answers let the Function App retry the right failures (change in the Function App: separate ticket).

**Independent Test**: database unavailable → 503; repeated request id → 400; unknown caller → 403; conflicting ids → 409.

- [ ] T072 [P] [US6] Integration test pinning the answers of `POST /enforcement-notifications`: 503 on a database failure (`DataAccessException`), 400, 403, 409 as today, in `src/test/java/uk/gov/hmcts/cp/integration/EnforcementNotificationApiIntegrationTest.java`.
- [ ] T073 [US6] Raise the Function App ticket (retry 408, 429, 5xx and network errors; never 400/403/409), linked to CIMD-4531, and record its key in `specs/008-cimd-4531-exception-handling/research.md` R12 (ask the user before writing to Jira).

---

## Phase 9: Cut-over and polish (plan delivery phase 4, and before main)

- [ ] T074 After every environment runs the workflow intake (quickstart §5), remove the gateway listener and its parts: `HearingAllocationEventListener`, `HearingAllocationJmsConfig`, `EnforcementHearingConfirmationService`, `ProsecutionCaseClient`, the gateway `ReferenceDataClient`, `cp.messaging` settings and their tests/scenarios in `../service-cp-crime-results-enforcementgateway/`.
- [ ] T075 [P] Remove `NOTIFICATION_REPLAY_SCHEDULE` and add the new variables of quickstart §1 to the Helm values in `../cpp-aks-deploy/` (or the service's chart), per environment, with `ENFORCEMENT_ENABLED` unset outside STE (FR-028, T087); check that the gateway's chart gives `/confirmedHearing` no public ingress, like `/hearingResulted` (FR-027, constitution VIII).
- [ ] T076 Create the alert rule on the `PARKED` log line or `enforcement_jobs_parked_total` (Azure Monitor / App Insights), routed as the O-3 owner decides; blocked until O-3 is answered (FR-014, US2 AC1), recorded in [contracts/parked-job.md](contracts/parked-job.md).
- [ ] T077 [P] Update `README.md` (workflow) with the parked-job runbook pointer and the new settings; update the gateway README for the new statuses and `/confirmedHearing`.
- [ ] T078 Roll back the workflow's TEMP DIAGNOSTICS logging before main (FR-025; reminder in memory), and confirm no test relies on it.
- [ ] T079 Fix the contract version (release 0.3.0) and run `validateApiSpecVersions` in the workflow and gateway.
- [ ] T080 Run `./gradlew build` (with `pmdMain`, `pmdTest`) in the workflow and gateway, and hearing-nows' `mvn clean verify` and `./runIntegrationTests.sh`; all green, no IT weakened or skipped.
- [ ] T081 Walk through quickstart §3 and §6 against the integration environment and record the outcome in `specs/008-cimd-4531-exception-handling/quickstart.md`.

---

## Phase 10: Umbrella enforcement feature flag (FR-028, plan delivery phase 0, added 2026-12-21)

**Goal**: all CCT-1222 enforcement logic in the workflow and the gateway can be deployed and stay off until go-live.
**Order**: do this phase **first** (before Phase 3); when 008 is regenerated it is renumbered to the front.
**Independent Test**: with `ENFORCEMENT_ENABLED` unset, a deployed workflow and gateway consume no public event, accept no
notification, run no enforcement job and call nothing; with it `"true"`, everything behaves as before.

- [ ] T082 [P] Tests first (workflow): `src/test/java/uk/gov/hmcts/cp/integration/EnforcementDisabledIntegrationTest.java` (own context, flag unset): no listener container runs, no subscription on `public.event` for the hearing confirmed or results listeners, `POST /enforcement-notifications` answers the O-5 status and stores nothing, no job runs, no gateway call; the startup line says `enforcement=off`. The existing embedded-broker tests set the flag on in their base.
- [ ] T083 [P] Tests first (gateway): `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/integration/EnforcementDisabledIntegrationTest.java`: with the flag off, `/hearingResulted` and `/confirmedHearing` answer the O-5 status and APIM is not called; with it on, the existing ITs pass unchanged.
- [ ] T084 Implement `cp.enforcement.enabled` (`${ENFORCEMENT_ENABLED:false}`) in the workflow: `autoStartup` of every enforcement listener container factory (`HearingConfirmedJmsConfig` and the public event listener's), the notification endpoint guard, the job executor guard for enforcement jobs, and the startup line in `StartupPropertiesValidator` (research R14).
- [ ] T085 Implement the same flag in the gateway: a guard on `EnforcementHearingController` (both endpoints) answering the O-5 status; startup line `enforcement=on|off`.
- [ ] T086 Contract: document the gateway's "enforcement disabled" answer on `/hearingResulted` and `/confirmedHearing` in `../api-cp-crime-results-enforcementgateway/src/main/resources/openapi/openapi-spec.yml` (O-5).
- [ ] T087 `../cpp-aks-deploy/`: `ENFORCEMENT_ENABLED: "true"` in the STE values of both services; nothing elsewhere until go-live. READMEs (workflow, gateway): the flag and what it switches off.
- [ ] T088 Ask the O-5 questions (Tech Lead): answers while off, scope across hearing-nows and the Function App, platform toggle or environment variable; update FR-028, R14 and T082–T087 with the answers (`/speckit-clarify`).

## Dependencies & Execution Order

### Phase dependencies

- **Setup (T001–T003)**: first. T001 gates all code (CLAUDE.md). T002 → T003.
- **Foundational (T004–T011)**: after Setup; blocks every story.
- **US1 (T012–T028)**: after Foundational. Gateway part (T012–T014, T022–T023) and workflow part (T015–T021, T024–T028) can run in parallel; the workflow tests stub the gateway.
- **US2 (T029–T040)**: after US1 (reuses its submission states).
- **US4 (T041–T048)**: after Foundational only; independent of US1/US2 (different tables and tasks).
- **US3 (T049–T066)**: after Foundational, T022 (the gateway's failure kind, reused by T057) and T024 (the workflow's gateway client mapping); independent of US2 and US4.
- **US5 (T067–T071)**: after US2 (park paths of Task 1/Task 2).
- **US6 (T072–T073)**: any time.
- **Cut-over and polish (T074–T081)**: T074 after US3 is live everywhere; T078–T080 before merging to main.

### Within each story

Tests first and failing → entities/migrations → clients → services/tasks → wiring (config, listener).

## Parallel Examples

```text
# Foundational
T004 JobParkingTest   |  T005 JobParkingIntegrationTest  |  T006 replay removal IT  |  T007 FailureKind

# US1 (two repos at once)
Gateway:  T012 LibraClientTest  |  T013 GlobalExceptionHandlerTest  |  T014 gateway scenarios
Workflow: T015 EnforcementGatewayClientTest  |  T016 SubmissionStore IT  |  T018–T020 scenarios 63–65

# US3
T049 + T050 (gateway)  |  T051 ProgressionClientTest  |  T052 intake test  |  T053 task test  |  T054 client + properties tests  |  T055 sweeper test
```

## Implementation Strategy

### MVP (CIMD-4635)

1. Setup (T001–T003), Foundational (T004–T011).
2. US1 (T012–T028), then US2 (T029–T040).
3. **Stop and validate**: quickstart §3; deploy contract, gateway, workflow phases 1 (quickstart §4 steps 1–3). QA re-tests CIMD-4635.

### Incremental delivery

1. MVP above → CIMD-4635.
2. US4 → team email gap of CIMD-4548/4543.
3. US3 → hearing confirmed in the workflow; cut-over per environment; then T074.
4. US5 → after hearing-nows is ready; flag on.
5. US6 → Function App ticket.

### Open points (do not block; interim behaviour in research.md)

O-1 (CGI duplicates), O-2 (staging pattern), O-3 (AMS alert/restart), O-4 (gateway statuses), T2 (restart attempts),
T3 (failure event timing). When answered: `/speckit-clarify`, then adjust the affected tasks (T008, T022–T024,
T037, T067–T071, T076).
