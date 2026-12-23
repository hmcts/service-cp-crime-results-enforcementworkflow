# Implementation Plan: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Branch**: managed by the developer (spec folder `008-cimd-4531-exception-handling`; see Complexity Tracking) | **Date**: 2026-12-16 | **Spec**: [spec.md](spec.md)
**Input**: Feature specification from `specs/008-cimd-4531-exception-handling/spec.md`, the plan agreed with the Tech
Lead and Architect on 16 Dec (`specs/docs/visualize/CIMD-4531-exception-handling-plan-2026-12-16.pdf`), and research
into the workflow, gateway, contract repo, hearing-nows, staging enforcement and cp-task-manager 1.0.11
([research.md](research.md)).

> **Rebased on feature 007 (2026-12-22).** Feature 007 moved hearing confirmed to the workflow as is
> ([`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/); gateway and contract merged,
> workflow PR open): the gateway's `POST /confirmedHearing` forward (`EnforcementHearingController`), the workflow intake
> (`HearingConfirmedEventListener`, `HearingConfirmedJmsConfig`, its own durable subscription), its Progression and
> courtroom lookups (`ProsecutionCaseClient`, `CourtroomOuCodeClient`) and the gateway listener removal. This plan
> changes that code for the exception handling; it no longer creates it.

## Summary

Every enforcement flow ends the same way when a call fails:

- Failures are sorted into **not delivered** (retried), **rejected** and **outcome unknown** (parked at once).
- After the last retry, the job is **parked**: it stays in the jobs table with a start time of 2050-01-01, and its
  status and error code are saved. AMS gets an alert and restarts the job by bringing its start time forward. This is
  the staging enforcement pattern (Q4).

What makes this work:

1. **Gateway**: answers one status per failure kind instead of `502 LIBRA_CALL_FAILED` (R2), on `/hearingResulted`
   and on the `POST /confirmedHearing` forward that feature 007 added (R8).
2. **Workflow**:
   - A share that was not delivered releases its offences and reuses its submission row, so the retry really
     resends (R3, **CIMD-4635**).
   - A shared `JobParking` helper parks Task 1, Task 2, hearing-confirmed and team-email jobs (R1).
   - The unused automatic replay is removed (R7).
   - The team email's unbounded waits get a sweeper (R9).
   - Hearing confirmed (moved into the workflow by feature 007) is saved before acknowledging, retried and parked,
     with one row per case and hearing and the newer event winning (R8).
3. **hearing-nows**: a failure event marks held NOWs failed. This is the last phase, behind a flag (R11).
4. **Function App**: not changed (developer decision 2026-12-22, R12): the enforcement call follows that shared context's standard retry pattern, and feature 003's FR-002a ends a finally failed share's run Failed and restartable. This service's answers make both safe.

## Technical Context

**Language/Version**: Java 25, Spring Boot 4.x, Gradle (workflow and gateway, unchanged); hearing-nows on its own
CPP/WildFly/Maven stack (phase 5 only).
**Primary Dependencies**:

- Existing only: Spring Web, Spring Data JPA, Flyway, Spring JMS/Artemis, `uk.gov.hmcts.cp:task-manager-service:1.0.11`,
  Spring `RestClient`, Micrometer (registry only: no Prometheus endpoint, OTLP push off; see research R10).
- No new libraries.

**Storage**: PostgreSQL (workflow only).

- New migrations, numbered in delivery order ([data-model.md](data-model.md)): `V1.015` drop the replay columns,
  `V1.016` failure kind on notifications, `V1.017` failure kind and attempt count on submissions (all MVP);
  `V1.018` failure kind, last error and wait start on result notifications (team email); `V1.019` the new
  `hearing_confirmation` table (hearing confirmed).
- The gateway stays without a database (Q1).

**Testing**:

- JUnit 5, Mockito, `MockRestServiceServer`/WireMock, embedded Artemis, real local Postgres (constitution VII).
- **New integration scenarios** (workflow), at least one per failure kind per flow (SC-007):
  - Hearing resulted, 7: not delivered then sent; not delivered until parked, then restarted; outcome unknown;
    rejected; stale sending parked by the sweeper, then restarted; publishing GOB data failing until parked, then
    restarted; reshare waiting on a parked first share.
  - Team email, 4: document service not delivered until parked, then restarted; document timeout; email outcome
    unknown; inbox not found.
  - Hearing confirmed, 11: sent; Progression unavailable then sent; reference data unavailable then sent with the
    courtroom OU code; not enforcement; no case URN parked; not delivered until parked, then restarted; rejected; outcome unknown; newer replaces a parked one; older dropped; save-before-ack on a database
    failure. Feature 007's 21 hearing-confirmed scenarios run through the job path: 16 keep their
    expectations, 5 change by this feature's rules (Progression and reference data outages retried, Libra 5xx retried,
    no case URN parked) and are renamed (tasks T063).
  - Each flow's ITs also assert no personal data or payload text in logs, job data and error columns (FR-025).
  - Function App answer, 1: the 503 answer.
- **Gateway**: one integration test per failure status on both endpoints, extending feature 007's
  `ConfirmedHearingGatewayIntegrationTest` and the hearing-resulted ITs (CLAUDE.md hard rule: integration tests for a
  changed endpoint).
- **hearing-nows** (phase 5): its own `*IT`.

**Target Platform**: existing CP AKS deployment; internal ingress only. No new inbound HTTP surface in the workflow.
The gateway's `POST /confirmedHearing` is internal, like `/hearingResulted`.
**Project Type**: Spring Boot service (this repo), plus changes in the gateway, the contract repo and hearing-nows.
**Performance Goals**:

- A share or confirmation gets through a short outage without anyone acting: about 6 min for a share, 35 s for a
  confirmation (SC-002).
- Parking adds one database write. The polling cost is unchanged: parked jobs are skipped by the existing
  start-time filter.

**Constraints**:

- No automatic resend of an outcome-unknown or rejected request (constitution V, FR-007).
- Ids and codes only in job data, logs and error columns (constitution IV, FR-025).
- CPP logging standard: JSON to stdout (unchanged), the record id and task name in the MDC for every job run and message
  (FR-029, R15); `WARN` for a retried failure, `ERROR` for a park (R10).
- HMCTS standards: Proposed ADRs for the parking/restart mechanism and the flag mechanism before code (T001);
  retention of the new records asked as O-6.
- Timeouts: gateway 45 s total < workflow 50 s read (R13).

**Scale/Scope**: CCT-1222 enforcement volumes: shares and confirmations for enforcement cases only, tens a day per
court. Parked jobs are expected to be rare, and each one is an AMS action.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design, and against constitution 1.2.2 after
`/speckit-analyze` (2026-12-17). Result: **PASS** (one recorded deviation, branch naming).*

| Principle | Check | Result |
|---|---|---|
| I. Business logic in the workflow, thin gateway | The gateway already lost its listener, Progression lookup and enforcement decision (feature 007). It only forwards, returns Libra's successful answer unchanged, and on a failure reports the failure kind with a contract-defined status, keeping Libra's own status and error code in `details` (R2; constitution 1.2.2, Principle I second bullet). No rules or persistence. All decisions (retry, park, newer wins) live in the workflow. | Pass (improves) |
| II. Compile-time contracts | Gateway responses and `/confirmedHearing` are changed in `api-cp-crime-results-enforcementgateway` 0.3.0 and consumed through the generated jar; fixed version before release. The failure event schema is owned by hearing-nows, and the workflow keeps a verbatim copy and validates against it (the constitution's exception). | Pass |
| III. Persistence by convention | New migrations only (`V1.015`+); `ddl-auto: validate`. Newer-wins and one-submission-per-share are enforced by unique keys and an optimistic version (data-model §2, §4). | Pass |
| IV. Personal data protection | New columns hold ids, codes, dates and court codes; no personal data, so no ADR is needed. Log tests assert no personal data for the new flows, including hearing confirmed. Libra's `errorDescription` is never stored by the workflow. | Pass |
| V. Bounded, resilient processing | Timeouts on every new call (R13). Every attempt ends sent or parked, with a recorded outcome. Automatic retry only for "not delivered". Outcome-unknown is never resent automatically until O-1 confirms Libra is idempotent. An AMS restart after the runbook's GOB check is "known not received" (R4). A failure in one listing event does not block others: the listener throws only to get redelivery of that message. | Pass |
| VI. Pass-through identifiers | `caseUrn` is passed from Progression to Libra unchanged; no reformatting. | Pass |
| VII. Tested and clean | Tests first in `tasks.md`. An IT per failure kind per flow, an IT for the new gateway endpoint, contract validation of gateway error bodies and of the failure event. `./gradlew build` with PMD in each repo. | Pass |
| VIII. Security boundary | `POST /confirmedHearing` alters Libra's view of a hearing: internal network only, same mechanism as `/hearingResulted`, called only by the workflow; stated in spec FR-027 and contracts/gateway-confirmed-hearing.md, token auth later as agreed for `/hearingResulted` (owner: Tech Lead). No new inbound endpoint in the workflow. An O-3 restart endpoint, if chosen, would be allow-listed and get its own IT. | Pass |
| IX. Iterative delivery, explicit assumptions | Five phases, each one end to end. O-1, O-2, O-3, O-4, T2 and T3 have safe interim behaviour and owners (research "Open points"). | Pass |
| Architecture constraints | Hearing confirmed keeps feature 007's dedicated durable subscription (`CPPNAME` selector, `docker` profile), as the constitution requires for each consumed CP event; cp-task-manager for every retry and park; `RestClient` builders with their own timeouts; hearing-nows changed under its own conventions (allowed exception). | Pass |

## Delivery phases (each independently testable, constitution IX)

Phase 0 comes first: no CCT-1222 enforcement logic reaches an environment beyond STE without the umbrella flag
(FR-028, research R14).

| Phase | Stories | Repos | Closes |
|---|---|---|---|
| 0 | FR-028 (umbrella enforcement feature flag, added 2026-12-21) | workflow (on feature 007's intake and startup checks), gateway, `cpp-aks-deploy` (STE on) | enforcement deployable but off until go-live |
| 1 | US1, US2 (hearing resulted) | contract, gateway (failure statuses), workflow (R1–R5, R7, R10) | **CIMD-4635** |
| 2 | US4 | workflow (R9) | CIMD-4548/4543 FR-017 gap |
| 3 | US3 | contract, gateway (failure kinds on `/confirmedHearing`), workflow (R6, R8), on feature 007's code | 2A, 2C, 2D, 2E |
| 4 | — | Helm values per environment; alert rule once O-3 is answered (the hearing confirmed cut-over and the gateway listener removal were done by feature 007) | — |
| 5 | US5 | hearing-nows, workflow (R11) | 4A |
| — | US6 | No Function App change; answers pinned here (R12) | 3A |

## Project Structure

### Documentation (this feature)

```text
specs/008-cimd-4531-exception-handling/
├── plan.md              # This file
├── research.md          # Phase 0: R1–R14, open points
├── data-model.md        # Phase 1: tables, states, failure kinds
├── quickstart.md        # Phase 1: config, local checks, deployment, runbook
├── contracts/
│   ├── gateway-failure-responses.md          # gateway statuses per failure kind (O-4 interim)
│   ├── gateway-confirmed-hearing.md          # POST /confirmedHearing (feature 007), its failure answers
│   ├── hearing-confirmed-intake.md           # listing events the workflow consumes
│   ├── parked-job.md                         # what AMS sees and how it restarts a job
│   └── enforcement-nows-data-failed.schema.json  # draft, to be owned by hearing-nows
├── checklists/requirements.md
├── analysis.md          # /speckit-analyze reports
└── tasks.md             # /speckit-tasks
```

### Source Code

```text
# ADRs (Proposed, T001)
docs/pipeline/adrs/006-parked-enforcement-jobs-and-restart.md
docs/pipeline/adrs/007-umbrella-enforcement-feature-flag.md

# workflow (this repo)
src/main/java/uk/gov/hmcts/cp/
├── client/
│   ├── EnforcementGatewayClient.java      # changed: FailureKind from status (R2, R3); confirmHearing (007) returns GatewayResult (R8)
│   ├── GatewayResult.java                 # changed: Failure carries FailureKind
│   ├── CourtroomOuCodeClient.java         # changed (007's copy): outage → ReferenceDataUnavailableException (R6)
│   └── ProsecutionCaseClient.java         # changed (007's copy): 404 = empty, else ProgressionUnavailableException (R6)
├── config/
│   ├── NotificationProperties.java        # changed: replay schedule removed, publish retry durations added (R7, Q5)
│   ├── HearingConfirmedProperties.java    # new: retry durations, stale threshold under 007's cp.hearing-confirmed (R8)
│   └── ResultNotificationProperties.java  # changed: wait limits (R9)
├── entity/
│   ├── FailureKind.java                   # new
│   ├── SubmissionStatus.java              # changed: NOT_DELIVERED
│   ├── HearingResultSubmissionEntity.java # changed: failure_kind, attempt_count
│   ├── EnforcementNotificationEntity.java # changed: replay fields removed, failure_kind added
│   ├── EnforcementResultNotificationEntity.java # changed: failure_kind, last_error, waiting_since
│   ├── HearingConfirmationEntity.java     # new
│   └── HearingConfirmationStatus.java     # new
├── messaging/
│   ├── HearingConfirmedEventListener.java # changed (007): hands the event to the intake; rethrows so a failed save is redelivered (R8)
│   ├── HearingConfirmedIntake.java        # new: save first, newer wins
│   └── GobDataEventPublisher.java         # changed: failure event, published by its own job (outbox; R11, flagged)
├── repository/
│   └── HearingConfirmationRepository.java # new
├── service/
│   ├── JobParking.java                    # new: park result, PARKED log line, counter and gauge; parks even if the status write fails (R1, R10, FR-012)
│   ├── JobLogContext.java                 # new: MDC per job run (correlationId, taskName) and per message (hearing id, jmsMessageId) (R15, FR-029)
│   ├── NotificationRetries.java           # changed: park instead of complete; replay removed
│   ├── ResultNotificationRetries.java     # changed: park instead of complete (R9)
│   ├── SubmissionStore.java               # changed: NOT_DELIVERED, release offences, reuse row (R3, R4)
│   ├── HearingResultedProcessor.java      # changed: raise GobNotDeliveredException; park on rejected/unknown
│   ├── GobNotDeliveredException.java      # new
│   ├── ProcessNotificationTask.java       # changed: restart reopens failed submissions (R4)
│   ├── PublishGobDataTask.java            # changed: 5/10/20 s, park
│   ├── StaleSubmissionSweeper.java        # changed: OUTCOME_UNKNOWN / INTERRUPTED; parks the share's job (R5)
│   ├── ConfirmHearingTask.java            # new: 007's rules from EnforcementHearingConfirmationService, retried and parked (R8)
│   ├── EnforcementHearingConfirmationService.java # removed: its rules are in ConfirmHearingTask and HearingConfirmedIntake
│   ├── HearingConfirmationSweeper.java    # new: stale SENDING (R5)
│   ├── ResultNotificationWaitSweeper.java # new (R9)
│   └── Resolve/Match/DispatchResultNotification*Task.java # changed: park on exhaustion, INBOX_NOT_FOUND parked
src/main/resources/
├── application.yaml                       # changed: properties in quickstart §1
└── db/migration/V1.015__…V1.019__…sql     # new
src/test/java/…                            # unit tests per new/changed class; ScenarioIntegrationTest scenarios;
                                           # new HearingConfirmedIntegrationTest next to 007's hearing-confirmed ITs
src/test/resources/contracts/hearingnows/  # verbatim copy of the failure event schema (phase 5)

# gateway (service-cp-crime-results-enforcementgateway)
src/main/java/uk/gov/hmcts/cp/
├── client/LibraClient.java                # changed: failure kind per cause, in resultHearing and confirmHearing (007: throws)
├── client/LibraCallException.java         # changed: carries the failure kind
└── controller/GlobalExceptionHandler.java # changed: 422/502/503/504 (R2), for both EnforcementHearingController endpoints

# contract (api-cp-crime-results-enforcementgateway)
src/main/resources/openapi/openapi-spec.yml # 0.3.0: error statuses on /hearingResulted and /confirmedHearing

# hearing-nows (phase 5, its own conventions)
hearingnows-event-processor: subscription + schema for enforcement-nows-data-failed; WAITING_FOR_GOB → FAILED;
data-ready accepts FAILED-by-event requests
```

**Structure Decision**: single Spring Boot service layout as established (template packages). New classes sit in the
existing packages next to their siblings. Cross-repo changes follow each repo's own conventions (constitution,
Architecture & Technology Constraints).

## Post-design Constitution Re-check

Re-evaluated after [data-model.md](data-model.md) and [contracts/](contracts/): **PASS**, no new deviations.

- The `hearing_confirmation` table holds no personal data.
- Reopening a `FAILED` submission happens only on an AMS restart (R4), which fits constitution V's "known not
  received" rule while O-1 is open.
- The failure event follows the hearing-nows schema exception (II).

## Complexity Tracking

| Deviation | Why needed | Simpler alternative rejected because |
|---|---|---|
| Work happens on the branch the developer checks out, not a `008-…` branch | The developer creates and manages branches; speckit's branch hook is skipped (project rule) | Creating `008-…` automatically conflicts with the developer's branch workflow |
| Four repos in one feature (workflow, gateway, contract, hearing-nows) | Q1 keeps hearing confirmed's state in the workflow (moved by feature 007); Q3 needs the gateway to report the failure kind; Q7 needs hearing-nows | Splitting by repo would leave each phase untestable end to end; phases are cut by story instead |
