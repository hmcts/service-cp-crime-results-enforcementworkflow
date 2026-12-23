---

description: "Tasks for feature 008: enforcement exception handling (CIMD-4531, with CIMD-4635)"
---

# Tasks: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Input**: Design documents from `specs/008-cimd-4531-exception-handling/`
**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

> **Rebased on feature 007 (2026-12-22).** Feature 007 moved hearing confirmed from the gateway to this service as is
> ([`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/); gateway and contract merged,
> workflow PR open). The gateway's `POST /confirmedHearing` forward (`EnforcementHearingController`), the workflow intake
> (`HearingConfirmedEventListener` on its own subscription) and the gateway listener removal are done there; the tasks
> below change that code instead of creating it. The umbrella feature flag (FR-028) phase is now first, and the tasks
> are renumbered in execution order (the IDs in [analysis.md](analysis.md) runs 1–2 are the old ones). Two of 007's
> rules change (courtroom lookup outage retried; no case URN parked; analysis run 3).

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

- [X] T001 Export the implementation-plan HTML artifact for this feature with `skills/export-design-artifact/` to `docs/pipeline/artifacts/010-spec008-cimd-4531-exception-handling-plan.html` (summarise plan.md phases, decisions R1–R14 and the open points), and surface it for review. No code starts before it exists (CLAUDE.md hard rule). In the same step, draft two ADRs in `docs/pipeline/adrs/` (status Proposed, HMCTS standards: an ADR for every data-handling decision and every deviation from a managed Azure service): `006-parked-enforcement-jobs-and-restart.md` (parking in the jobs table and the restart by a database update in production, O-3; alternative: an allow-listed restart endpoint) and `007-umbrella-enforcement-feature-flag.md` (environment variable per service vs Azure App Configuration, which the results Function App already uses for its flags, O-5). Surface both with the artifact.
- [X] T002 In the contract repo, add the failure responses of [contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md) to `POST /hearingResulted` (422, 502, 503, 504 with `ErrorResponse`) and change `POST /confirmedHearing` responses from `200, 202, 400, 502` (feature 007) to `200, 400, 422, 502, 503, 504`; set `info.version` 0.3.0 and fix the stale "v0.4.0" note in `../api-cp-crime-results-enforcementgateway/src/main/resources/openapi/openapi-spec.yml`.
- [ ] T003 Publish the contract draft and update the API dependency to it in `../service-cp-crime-results-enforcementgateway/build.gradle` and `build.gradle` (workflow), checking `./gradlew build` still passes in both.

---

## Phase 2: Umbrella enforcement feature flag (FR-028, plan delivery phase 0, added 2026-12-21)

**Goal**: all CCT-1222 enforcement logic in the workflow and the gateway can be deployed and stay off until go-live.
**Order**: first, after Setup: no CCT-1222 enforcement logic goes beyond STE without it (plan delivery phase 0).
**Independent Test**: with `ENFORCEMENT_ENABLED` unset, a deployed workflow and gateway consume no public event, accept no
notification, run no enforcement job and call nothing; with it `"true"`, everything behaves as before.

- [X] T004 [P] Tests first (workflow): `src/test/java/uk/gov/hmcts/cp/integration/EnforcementDisabledIntegrationTest.java` (own context, flag unset): no listener container runs, no subscription on `public.event` for the hearing confirmed or results listeners, `POST /enforcement-notifications` answers the O-5 status and stores nothing, no job runs (including `CONFIRM_HEARING`), no gateway call; the startup line says `enforcement=off` and `hearingConfirmedIntake=stopped`, and `PROGRESSION_CJSCPPUID` is not required. The existing embedded-broker tests set the flag on in their base.
- [X] T005 [P] Tests first (gateway): `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/integration/EnforcementDisabledIntegrationTest.java`: with the flag off, `/hearingResulted` and `/confirmedHearing` answer the O-5 status and APIM is not called; with it on, the existing ITs pass unchanged.
- [X] T006 Implement `cp.enforcement.enabled` (`${ENFORCEMENT_ENABLED:false}`) in the workflow: `autoStartup` of every enforcement listener container factory (`HearingConfirmedJmsConfig` and the public event listener's), the notification endpoint guard, the job executor guard for enforcement jobs, and the startup line in `StartupPropertiesValidator` (research R14). In `StartupPropertiesValidator`, the intake runs only when the flag is on, the listeners are on and the `docker` profile is active, so with the flag off `PROGRESSION_CJSCPPUID` is not required and the startup line says `hearingConfirmedIntake=stopped`; update `StartupPropertiesValidatorTest` and `HearingConfirmedIntakeOffIntegrationTest`.
- [X] T007 Implement the same flag in the gateway: a guard on `EnforcementHearingController` (both endpoints) answering the O-5 status; startup line `enforcement=on|off`.
- [X] T008 Contract: document the gateway's "enforcement disabled" answer on `/hearingResulted` and `/confirmedHearing` in `../api-cp-crime-results-enforcementgateway/src/main/resources/openapi/openapi-spec.yml` (O-5).
- [X] T009 `../cpp-aks-deploy/`: `ENFORCEMENT_ENABLED: "true"` in the STE values of both services; nothing elsewhere until go-live. READMEs (workflow, gateway): the flag and what it switches off.
- [ ] T010 Ask the O-5 questions (Tech Lead): answers while off, scope across hearing-nows and the Function App, platform toggle or environment variable; update FR-028, R14 and T004–T009 with the answers (`/speckit-clarify`). In the same request ask O-6: how long `hearing_confirmation` rows and parked jobs are kept, and how they are purged (HMCTS data protection: retention defined and enforced); record the answer in research and data-model §4.

---

## Phase 3: Foundational (blocks every story)

**Purpose**: failure kinds, parking and the replay removal, shared by every flow.

### Tests first

- [X] T011 [P] Unit test `JobParking`: the park result is INPROGRESS, same task name, `shouldRetry=false`, start time 2050-01-01T00:00Z; one `ERROR` line `PARKED flow=… stage=… id=… kind=… code=…` with no other content; counter `enforcement_jobs_parked_total{flow,kind}` incremented; `parkAfter(statusWrite, …)` still returns the park result, logs and counts when the status write throws, and logs the exception class name only (FR-012), in `src/test/java/uk/gov/hmcts/cp/service/JobParkingTest.java`. Also unit test `JobLogContext`: inside a job run the MDC holds `correlationId` (the flow record id) and `taskName`; for a listener message, `correlationId` (the hearing id) and `jmsMessageId`; it is cleared afterwards, even when the run throws; and the gauge `enforcement_jobs_parked_current{flow}` reports the jobs whose start time is 2050-01-01.
- [X] T012 [P] Integration test: a job parked by a test task keeps `retry_attempts_remaining = 1`, is not picked while its start time is 2050-01-01, and runs once after the restart SQL of [contracts/parked-job.md](contracts/parked-job.md) (by row id in the job data), in `src/test/java/uk/gov/hmcts/cp/integration/JobParkingIntegrationTest.java`.
- [X] T013 [P] Migration test: after `V1.015`, `enforcement_notification` has no `next_replay_at` or `replay_count` and the app starts with `ddl-auto: validate`, in `src/test/java/uk/gov/hmcts/cp/integration/NotificationReplayRemovalIntegrationTest.java`.

### Implementation

- [X] T014 [P] Create enum `FailureKind` (`NOT_DELIVERED`, `REJECTED`, `OUTCOME_UNKNOWN`) in `src/main/java/uk/gov/hmcts/cp/entity/FailureKind.java`.
- [X] T015 Create `JobParking` (park result, log line, Micrometer counter; ids and codes only; `parkAfter(statusWrite, …)` runs the status write and parks even if it fails, FR-012) in `src/main/java/uk/gov/hmcts/cp/service/JobParking.java`. Also create `src/main/java/uk/gov/hmcts/cp/service/JobLogContext.java`: every enforcement task run (Task 1, Task 2, team email steps, `CONFIRM_HEARING`) and the hearing confirmed listener put `correlationId` (the notification, result notification or hearing confirmation id) and `taskName` in the MDC (cp-task-manager 1.0.11 gives a task no job id; developer decision 2026-12-22, design gap artifact 011) and clear it at the end (CPP logging standard: domain ids in the MDC, research R15); and register the gauge `enforcement_jobs_parked_current{flow}` (count of jobs with the 2050 start time, read from the jobs table) next to the counter, so an alert can fire on the current state, not only on new parks (R10). A retried failure is logged at `WARN`, a park at `ERROR` (R10). For a hearing-confirmed message the MDC holds `correlationId` = the hearing id and `jmsMessageId` (one message can cover several cases). The gauge value is refreshed on the stale sweeper's one-minute schedule and cached, so a scrape never queries the database.
- [X] T016 Add migration `src/main/resources/db/migration/V1.015__drop_notification_replay_columns.sql` (drop index `idx_en_replay_due`, columns `next_replay_at`, `replay_count`).
- [X] T017 Remove the replay fields and logic: `EnforcementNotificationEntity` (`nextReplayAt`, `replayCount`), `NotificationProperties.replaySchedule` and its validation, `NotificationRetries.nextReplayAt`, the `nextReplayAt` parameter of `NotificationStore.markStoredFailure`, `EnforcementNotificationRepository.findByStatusAndNextReplayAtLessThanEqual`, and `cp.notification.replay-schedule` in `src/main/resources/application.yaml`; update `NotificationPropertiesTest`, `NotificationRetriesTest`, `NotificationStoreIntegrationTest`, `NotificationFlowIntegrationTest` accordingly (R7).
- [X] T018 Add migration `src/main/resources/db/migration/V1.016__add_notification_failure_kind.sql` and field `failureKind` on `src/main/java/uk/gov/hmcts/cp/entity/EnforcementNotificationEntity.java`; `NotificationStore.markStoredFailure` stores it.

**Checkpoint**: parking works on its own (T012 green); no flow uses it yet.

---

## Phase 4: User Story 1 - A hearing result reaches GOB despite a short Libra outage (Priority: P1) 🎯 MVP, CIMD-4635 (plan delivery phase 1)

**Goal**: "not delivered" is retried and really resent; "rejected" and "outcome unknown" are parked at once.

**Independent Test**: quickstart §3: gateway 503 once then 200 → sent once, `attempt_count = 2`, GOB data published; 504 → parked at once; 422 → parked at once.

### Tests first (gateway)

- [X] T019 [P] [US1] Unit tests for the failure mapping in `LibraClient.resultHearing`: `ConnectException`/`HttpConnectTimeoutException`/`UnknownHostException` → not delivered; `HttpTimeoutException` and other `ResourceAccessException` → outcome unknown; Libra 429/5xx → not delivered; other 4xx → rejected; invalid 2xx → invalid response, in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/LibraClientResultHearingTest.java`.
- [X] T020 [P] [US1] Unit tests for `GlobalExceptionHandler`: 503 `LIBRA_NOT_DELIVERED`, 422 `LIBRA_REJECTED`, 504 `LIBRA_OUTCOME_UNKNOWN`, 502 `LIBRA_INVALID_RESPONSE`, 400 `INVALID_PAYLOAD` unchanged, `details` kept, in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/controller/GlobalExceptionHandlerTest.java`.
- [X] T021 [P] [US1] Gateway integration scenarios, one per status above, under `../service-cp-crime-results-enforcementgateway/src/test/resources/scenarios/hearing-resulted/` (APIM stubbed with WireMock), and update `HearingResultedApimUnreachableIntegrationTest` from 502 to 503.

### Tests first (workflow)

- [X] T022 [P] [US1] Unit tests for `EnforcementGatewayClient`: gateway unreachable / 503 → `NOT_DELIVERED`; 400 / 422 → `REJECTED`; 504 / 502 / read timeout / 3xx / other → `OUTCOME_UNKNOWN`, in `src/test/java/uk/gov/hmcts/cp/client/EnforcementGatewayClientTest.java`.
- [X] T023 [P] [US1] Store tests: `markNotDelivered` moves SENDING → NOT_DELIVERED and deletes the submission's `gob_sent_offence` rows in one transaction; `recordSending` on a NOT_DELIVERED row reuses it (SENDING, `attempt_count + 1`, offences inserted again); a SUCCEEDED row is never reused; the unique key still holds, in `src/test/java/uk/gov/hmcts/cp/service/SubmissionStoreIntegrationTest.java`.
- [X] T024 [P] [US1] Processor and task tests: not delivered raises `GobNotDeliveredException` and Task 1 retries (10/60/300 s), then parks; rejected / outcome unknown record FAILED with the kind and park at once (no GOB_FAILED, job not completed), in `src/test/java/uk/gov/hmcts/cp/service/HearingResultedProcessorTest.java` and `ProcessNotificationTaskTest.java`.
- [X] T025 [P] [US1] Scenario `64-not-delivered-then-sent`: gateway 503 once then 200 → one SUCCEEDED submission with `attempt_count = 2`, two gateway POSTs, notification PUBLISHED, in `src/test/resources/scenarios/64-not-delivered-then-sent/` (extend `ScenarioIntegrationTest` with a "first answers, then" gateway reply if needed).
- [X] T026 [P] [US1] Scenario `65-outcome-unknown-parked`: gateway 504 → one POST, submission FAILED `OUTCOME_UNKNOWN`, notification STORED_FAILURE with `failure_kind = OUTCOME_UNKNOWN` (V1.016, T018), job parked, in `src/test/resources/scenarios/65-outcome-unknown-parked/` (allow `STORED_FAILURE` for this scenario's expectation in `ScenarioIntegrationTest`).
- [X] T027 [P] [US1] Scenario `66-rejected-parked`: gateway 422 → one POST, FAILED `REJECTED` with Libra's error code only, parked, in `src/test/resources/scenarios/66-rejected-parked/`.
- [ ] T028 [P] [US1] Log test: none of the scenarios 64–66 writes payload text, personal data or Libra's `errorDescription` to logs, job data or error columns (FR-025), in `src/test/java/uk/gov/hmcts/cp/integration/FailureOutcomesIntegrationTest.java`. Also: every log line of these scenarios carries `correlationId` (the notification id) and `taskName` (FR-029, R15). **Blocked by T083 (2026-12-22)**: the workflow's TEMP DIAGNOSTICS `WARN` line "Enforcement gateway rejected caseUrn …" still echoes Libra's `errorDescription` (seen in scenario 66), so this test can only pass after the rollback; scenario 66 adds the `logMustNotContain` check then.

### Implementation (gateway)

- [X] T029 [US1] Add the failure kind to `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/LibraCallException.java` and set it in `LibraClient.resultHearing` by cause and status (research R2).
- [X] T030 [US1] Map the kinds to 503/422/504/502 in `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/controller/GlobalExceptionHandler.java`; retire `LIBRA_CALL_FAILED`.

### Implementation (workflow)

- [X] T031 [US1] Add `FailureKind` to `GatewayResult.Failure` and map statuses and exceptions in `src/main/java/uk/gov/hmcts/cp/client/EnforcementGatewayClient.java` ([contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md)).
- [X] T032 [US1] Add migration `src/main/resources/db/migration/V1.017__add_submission_failure_kind_and_attempts.sql`, `NOT_DELIVERED` to `SubmissionStatus`, fields `failureKind`, `attemptCount` to `HearingResultSubmissionEntity`.
- [X] T033 [US1] Implement `markNotDelivered` (release offences in the same transaction) and row reuse in `recordSending`/`onExisting` in `src/main/java/uk/gov/hmcts/cp/service/SubmissionStore.java`; add a delete-by-submission method to `src/main/java/uk/gov/hmcts/cp/repository/GobSentOffenceRepository.java`.
- [X] T034 [US1] Create `src/main/java/uk/gov/hmcts/cp/service/GobNotDeliveredException.java`; in `HearingResultedProcessor.send` call `markNotDelivered` and throw it on `NOT_DELIVERED`, record FAILED with the kind otherwise.
- [X] T035 [US1] In `src/main/java/uk/gov/hmcts/cp/service/ProcessNotificationTask.java` and `NotificationRetries.java`: retry `GobNotDeliveredException` like other retryable failures; park (via `JobParking.parkAfter`, `STORED_FAILURE`, `failed_stage=PROCESS`, kind) after the last retry, and at once when the processing ended with a FAILED submission (rejected / outcome unknown) instead of ending GOB_FAILED.

**Checkpoint**: CIMD-4635 acceptance scenarios 1, 4, 5, 6 pass (spec US1); scenario 2–3 need US2's restart.

---

## Phase 5: User Story 2 - Every failure that needs a person is visible and can be restarted (Priority: P1) (plan delivery phase 1)

**Goal**: the common end state for hearing resulted (Task 1, Task 2): parked, alerted, restartable, never resending what reached GOB.

**Independent Test**: park Task 1 and Task 2; each has a PARKED log line, a counter increment and a 2050 job; the restart SQL runs it again; a SUCCEEDED submission is never resent.

### Tests first

- [X] T036 [P] [US2] Scenario `67-not-delivered-parked-then-restarted`: gateway 503 every time → parked after the last retry; then gateway 200 and the restart SQL → sent once, notification PUBLISHED, in `src/test/resources/scenarios/67-not-delivered-parked-then-restarted/` (add a "restart parked jobs" step to `ScenarioIntegrationTest`).
- [X] T037 [P] [US2] Restart tests: restarting a `STORED_FAILURE` (PROCESS) notification reopens its FAILED and NOT_DELIVERED submissions, never a SUCCEEDED one, and skips offences another share sent meanwhile, in `src/test/java/uk/gov/hmcts/cp/service/ProcessNotificationTaskTest.java` and `SubmissionStoreIntegrationTest.java`. Also (developer decision 2026-12-22): a `MAPPING_FAILED` share parks at once as `REJECTED` with the mapping reason as its code, and a restart reopens its row so it is mapped again.
- [X] T038 [P] [US2] Task 2 tests: publish retries 5/10/20 s (`cp.notification.publish-retry-durations`), then parks with `failed_stage=PUBLISH`; a restart publishes once, in `src/test/java/uk/gov/hmcts/cp/service/PublishGobDataTaskTest.java`.
- [X] T039 [P] [US2] Sweeper test: a SENDING row older than the threshold becomes FAILED `OUTCOME_UNKNOWN` code `INTERRUPTED`; in the same transaction the notification becomes STORED_FAILURE (`PROCESS`, `OUTCOME_UNKNOWN`) and its job, when its `worker_lock_time` is older than the threshold, is parked (2050-01-01, `worker_id`/`worker_lock_time` cleared, one attempt) with a `PARKED` line and counter; a job with a fresh lock is left alone (FR-005, R5), in `src/test/java/uk/gov/hmcts/cp/service/StaleSubmissionSweeperTest.java`. Implemented 2026-12-22 in `StaleSubmissionSweeperTest` (unit) and `StaleSendingParkedIntegrationTest` (DB level: stale + old lock parked; fresh lock and a row no longer SENDING left alone).
- [X] T040 [P] [US2] Scenario `69-stale-sending-parked`: a submission left SENDING with its job locked by a stopped worker → after the sweep, FAILED `OUTCOME_UNKNOWN` `INTERRUPTED`, notification STORED_FAILURE, job parked; the restart SQL then sends the share once, in `src/test/resources/scenarios/69-stale-sending-parked/` (add a "seed stale sending" step to `ScenarioIntegrationTest`). Implemented 2026-12-22 as `src/test/java/uk/gov/hmcts/cp/integration/StaleSendingParkedIntegrationTest.java` instead of a scenario folder (the interrupted state is set up from a real share, then the sweeper and the restart run), plus the fresh-lock case.
- [X] T041 [P] [US2] Scenario `70-publish-failed-parked-then-restarted`: publishing GOB data fails on every attempt (publisher stubbed to throw in the test configuration) → notification STORED_FAILURE `failed_stage=PUBLISH`, job parked after 5/10/20 s; the publisher recovers and the restart SQL publishes once; the submission is not resent, in `src/test/resources/scenarios/70-publish-failed-parked-then-restarted/`. Implemented 2026-12-22 as `src/test/java/uk/gov/hmcts/cp/integration/PublishFailureParkedIntegrationTest.java` instead of a scenario folder: the real task, stores and parking against Postgres with a failing publisher, runs made by the test (every cached context polls the shared jobs table, so the executor itself is covered by T012 and scenarios 67, 68).
- [X] T042 [P] [US2] Scenario `68-reshare-waits-for-parked-first-share`: first share parked → reshare retries `FIRST_SHARE_IN_PROGRESS` then parks; restarting the first share, then the reshare, sends each once, in `src/test/resources/scenarios/68-reshare-waits-for-parked-first-share/`.
- [X] T043 [P] [US2] Metric test: `enforcement_jobs_parked_total` is recorded in the service's Micrometer registry after a park (corrected 2026-12-22: the service has no `/actuator/prometheus`; research R10), in `src/test/java/uk/gov/hmcts/cp/integration/ActuatorIntegrationTest.java`. The gauge `enforcement_jobs_parked_current{flow}` appears too and goes back to 0 after the restart SQL.

### Implementation

- [X] T044 [US2] Implement the restart path (R4): on a `STORED_FAILURE` notification with `failed_stage=PROCESS`, reopen FAILED/NOT_DELIVERED submissions (release offences, same transaction) before processing, in `src/main/java/uk/gov/hmcts/cp/service/ProcessNotificationTask.java` and `SubmissionStore.java`.
- [X] T045 [US2] Add `publishRetryDurations` (default `5s,10s,20s`, env `NOTIFICATION_PUBLISH_RETRY_DURATIONS`) to `src/main/java/uk/gov/hmcts/cp/config/NotificationProperties.java` and `application.yaml`; use it for `PublishGobDataTask`'s retry durations; park via `JobParking` in `src/main/java/uk/gov/hmcts/cp/service/PublishGobDataTask.java`.
- [X] T046 [US2] In `src/main/java/uk/gov/hmcts/cp/service/StaleSubmissionSweeper.java`: set kind `OUTCOME_UNKNOWN` and code `INTERRUPTED`, mark the notification STORED_FAILURE (`PROCESS`), and park its `PROCESS_NOTIFICATION` job when its lock is older than the threshold (data-model §3, R5), logging and counting through `JobParking`; add the job update query to a small repository next to `StaleSubmissionSweeper`.
- [X] T047 [US2] Use `JobParking.parkAfter` for every park in `src/main/java/uk/gov/hmcts/cp/service/NotificationRetries.java` and `PublishGobDataTask.java`, so the job is parked even when saving the status fails (FR-012); add a store-failure case to `NotificationRetriesTest`. Also park a share whose request could not be built (`MAPPING_FAILED`) at once as `REJECTED` (code: the mapping reason) in `ProcessNotificationTask`, and reopen it on a restart (T044); update the mapping-failure scenarios (08, 19, 20, 21, 52, 53) to expect `STORED_FAILURE` with kind `REJECTED` (developer decision 2026-12-22).

**Checkpoint**: US1 + US2 complete → CIMD-4635 closed; deployable on its own (quickstart §4 steps 1–3, without step 3's team email part).

---

## Phase 6: User Story 4 - A failed team email can be restarted (Priority: P2) (plan delivery phase 2)

**Goal**: spec 005's team email ends parked, never only logged, and never waits for ever.

**Independent Test**: make a team email step fail on every retry → failed state + code, job parked; restart runs only that step; no duplicate email.

### Tests first

- [X] T048 [P] [US4] `ResultNotificationRetries` test: after the last retry the failure callback runs and the job is parked (not completed); when the callback's status write throws, the job is still parked (FR-012), in `src/test/java/uk/gov/hmcts/cp/service/ResultNotificationRetriesTest.java`.
- [X] T049 [P] [US4] Task tests: resolve exhaustion parks with `RESOLVE_FAILED`; `INBOX_NOT_FOUND` parks at once as `REJECTED`; a restarted MATCH/DISPATCH/UPLOAD task does not repeat a completed step, in `ResolveResultNotificationTaskTest.java`, `MatchResultNotificationTaskTest.java`, `DispatchResultNotificationEmailTaskTest.java`, `UploadCaseMaterialTaskTest.java` under `src/test/java/uk/gov/hmcts/cp/service/`. Also covers the reply failures (design gap 012): `DocGeneratorEventListenerTest`, `ResultNotificationReplyListenerTest`, `ResultNotificationParkerTest` (2026-12-22).
- [X] T050 [P] [US4] Wait sweeper test: DOC_REQUESTED longer than the limit → DOC_FAILED `DOC_TIMEOUT` + a parked MATCH job; EMAIL_REQUESTED longer than the limit → EMAIL_FAILED `OUTCOME_UNKNOWN`/`EMAIL_OUTCOME_UNKNOWN` + a parked DISPATCH job; younger rows untouched, in `src/test/java/uk/gov/hmcts/cp/service/ResultNotificationWaitSweeperTest.java`.
- [X] T051 [P] [US4] Integration tests: document service 503 on every retry → DOC_FAILED `NOT_DELIVERED`, parked, and a restart completes it with one email; document timeout, email outcome unknown, inbox not found → each parked with its code, and a restart completes the document timeout case with one email; no personal data or payload text in logs, job data or error columns (constitution IV, FR-025), in `src/test/java/uk/gov/hmcts/cp/integration/ResultNotificationFlowIntegrationTest.java`. Every log line of these scenarios carries `correlationId` (the result notification id) and `taskName` (FR-029, R15). Also: reply failures parked with codes only; one email per row (no duplicate after an optimistic-lock conflict); the wait sweeper's park of a late reply changes nothing (2026-12-22).

### Implementation

- [X] T052 [US4] Add migration `src/main/resources/db/migration/V1.018__add_result_notification_failure_kind.sql` and fields `failureKind`, `lastError`, `waitingSince` to `src/main/java/uk/gov/hmcts/cp/entity/EnforcementResultNotificationEntity.java`; set `waitingSince` on entering DOC_REQUESTED / EMAIL_REQUESTED in `ResultNotificationStore.java`. `last_error` already existed (V1.011); V1.018 adds `failure_kind` and `waiting_since` only.
- [X] T053 [US4] Park instead of complete in `src/main/java/uk/gov/hmcts/cp/service/ResultNotificationRetries.java` (via `JobParking.parkAfter`, flow `RESULT_NOTIFICATION`).
- [X] T054 [US4] Park on exhaustion in `ResolveResultNotificationTask.java`; park `INBOX_NOT_FOUND` at once (`REJECTED`) in `MatchResultNotificationTask.java`; make MATCH, DISPATCH and UPLOAD tasks skip work already recorded as done on a restart (files in `src/main/java/uk/gov/hmcts/cp/service/`). Plus (found 2026-12-22, R9 point 5): a failed document request goes back to `REQUESTED` and the doc generator client uses HTTP/1.1; the email is marked requested before it is sent; `document-available` moves only a waiting row; reply failures park via `ResultNotificationParker`.
- [X] T055 [US4] Add `docWaitLimit`, `emailWaitLimit` (default PT30M) to `src/main/java/uk/gov/hmcts/cp/config/ResultNotificationProperties.java` and `application.yaml`; create `src/main/java/uk/gov/hmcts/cp/service/ResultNotificationWaitSweeper.java` (`@Scheduled`, like `StaleSubmissionSweeper`).

**Checkpoint**: US4 complete; CIMD-4548/4543 FR-017 gap closed.

---

## Phase 7: User Story 3 - Hearing confirmations reach Libra reliably (Priority: P2) (plan delivery phase 3)

**Goal**: hearing confirmed, moved to the workflow as is by feature 007, is saved before ack, retried, parked, and the newer event wins (Q1); the gateway only forwards, and now reports the failure kind.

**Independent Test**: confirm a hearing with Libra unreachable then reachable → one confirmation at Libra; an older event after a newer one is dropped.

### Tests first (gateway)

- [X] T056 [P] [US3] Unit tests for the failure kind `LibraClient.confirmHearing` sets (same rules as T019; since feature 007 it throws `LibraCallException`, answered 502 for every failure), in `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/LibraClientTest.java`; and `postConfirmedHearing`'s failure statuses in `.../controller/EnforcementHearingControllerTest.java`.
- [X] T057 [P] [US3] Extend feature 007's `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/integration/ConfirmedHearingGatewayIntegrationTest.java` (200 forward and 502 today) with 400/422/502/503/504 per [contracts/gateway-failure-responses.md](contracts/gateway-failure-responses.md) (CLAUDE.md: integration tests for a changed endpoint). Done 2026-12-22: 503/504/422 were added with US1; added 400, 302 and 429, Libra's 503, and APIM unreachable (in `HearingResultedApimUnreachableIntegrationTest`). The confirmed-hearing forward has no body to read, so 502 (`INVALID_RESPONSE`) does not apply to it.

### Tests first (workflow)

- [X] T058 [P] [US3] `ProsecutionCaseClient` tests (feature 007's copy, where every failure is empty today): 200 → case URN and OU code; 404 → empty; 5xx, timeout or transport error → `ProgressionUnavailableException`, in `src/test/java/uk/gov/hmcts/cp/client/ProsecutionCaseClientTest.java`; and `CourtroomOuCodeClientTest`: 200 → OU code; 404 or no OU code → empty; 5xx, timeout or transport error → `ReferenceDataUnavailableException`.
- [X] T059 [P] [US3] `HearingConfirmedIntake` tests: feature 007's ignore rules unchanged (no sitting day or court centre code; `hearing-updated` with the allocation flag false; neither payload key); one row per case; save fails → exception (no ack); older/equal event dropped; newer event replaces data and restarts a pending or parked job, creates a job for a completed row, leaves a SENDING row's job alone, in `src/test/java/uk/gov/hmcts/cp/messaging/HearingConfirmedIntakeTest.java`. Plus `HearingConfirmationTasksTest` and the listener's tests (`HearingConfirmedEventListenerTest`: created-at from `_metadata` or the JMS timestamp, no hearing id → acknowledged, failed save → thrown).
- [X] T060 [P] [US3] `ConfirmHearingTask` tests: feature 007's rules (ported from `EnforcementHearingConfirmationServiceTest`: authority code, Europe/London date and `HH:mm`) with the two changes decided on 2026-12-22: courtroom OU code; no room or no mapping → court centre code; reference data unavailable → retried, then parked; no case URN → parked at once, `REJECTED`, `CASE_URN_MISSING`; not enforcement / Progression 404 → NOT_ENFORCEMENT, completed; Progression unavailable → retried then parked; SENDING → SENT; not delivered → retry 5/10/20 s then parked; rejected / outcome unknown → parked at once; status write fails → still parked (FR-012); version clash after send → runs again now, in `src/test/java/uk/gov/hmcts/cp/service/ConfirmHearingTaskTest.java`.
- [X] T061 [P] [US3] `EnforcementGatewayClient.confirmHearing` tests (same status and exception mapping as T022) in `src/test/java/uk/gov/hmcts/cp/client/EnforcementGatewayClientTest.java`, and `HearingConfirmedProperties` defaults and validation (`5s,10s,20s`, PT5M; empty durations rejected) in `src/test/java/uk/gov/hmcts/cp/config/HearingConfirmedPropertiesTest.java`.
- [X] T062 [P] [US3] `HearingConfirmationSweeper` test: SENDING older than the threshold → PARKED `OUTCOME_UNKNOWN` `INTERRUPTED`, and its `CONFIRM_HEARING` job parked (lock older than the threshold cleared, as in R5) with a `PARKED` line; a fresh lock is left alone, in `src/test/java/uk/gov/hmcts/cp/service/HearingConfirmationSweeperTest.java`.
- [X] T063 [P] [US3] Integration test with embedded Artemis and WireMock (Progression, reference data, gateway), next to feature 007's `HearingConfirmedListenerIntegrationTest` and `HearingConfirmedScenarioIntegrationTest` (feature 007's 21 scenarios in `src/test/resources/hearing-confirmed-scenarios/`: 16 keep their expectations (01–09, 11–13, 15, 16, 19, 20; 16 also asserts parked `REJECTED`); 5 get new expectations from this feature's rules, renamed to match: 10 → `10-progression-failure-retried-other-cases-sent`, 14 → `14-apim-5xx-retried-then-parked`, 17 → `17-progression-error-retried-body-not-logged`, 18 → `18-enforcement-case-without-case-urn-parked`, 21 → `21-reference-data-failure-retried-then-parked`. This is a change of required behaviour, not a weakened test. The scenario runner in `HearingConfirmedScenarioIntegrationTest` waits for the `CONFIRM_HEARING` jobs (retry durations shortened in the test profile) before checking calls and states, and checks the row status and failure code): sent; Progression unavailable then sent; not enforcement; reference data unavailable, then sent with the courtroom OU code; enforcement case without case URN → parked at once; gateway 503 until parked, then restarted and sent once; gateway 422 → parked at once; gateway 504 → parked at once, not resent; newer replaces a parked one; older dropped; database failure → message redelivered; no personal data in logs, job data or error columns, in `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedIntegrationTest.java`. Also: an unreadable event (invalid JSON, neither payload key) is acknowledged with a warning and not redelivered; a message's log lines carry `correlationId` (the hearing id) and `jmsMessageId`, and its `CONFIRM_HEARING` jobs' lines carry `correlationId` (the hearing confirmation id) and `taskName` (R15). Done 2026-12-22: scenario 14 now answers 503 (retried, then parked; a 500 from the gateway is outcome unknown and would park at once); 16 asserts parked `REJECTED`, 01 `SENT`. Every scenario event got a hearing id (Listing's schema requires it). The scenario runner matches callbacks in any order (jobs run in parallel) and `awaitHearingConfirmedProcessed` also waits for due `CONFIRM_HEARING` jobs. Feature 007's `HearingConfirmedListenerIntegrationTest` updated to the new rules (unreadable → "acknowledged" line; 502/timeout parked). Redelivery is proved with a database trigger that refuses the first two saves.

### Implementation (gateway)

- [X] T064 [US3] Set the failure kind on the `LibraCallException` that `LibraClient.confirmHearing` throws (feature 007), with the same rules as T029, in `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/LibraClient.java`; `GlobalExceptionHandler` (T030) then answers per kind on both endpoints. Done with US1 (2026-12-22): `LibraCallException`'s factories set the kind, and `confirmHearing` builds its exceptions through them, so only the tests of T056/T057 remain.

### Implementation (workflow)

- [X] T065 [US3] Add migration `src/main/resources/db/migration/V1.019__create_hearing_confirmation.sql` (data-model §4, `UNIQUE (case_id, hearing_id)`, index `(status, updated_at)`); create `src/main/java/uk/gov/hmcts/cp/entity/HearingConfirmationEntity.java` (with `@Version`), `HearingConfirmationStatus.java`, and `src/main/java/uk/gov/hmcts/cp/repository/HearingConfirmationRepository.java`.
- [X] T066 [US3] In feature 007's `src/main/java/uk/gov/hmcts/cp/client/ProsecutionCaseClient.java`: 404 → empty, any other failure → `ProgressionUnavailableException` (existing type) instead of empty; the request (URL, Accept, CJSCPPUID from `cp.progression.*`) and the `hearingConfirmedRestClientBuilder` timeouts (10 s / 10 s) are unchanged; and in `CourtroomOuCodeClient.java`: 404 or no OU code → empty; any other failure → `ReferenceDataUnavailableException`.
- [X] T067 [US3] Change `confirmHearing(ConfirmedHearing)` in `src/main/java/uk/gov/hmcts/cp/client/EnforcementGatewayClient.java` (feature 007: returns `boolean`, never throws) to return a `GatewayResult` with the failure kind (same mapping as T031).
- [X] T068 [US3] Create `src/main/java/uk/gov/hmcts/cp/config/HearingConfirmedProperties.java` (`retry-durations` 5s,10s,20s, `stale-sending-threshold` PT5M) and its `application.yaml` entries under feature 007's `cp.hearing-confirmed` (next to `client-id`, `subscription-name`, `selector`, `http-client`).
- [X] T069 [US3] Create `src/main/java/uk/gov/hmcts/cp/messaging/HearingConfirmedIntake.java` (event fields per [contracts/hearing-confirmed-intake.md](contracts/hearing-confirmed-intake.md), read with feature 007's `ConfirmedHearingEvent`; save rows and `CONFIRM_HEARING` jobs in one transaction; newer wins per data-model §4).
- [X] T070 [US3] In `src/main/java/uk/gov/hmcts/cp/messaging/HearingConfirmedEventListener.java`: hand the event to `HearingConfirmedIntake` instead of `EnforcementHearingConfirmationService`, and rethrow when the save fails so the message is redelivered (today every failure is logged and the message acknowledged). The subscription and selector (`cp.hearing-confirmed.*`) do not change; Spring Boot's configurer makes the container's session transacted, and T063 asserts the redelivery. An unreadable event stays acknowledged with a warning (feature 007's behaviour); only a failed save is rethrown, so a poison message cannot loop. Redelivery is bounded by the broker (research R16, checked in T080).
- [X] T071 [US3] Create `src/main/java/uk/gov/hmcts/cp/service/ConfirmHearingTask.java` (task name `CONFIRM_HEARING` in `NotificationTasks.java` or a new `HearingConfirmationTasks.java`): Progression lookup (T066) → feature 007's rules from `EnforcementHearingConfirmationService`, with the two changes decided on 2026-12-22 (authority code `cp.enforcement.authority-code`, Europe/London date and `HH:mm`; `CourtroomOuCodeClient` with the fallback only for no room or no mapping, an outage retried; no case URN → park, `REJECTED`, `CASE_URN_MISSING`) → SENDING → gateway → SENT/park (via `JobParking.parkAfter`); version-checked outcome update. `EnforcementHearingConfirmationService` keeps only what the task reuses, or is removed. Register `CONFIRM_HEARING` as an enforcement job for T006's job guard, so it does not run while `ENFORCEMENT_ENABLED` is off (FR-028). `EnforcementHearingConfirmationService` and its test removed; its rules are in the task (per case) and the intake (per event). No change needed for FR-028: the paused executor (T006) already stops every job while the flag is off.
- [X] T072 [US3] Create `src/main/java/uk/gov/hmcts/cp/service/HearingConfirmationSweeper.java` (`@Scheduled`; stale SENDING → PARKED and its job parked through the same job update as T046, R5).

**Checkpoint**: US3 complete; the intake consumes only while `ENFORCEMENT_ENABLED` is on (FR-028).

---

## Phase 8: User Story 5 - Held NOWs show that GOB data will not come (Priority: P3) (plan delivery phase 5)

**Goal**: a parked Task 1 or Task 2 tells hearing-nows, which marks the share's held NOWs FAILED (Q7, flagged).

**Independent Test**: park Task 1 of a share with the flag on → one failure event, valid against the schema copy; hearing-nows IT marks WAITING_FOR_GOB requests FAILED; a later data-ready event completes them.

### Tests first

- [X] T073 [P] [US5] Copy the draft schema [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json) verbatim to `src/test/resources/contracts/hearingnows/public.enforcementworkflow.enforcement-nows-data-failed.json` ("keep in sync; do not edit independently"). Re-sync it if T076 changes the schema in hearing-nows. Done 2026-12-22 with the description hearing-nows owns (T076); the workflow copy is byte-identical with it.
- [X] T074 [P] [US5] Publisher test: on park of PROCESS or PUBLISH with `NOWS_DATA_FAILED_EVENT_ENABLED=true`, one `public.enforcementworkflow.enforcement-nows-data-failed` message, `CPPNAME` set, payload valid against `src/test/resources/contracts/hearingnows/public.enforcementworkflow.enforcement-nows-data-failed.json`; flag off → none; the payload and the log line carry request ids and the reason code only, no personal data (constitution IV), in `src/test/java/uk/gov/hmcts/cp/messaging/GobDataEventPublisherTest.java`. The event is published by its own job (T077): a broker outage retries it 5/10/20 s and parks it, and the park of Task 1 or Task 2 is not undone. Done 2026-12-22 in `GobDataEventPublisherTest`, `PublishNowsDataFailedTaskTest`, `NowsDataFailedOutboxTest`, `NowsDataFailedEventContractTest` and the integration test `NowsDataFailedEventIntegrationTest` (on: one event per park, valid, no personal data; off: no event, no job).
- [ ] T075 [P] [US5] hearing-nows IT: failure event → matching WAITING_FOR_GOB requests FAILED; later data-ready event for the same request ids → completed, in `../cpp-context-hearing-nows/hearingnows-integration-test/src/test/java/uk/gov/moj/cpp/hearing/nows/it/EnforcementNowsIT.java`. Written 2026-12-22 (two cases in `EnforcementNowsIT`), **not yet run**: hearing-nows' integration-test module needs artifacts from the internal Artifactory (unreachable from this session: HTTP 504), then `./runIntegrationTests.sh` with cpp-developers-docker.

### Implementation

- [ ] T076 [US5] In hearing-nows: add the schema `../cpp-context-hearing-nows/hearingnows-event-processor/src/yaml/json/schema/public.enforcementworkflow.enforcement-nows-data-failed.json` (from [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json)), the subscription in `subscriptions-descriptor.yaml`, a handler that marks WAITING_FOR_GOB requests FAILED, and accept FAILED-by-event requests in `EnforcementNowsDataService.java` (that repo's conventions, CODEOWNERS review). Implemented 2026-12-22 on hearing-nows `team/CCT-1222` (schema, subscription, `processEnforcementNowsDataFailed`, `EnforcementNowsDataService.failWaiting` and the re-wait in `keepAndComplete`, two conditional updates in `NowDocumentRequestRepository`) with unit and schema tests. **Verified**: `NowDocumentRequestRepositoryTest` (13, JDK 17). **Not yet run**: the event-processor tests (same Artifactory block). CODEOWNERS review is needed.
- [X] T077 [US5] Add `publishNowsDataFailed` to `src/main/java/uk/gov/hmcts/cp/messaging/GobDataEventPublisher.java` (flag `cp.notification.nows-data-failed-event-enabled`, event name in `application.yaml`) and call it from the park paths of Task 1 and Task 2 (`NotificationRetries.java`). Publish it through a job, not from the park path itself (transactional outbox, research R11): the park path saves a `PUBLISH_NOWS_DATA_FAILED` job (job data: the notification id and the reason code) in the same transaction as the parked status; the job publishes with the 5/10/20 s publish retries and is parked like Task 2 when the broker stays unavailable. The outbox job is saved only while `NOWS_DATA_FAILED_EVENT_ENABLED` is on.

**Checkpoint**: US5 complete; turn the flag on only after hearing-nows is deployed (quickstart §4 step 6).

---

## Phase 9: User Story 6 - A share is not lost when this service is down (Priority: P3) (no Function App change, R12)

**Goal**: this service's answers let the Function App's standard retries and a restart of a failed run work safely (no Function App change: developer decision 2026-12-22, R12).

**Independent Test**: database unavailable → 503; repeated request id → 400; unknown caller → 403; conflicting ids → 409.

- [X] T078 [P] [US6] Integration test pinning the answers of `POST /enforcement-notifications`: 503 on a database failure (`DataAccessException`), 400, 403, 409 as today, in `src/test/java/uk/gov/hmcts/cp/integration/EnforcementNotificationApiIntegrationTest.java`. Done 2026-12-22: 400, 403 and 409 were already pinned; added `database_failure_should_be_503_and_a_retry_after_recovery_should_be_accepted_once` (a trigger refuses the insert with SQLSTATE 08006: 503 `UNAVAILABLE`, nothing kept; the retried call is then accepted once).
- [X] T079 [US6] ~~Raise the Function App ticket~~ Closed without a ticket (developer decision 2026-12-22): the Function App is not changed; the enforcement call already follows that shared context's standard retry pattern, and FR-002a (feature 003) ends a finally failed share's run Failed and restartable. Recorded in research R12, spec story 6 and FR-026, and quickstart §6 (restart of a failed run).

---

## Phase 10: Polish (plan delivery phase 4, and before main)

- [X] T080 [P] Remove `NOTIFICATION_REPLAY_SCHEDULE` and add the new variables of quickstart §1 to the Helm values in `../cpp-aks-deploy/` (or the service's chart), per environment, with `ENFORCEMENT_ENABLED` unset outside STE (FR-028, T009); re-check that the gateway's chart still gives `/confirmedHearing` no public ingress, like `/hearingResulted` (FR-027, set up by feature 007). Check the STE broker's address settings for the hearing confirmed subscription queue (`max-delivery-attempts`, `redelivery-delay`, dead-letter address `DLQ`; the `cpp-aks-deploy` Artemis values list a `DLQ` address but no explicit limits) and record them in research R16 and quickstart §6; ask the platform team if they are unbounded. Done 2026-12-22 (`cpp-aks-deploy`, branch `onboard-resultsenforcementworkflow-service`): the workflow is deployed in STE only, and its values had no `NOTIFICATION_REPLAY_SCHEDULE` to remove; `ENFORCEMENT_ENABLED: "true"` is set in STE for both services and unset elsewhere (the gateway's SIT values: off by default). The other new settings keep their defaults, so none is added. The gateway's route stays inert (no `/resultsenforcementgateway` context path): `/confirmedHearing` and `/hearingResulted` have no public ingress (FR-027). The broker limits could not be confirmed from code: recorded in R16 and quickstart §6 as a question for the platform team; the DLQ Console is the replay route.
- [ ] T081 Create the alert rule on the `PARKED` log line or `enforcement_jobs_parked_total` (Azure Monitor / App Insights), routed as the O-3 owner decides; blocked until O-3 is answered (FR-014, US2 AC1), recorded in [contracts/parked-job.md](contracts/parked-job.md). Blocked (2026-12-22): O-3 not answered. Note: the metrics are not exported today (research R10), so the rule would key on the `PARKED` log line.
- [X] T082 [P] Update `README.md` (workflow) with the parked-job runbook pointer and the new settings; update the gateway README for the new statuses on `/hearingResulted` and `/confirmedHearing`. Done 2026-12-22: workflow README "Parked jobs" section (where each flow's parked row is, the `PARKED` line, the runbook and restart contract); the settings table rows were added per story; gateway README failure statuses per kind on both endpoints.
- [ ] T083 Roll back the workflow's TEMP DIAGNOSTICS logging before main (FR-025; reminder in memory), and confirm no test relies on it. Pending the developer's go-ahead (2026-12-22): 11 main classes (`TempPayloadLog`, `TempDiagnostics`, `TempNotificationTrafficFilter` and their uses) and 13 tests; unblocks T028 when done.
- [ ] T084 Fix the contract version (release 0.3.0) and run `validateApiSpecVersions` in the workflow and gateway. Blocked (2026-12-22) by T003: both services still use the draft `0.0.0-0d0af98`, so `validateApiSpecVersions` fails as designed; the contract is at 0.3.0 uncommitted on `team/CCT-1222-V2`. Once 0.3.0 is released, pin it in both `build.gradle` files and rerun.
- [ ] T085 Run `./gradlew build` (with `pmdMain`, `pmdTest`) in the workflow and gateway, and hearing-nows' `mvn clean verify` and `./runIntegrationTests.sh`; all green, no IT weakened or skipped. 2026-12-22: workflow `clean build pmdMain pmdTest` green (1141 + 265 tests, none skipped); gateway `clean build` green (183, PMD included). hearing-nows pending (T075/T076: internal Artifactory needed for `mvn clean verify` and `./runIntegrationTests.sh`).
- [ ] T086 Walk through quickstart §3 and §6 against the integration environment and record the outcome in `specs/008-cimd-4531-exception-handling/quickstart.md`. Blocked (2026-12-22): needs the feature deployed to the integration environment (after T003/T084 and the hearing-nows run).

---

## Dependencies & Execution Order

### Phase dependencies

- **Feature 007**: every phase builds on 007's workflow code (`HearingConfirmedJmsConfig`, `StartupPropertiesValidator`,
  the intake), so 008 starts from a branch that contains 007's workflow PR.
- **Setup (T001–T003)**: first. T001 gates all code (CLAUDE.md). T002 → T003.
- **Umbrella flag (T004–T010)**: after Setup, before any other phase reaches an environment beyond STE (plan delivery
  phase 0). T010 (the O-5 questions) can be asked at once; T004–T009 use the interim answers of research R14.
- **Foundational (T011–T018)**: after Setup; blocks every story.
- **US1 (T019–T035)**: after Foundational. Gateway part (T019–T021, T029–T030) and workflow part (T022–T028, T031–T035)
  can run in parallel; the workflow tests stub the gateway.
- **US2 (T036–T047)**: after US1 (reuses its submission states).
- **US4 (T048–T055)**: after Foundational only; independent of US1/US2 (different tables and tasks).
- **US3 (T056–T072)**: after Foundational, T029 (the gateway's failure kind, reused by T064) and T031 (the workflow's
  gateway client mapping); independent of US2 and US4.
- **US5 (T073–T077)**: after US2 (park paths of Task 1/Task 2).
- **US6 (T078–T079)**: any time.
- **Polish (T080–T086)**: T083–T085 before merging to main.

### Within each story

Tests first and failing → entities/migrations → clients → services/tasks → wiring (config, listener).

## Parallel Examples

```text
# Umbrella flag
T004 workflow EnforcementDisabledIntegrationTest  |  T005 gateway EnforcementDisabledIntegrationTest  |  T010 O-5 questions

# Foundational
T011 JobParkingTest   |  T012 JobParkingIntegrationTest  |  T013 replay removal IT  |  T014 FailureKind

# US1 (two repos at once)
Gateway:  T019 LibraClientResultHearingTest  |  T020 GlobalExceptionHandlerTest  |  T021 gateway scenarios
Workflow: T022 EnforcementGatewayClientTest  |  T023 SubmissionStore IT  |  T025–T027 scenarios 64–66

# US3
T056 + T057 (gateway)  |  T058 ProsecutionCaseClientTest  |  T059 intake test  |  T060 task test  |  T061 client + properties tests  |  T062 sweeper test
```

## Implementation Strategy

### MVP (CIMD-4635)

1. Setup (T001–T003), umbrella flag (T004–T010), Foundational (T011–T018).
2. US1 (T019–T035), then US2 (T036–T047).
3. **Stop and validate**: quickstart §3; deploy contract, gateway, workflow phases 0–1 (quickstart §4 steps 1–3, without step 3's team email part). QA
   re-tests CIMD-4635 in STE (flag on).

### Incremental delivery

1. MVP above → CIMD-4635.
2. US4 → team email gap of CIMD-4548/4543.
3. US3 → hearing confirmed exception handling (on feature 007's intake).
4. US5 → after hearing-nows is ready; flag on.
5. US6 → no Function App change (R12); T078 pins this service's answers.

### Open points (do not block; interim behaviour in research.md)

O-1 (CGI duplicates), O-2 (staging pattern), O-3 (AMS alert/restart), O-4 (gateway statuses), O-5 (umbrella flag),
O-6 (retention), T2 (restart attempts), T3 (failure event timing). When answered: `/speckit-clarify`, then adjust the affected tasks
(T004–T009, T015, T029–T031, T044, T073–T077, T081).
