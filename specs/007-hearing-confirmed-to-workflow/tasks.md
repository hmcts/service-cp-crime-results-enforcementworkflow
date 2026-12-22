---

description: "Tasks for feature 007: move hearing confirmed from the enforcement gateway to the workflow, as is"
---

# Tasks: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Input**: Design documents from `specs/007-hearing-confirmed-to-workflow/`
**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

**Tests**: MANDATORY (constitution VII). Within each story, write or port the tests first and see them fail before the
implementation. The gateway's own tests are the reference: port them with their expectations unchanged (research R1).
CLAUDE.md: one integration test per new endpoint.

**Rule for every task**: no behaviour change. When a copied class must differ from the gateway's, the difference is
named in the task and listed in the PR description (T037).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task).
- **[Story]**: the user story the task serves (US1–US4).

## Path conventions

- **Workflow** (this repo, branch `team/CCT-1222`): `src/main/java/uk/gov/hmcts/cp/…`, `src/test/java/uk/gov/hmcts/cp/…`, `src/main/resources/…`,
  `src/test/resources/…`.
- **Gateway**: `../service-cp-crime-results-enforcementgateway/…` (branch `team/CCT-1222-V2`).
- **Contract repo**: `../api-cp-crime-results-enforcementgateway/…` (branch `team/CCT-1222-V2`).
- No branch is created or switched; nothing is committed by these tasks.

---

## Phase 1: Setup

**Purpose**: the gate CLAUDE.md requires before code, and the contract documentation.

- [x] T001 Export the implementation-plan HTML artifact with `skills/export-design-artifact/` to `docs/pipeline/artifacts/009-spec007-hearing-confirmed-to-workflow-plan.html` (artifact numbers follow the folder's own sequence; `007-` is taken) (summary, shared subscription decision R2, delivery steps, deployment changes in `cpp-aks-deploy`, switch-over and rollback, the SIT prerequisite, deviations), and surface it for review. No code starts before it exists (CLAUDE.md hard rule).
- [x] T002 [P] In `../api-cp-crime-results-enforcementgateway/src/main/resources/openapi/openapi-spec.yml`, add the `502` `ErrorResponse` response to `POST /confirmedHearing` and update its description (caller: the workflow; the gateway forwards unchanged), per [contracts/gateway-confirmed-hearing-forward.md](contracts/gateway-confirmed-hearing-forward.md). No schema change (research R8).

---

## Phase 2: Foundational (blocks US1, US2, US4 in the workflow)

**Purpose**: the copied shapes, settings and scenario data the workflow stories share.

- [x] T003 [P] Copy `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/event/ConfirmedHearingEvent.java` unchanged (package `uk.gov.hmcts.cp.event`) to `src/main/java/uk/gov/hmcts/cp/event/ConfirmedHearingEvent.java`.
- [x] T004 [P] Copy `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/ProsecutionCaseDetails.java` unchanged to `src/main/java/uk/gov/hmcts/cp/client/ProsecutionCaseDetails.java`.
- [x] T005 Add `cp.hearing-confirmed.client-id` and `subscription-name` (the intake's own, `service-cp-crime-results-enforcementworkflow.hearing-confirmed`; revised 2026-12-22) and the gateway's `selector` to `src/main/resources/application.yaml`, with a comment on why they must not change casually ([data-model.md](data-model.md) §4, research R2, R3). (Revised 2026-12-21: the `intake-enabled` flag first added here was removed; research R3.)
- [x] T006 [P] Copy the 21 folders of `../service-cp-crime-results-enforcementgateway/src/test/resources/scenarios/hearing-confirmed/` unchanged to `src/test/resources/hearing-confirmed-scenarios/` (not under `scenarios/`: the workflow's `ScenarioIntegrationTest` runs every folder there). Check with `diff -r` that the files are identical.

**Checkpoint**: the workflow compiles with the new shapes and settings; nothing reads them yet.

---

## Phase 3: User Story 1 - Libra gets the same confirmations, now sent from the workflow (Priority: P1) 🎯 MVP

**Goal**: with the intake on, the workflow sends exactly the confirmations the gateway sends today.

**Independent Test**: the 21 ported scenarios pass in the workflow with the gateway's expectations, the confirmation
captured at a stubbed gateway `POST /confirmedHearing`.

### Tests first

- [x] T007 [P] [US1] Copy `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/ProsecutionCaseClientTest.java` unchanged to `src/test/java/uk/gov/hmcts/cp/client/ProsecutionCaseClientTest.java`, and the gateway's `ReferenceDataClientTest` to `src/test/java/uk/gov/hmcts/cp/client/CourtroomOuCodeClientTest.java` (class name only) (revised 2026-12-21, research R4, R5).
- [x] T008 [P] [US1] Tests for `EnforcementGatewayClient.confirmHearing` in `src/test/java/uk/gov/hmcts/cp/client/EnforcementGatewayClientTest.java`: posts the generated `ConfirmedHearing` (4 fields) as JSON to `EnforcementHearingApi.PATH_POST_CONFIRMED_HEARING`; 200 → `true` with the "accepted" line of research R9; 502 or 400 → `false`, logging caseUrn and status, never the body; no answer → `false`, logging the exception class; nothing logged through `TempPayloadLog`.
- [x] T009 [P] [US1] Port `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/service/EnforcementHearingConfirmationServiceTest.java` to `src/test/java/uk/gov/hmcts/cp/service/EnforcementHearingConfirmationServiceTest.java` with the same cases and expectations; only the types differ (`EnforcementGatewayClient`, `CourtroomOuCodeClient`, the generated `ConfirmedHearing`).
- [x] T010 [P] [US1] Port `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/messaging/HearingAllocationEventListenerTest.java` unchanged to `src/test/java/uk/gov/hmcts/cp/messaging/HearingConfirmedEventListenerTest.java` (renamed 2026-12-22).
- [x] T011 [US1] Create `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedScenarioIntegrationTest.java` from the gateway's `HearingConfirmedScenarioIntegrationTest` (and its `support/Scenarios` reader, copied to `src/test/java/uk/gov/hmcts/cp/support/HearingConfirmedScenarios.java` if the workflow has no equivalent): runs every folder of `hearing-confirmed-scenarios/`, stubs Progression and Reference Data from each `scenario.json`, stubs the gateway's `POST /confirmedHearing` in place of APIM, and asserts the same `expected.callbacks` and log expectations.
- [x] T012 [US1] Create `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedListenerIntegrationTest.java` on `EmbeddedBrokerIntegrationTestBase` (the intake runs with the other listeners there), ported from the gateway's `JmsListenersIntegrationTest`: the intake connects with the intake's own client id and subscription; a hearing-confirmed event for an enforcement case sends one confirmation (asserting the workflow's log line of research R9 in place of the gateway's APIM line; the other log assertions, including that the event body is not logged, unchanged); `public.listing.hearing-listed` is not consumed; the configured system users are sent on the lookups.

### Implementation

- [x] T013 [US1] Copy the gateway's `ProsecutionCaseClient` and `ReferenceDataClient` (as `CourtroomOuCodeClient`) unchanged to `src/main/java/uk/gov/hmcts/cp/client/`, with the workflow's `cp.progression.*` / `cp.reference-data.*` keys (same env vars), on `hearingConfirmedRestClientBuilder` in `src/main/java/uk/gov/hmcts/cp/config/RestClientConfig.java` (the gateway's builder: default HTTP version, 10 s / 10 s, `HEARING_CONFIRMED_*_TIMEOUT_MS`) (revised 2026-12-21, research R4, R5).
- [x] T014 [US1] Add `confirmHearing(ConfirmedHearing)` → `boolean` to `src/main/java/uk/gov/hmcts/cp/client/EnforcementGatewayClient.java`: POST to `EnforcementHearingApi.PATH_POST_CONFIRMED_HEARING`, never throws, logs with the three lines of research R9 (caseUrn and status, or exception class; the gateway's lines with "Enforcement gateway" in place of "Libra … (via APIM)"), no TEMP DIAGNOSTICS.
- [x] T015 [US1] Copy `EnforcementHearingConfirmationService` to `src/main/java/uk/gov/hmcts/cp/service/EnforcementHearingConfirmationService.java`. Only differences: `EnforcementGatewayClient.confirmHearing` in place of `LibraClient.confirmHearing`, `CourtroomOuCodeClient` in place of `ReferenceDataClient`, and the generated `ConfirmedHearing`; the authority code is the existing `cp.enforcement.authority-code` (research R6).
- [x] T016 [US1] Copy the gateway's `HearingAllocationJmsConfig` and `HearingAllocationEventListener` to `src/main/java/uk/gov/hmcts/cp/messaging/` as `HearingConfirmedJmsConfig` and `HearingConfirmedEventListener` (renamed 2026-12-22; received-event log line `Hearing confirmed event received`) (`docker` profile). Only difference: the settings come from `cp.hearing-confirmed.*`; the container starts with `spring.jms.listener.auto-startup` (`ARTEMIS_LISTENER_ENABLED`), as in the gateway (research R2, R3; revised 2026-12-21).
- [x] T017 [US1] In `src/main/java/uk/gov/hmcts/cp/config/StartupPropertiesValidator.java`, when the intake runs (`docker` profile and `ARTEMIS_LISTENER_ENABLED`), require the Progression system user (`PROGRESSION_CJSCPPUID`), `spring.artemis.broker-url` and `cp.messaging.public-event-topic` (research R3), and log `hearingConfirmedIntake=running|stopped` at startup, as the gateway logs `hearingAllocationListener=…`; extend `src/test/java/uk/gov/hmcts/cp/config/StartupPropertiesValidatorTest.java` first.

**Checkpoint**: T011 and T012 green; the workflow can replace the gateway's flow.

---

## Phase 4: User Story 2 - Today's failure behaviour is kept, unchanged, for review (Priority: P1)

**Goal**: every failure ends as it does today, on purpose, and reviewers can see it.

**Independent Test**: the failure scenarios (10, 11, 14, 16, 17, 21) and the listener failure tests pass with the
gateway's expectations.

### Tests first

- [x] T018 [US2] Port the failure tests of the gateway's `JmsListenersIntegrationTest` to `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedListenerIntegrationTest.java`: a malformed message, then a non-text message, are each logged once (class name only) and do not stop the next event; add that neither is redelivered (the subscription is empty afterwards) and that a gateway 502 is not retried (one stubbed call) (FR-009, FR-010).
- [x] T019 [US2] Review checkpoint (no new test file): check that `HearingConfirmedScenarioIntegrationTest` (T011) runs scenarios 10 (Progression failure does not stop other cases), 11 (case not found), 14 (send failure not retried), 16 and 17 (error bodies not logged) and 21 (Reference Data failure falls back) with unchanged expectations; add one case where the gateway answers 502 to show the workflow logs it the way scenario 14 expects for APIM.

### Implementation

- [x] T020 [US2] Add a short "Known gaps, moved as is; changed by feature 008" note to the javadoc of the workflow's `EnforcementHearingConfirmationService` and `HearingConfirmedEventListener` (Progression failure → not enforcement; send failure only logged; message always acknowledged), so reviewers see they are intended.

**Checkpoint**: US1 + US2 complete → the workflow PR is ready.

---

## Phase 5: User Story 3 - The gateway only forwards confirmations to Libra (Priority: P1)

**Goal**: the gateway PR (one PR, developer decision 2026-12-21): `POST /confirmedHearing` forwards to APIM/Libra, and the gateway's hearing-confirmed listener and logic are removed (T033).

**Independent Test**: the new endpoint's integration test: 200 forward, 400, 502 on a Libra error, 502 on no answer.

### Tests first (gateway)

- [x] T021 [P] [US3] `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/client/LibraClientTest.java`: `confirmHearing` tests: same JSON and subscription key, 2xx returns, non-2xx and 3xx throw `LibraCallException` with the status, no answer throws `noResponse`, the gateway's log lines (revised 2026-12-21: `confirmHearing` and its tests go with the listener, T033).
- [x] T022 [P] [US3] Add `postConfirmedHearing` tests to `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/controller/EnforcementHearingControllerTest.java` (renamed from `HearingResultedControllerTest`, 2026-12-21): forwards the body unchanged and answers 200; a `LibraCallException` propagates to the exception handler.
- [x] T023 [US3] Create `../service-cp-crime-results-enforcementgateway/src/test/java/uk/gov/hmcts/cp/integration/ConfirmedHearingGatewayIntegrationTest.java` (APIM stubbed): valid body → APIM receives it unchanged with `Ocp-Apim-Subscription-Key`, 200; a missing field → 400 `INVALID_PAYLOAD`, no APIM call; APIM 500 → 502 `LIBRA_CALL_FAILED` with `details.libraStatus`; no answer → 502; APIM's error body is not logged ([contracts/gateway-confirmed-hearing-forward.md](contracts/gateway-confirmed-hearing-forward.md)).
- [x] T024 [US3] Superseded by T033 (2026-12-21): the gateway's `EnforcementHearingConfirmationServiceTest`, `HearingConfirmedScenarioIntegrationTest` and `JmsListenersIntegrationTest` are deleted with the listener; the workflow runs their copies.

### Implementation (gateway)

- [x] T025 [US3] In `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/client/LibraClient.java`: `confirmHearing(uk.gov.hmcts.cp.openapi.model.ConfirmedHearing)` (name kept, consistent with `resultHearing`) makes the same call with the same log lines and throws `LibraCallException` (status, or `noResponse`) instead of returning `false` (research R7).
- [x] T026 [US3] Delete `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/dto/ConfirmedHearing.java`: the forward uses the generated `ConfirmedHearing`.
- [x] T027 [US3] Implement `postConfirmedHearing` in `../service-cp-crime-results-enforcementgateway/src/main/java/uk/gov/hmcts/cp/controller/EnforcementHearingController.java` (renamed from `HearingResultedController`, 2026-12-21: it implements the generated `EnforcementHearingApi`, which holds both operations) (forward, 200) and update its javadoc (the endpoint is now exposed; access by network isolation, as `/hearingResulted`, spec FR-013).

**Checkpoint**: the gateway forward works (T021–T027); the clean-up (T033–T034) completes the gateway PR.

---

## Phase 6: User Story 4 - Switch-over with no double confirmations (Priority: P2)

**Goal**: the intake stays off with the workflow's listeners off, switch-over never duplicates, and the gateway is cleaned up
afterwards.

**Independent Test**: listeners off → no subscription and no calls; events published while the intake is stopped are
handled once when it starts; a second subscriber with the same client id consumes nothing.

### Tests first (workflow)

- [x] T028 [P] [US4] Create `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedIntakeOffIntegrationTest.java`, ported from the gateway's `PassiveDeploymentIntegrationTest` (own context, `spring.jms.listener.auto-startup=false`): the intake container is not running, no subscription exists on `public.event` for the shared name, a hearing-confirmed event causes no Progression, Reference Data or gateway call, and the startup log says `hearingConfirmedIntake=stopped`.
- [x] T029 [US4] Add to `src/test/java/uk/gov/hmcts/cp/integration/HearingConfirmedListenerIntegrationTest.java`: (a) with the intake container stopped, an event published to its durable subscription is handled exactly once after the container starts again; (b) a second JMS connection using the intake's client id is refused while the intake is connected (no double consumer) (research R2, SC-003).

### Implementation and operations

- [x] T030 [US4] Add a "Hearing confirmed intake" section to `README.md` (workflow): how it starts, its own subscription, and the switch-over and rollback steps of [quickstart.md](quickstart.md) §4.
- [x] T031 [US4] Deployment values in `../cpp-aks-deploy/` (the developer raises its PR): in `ansible/group_vars/ste/resultsenforcementworkflow-service_values.yaml.j2` a comment that the intake uses the `PROGRESSION_*` / `REFERENCEDATA_*` values (no intake flag, research R3); in the shared `ansible/group_vars/resultsenforcementworkflow-service_values.yaml.j2` update the `replicaCount: 1` comment (the workflow now holds a second fixed client id, `service-cp-crime-results-enforcementworkflow.hearing-confirmed`, one replica stays required). Nothing else is needed in STE: `PROGRESSION_*`, `REFERENCEDATA_*`, `ENFORCEMENT_GATEWAY_URL` and `ARTEMIS_BROKER_URL` are already set. Check, per quickstart §3: the Progression system user (research R4); that the gateway's deployment gives `/confirmedHearing` no public route while the workflow can reach it (its VirtualService keeps the `/resultsenforcementgateway` prefix and the app has no context path, so the ingress route stays inert; the workflow calls the in-cluster Service) (spec FR-013); and that the environment runs one live Artemis broker (research R2). Deploy (quickstart §3): the gateway and the workflow images together (`helmsman_vars/<env>.env` image tags); together with the T034 values.
- [ ] T032 [US4] Operations, STE (developer decision 2026-12-21): deploy the gateway PR and the workflow PR together, with the STE values of T034 (gateway listener settings removed). Then delete the gateway's old durable subscription `service-cp-crime-results-enforcementworkflow.hearing-confirmed` on the STE broker (research R2: it would keep collecting events); QA tests with new cases. Check quickstart §4 and record the date and result in `specs/007-hearing-confirmed-to-workflow/quickstart.md` §6. SIT and production: when this version is released there (outside this feature).
- [x] T033 [US4] Gateway clean-up, in the same gateway PR (developer decision 2026-12-21): delete `HearingAllocationEventListener`, `HearingAllocationJmsConfig`, `EnforcementHearingConfirmationService`, `ConfirmedHearingEvent`, `ProsecutionCaseClient`, `ProsecutionCaseDetails`, `ReferenceDataClient`, the unused default `restClientBuilder`, the `spring.artemis`, `spring.jms`, `cp.messaging`, `cp.progression`, `cp.referencedata`, `cp.enforcement`, `cp.http-client` settings, the Artemis starter and `artemis-jakarta-server` test dependency, the matching `StartupPropertiesValidator` checks, and their tests and `scenarios/hearing-confirmed/` in `../service-cp-crime-results-enforcementgateway/` (research R11).
- [x] T034 [US4] After T033: the gateway's `./gradlew build` passes, `ConfirmedHearingGatewayIntegrationTest` and the hearing-resulted tests are unchanged and green; update the gateway README (the forward is its only hearing-confirmed role, SC-004). In `../cpp-aks-deploy/`, **STE only**: remove from `ansible/group_vars/ste/resultsenforcementgateway-service_values.yaml.j2` `ARTEMIS_LISTENER_ENABLED`, `PROGRESSION_QUERY_API_URL`, `PROGRESSION_URL`, `PROGRESSION_CJSCPPUID`, `REFERENCEDATA_QUERY_API_URL`, `REFERENCEDATA_URL`, `REFERENCEDATA_CJSCPPUID`; update the shared gateway values' comments (it serves `/hearingResulted` and `/confirmedHearing` to the workflow in-cluster) but keep `ARTEMIS_BROKER_URL` and SPRING profile there, and leave SIT's gateway values and the helmsman script for the SIT release (the gateway release branch is discarded; SIT gets this version with the workflow, behind the umbrella feature flag of feature 008).

---

## Phase 7: Polish & cross-cutting

- [ ] T035 Once T002 is published, move both builds (`build.gradle` in the workflow and `../service-cp-crime-results-enforcementgateway/build.gradle`) to the new contract draft; fix the version before release and run `validateApiSpecVersions`.
- [x] T036 Run `./gradlew clean build` (with `pmdMain`, `pmdTest`) in the workflow and the gateway: all unit and integration tests green, none skipped or weakened (SC-005).
- [x] T037 Compare each copied workflow class and test with its gateway original (`diff`) and list every difference with its reason (research R4–R7, R9, including the changed log wording of the gateway call) in the workflow PR description, so the reviewer can check "no behaviour change" file by file.
- [x] T038 Confirm the new workflow code adds no TEMP DIAGNOSTICS logging, and keep the reminder that the existing TEMP DIAGNOSTICS are rolled back before main.

---

## Dependencies & Execution Order

### Phase dependencies

- **Setup (T001–T002)**: first. T001 gates all code (CLAUDE.md). T002 is independent of the code tasks.
- **Foundational (T003–T006)**: after T001; blocks US1, US2 and US4's workflow tasks.
- **US1 (T007–T017)**: after Foundational.
- **US2 (T018–T020)**: after US1 (adds to its tests and classes).
- **US3 (T021–T027)**: after T001 only; independent of US1/US2 (gateway repo; the workflow tests stub the gateway).
- **US4 (T028–T034)**: T028–T031 after US1; T033–T034 after US3 (same gateway PR); T032 when both PRs are deployed to STE.

### Release to SIT and production (outside this feature)

- The gateway release branch (`team/CCT-1222-hearing-confirmed`) is discarded (developer, 2026-12-21). When this
  gateway version is released to SIT and production, the workflow goes with it (the workflow is not deployed to SIT
  yet), and only then are their gateway listener values removed. Developer decision 2026-12-21.

- **Polish (T035–T038)**: T035 after T002 is published; T036–T038 before each PR.

### Within each story

Tests first and failing → copied shapes → clients → service → listener and configuration.

## Parallel Examples

```text
# Foundational
T003 ConfirmedHearingEvent  |  T004 ProsecutionCaseDetails  |  T006 scenario copy

# US1 tests (workflow)
T007 ProsecutionCaseClientTest, CourtroomOuCodeClientTest  |  T008 EnforcementGatewayClientTest  |  T009 service test  |  T010 listener test

# Workflow and gateway at the same time
US1/US2 (workflow)  ||  US3: T021 LibraClientTest | T022 controller test, then T023 IT
```

## Implementation Strategy

### MVP

1. Setup (T001–T002), Foundational (T003–T006).
2. US1 (T007–T017), then US2 (T018–T020) → **workflow PR**.
3. US3 (T021–T027) and the clean-up (T033–T034) → **gateway PR** (one PR).
4. Stop and validate: both PRs green (T036, T037); deploy both to STE with the STE values (T032).

### Then

5. SIT and production: this gateway version and the workflow released together behind the umbrella feature flag
   (feature 008), then SIT's old gateway
   values removed (outside this feature).
6. Feature 008 is regenerated (`/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`) and
   delivered in its own PR.
