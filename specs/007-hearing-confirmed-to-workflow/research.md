# Research: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Feature**: [spec.md](spec.md) | **Date**: 2026-12-17
**Sources read**: gateway `team/CCT-1222-V2` at `c2d908c` (`HearingAllocationEventListener`, `HearingAllocationJmsConfig`,
`EnforcementHearingConfirmationService`, `ProsecutionCaseClient`, `ReferenceDataClient`, `LibraClient.confirmHearing`,
`HearingResultedController`, `GlobalExceptionHandler`, `StartupPropertiesValidator`, `application.yaml`, the 21
`scenarios/hearing-confirmed` cases, `JmsListenersIntegrationTest`, `PassiveDeploymentIntegrationTest`); contract repo
`team/CCT-1222-V2` (`openapi-spec.yml` 0.2.0); the workflow on the developer's current branch (`PublicEventLoggingListener`,
`ProgressionClient`, `ReferenceDataClient`, `EnforcementGatewayClient`, `application.yaml`, `EmbeddedBrokerIntegrationTestBase`).

The rule for every decision: **the same outcome as today's gateway for the same inputs** (spec, Assumptions).

---

## R1. How "same behaviour" is proven

**Decision**: copy the gateway's flow code into the workflow with only the changes the new home forces (R4–R6, R9),
and **port the gateway's 21 hearing-confirmed scenarios unchanged** (same events, same Progression and Reference Data
answers, same expected confirmations) to a workflow scenario test. The only difference is where the confirmation is
captured: at the gateway stub instead of the APIM stub. The gateway's listener tests (`JmsListenersIntegrationTest`:
connected listener, one callback, hearing-listed not consumed, malformed and non-text messages do not stop the next
event, system users sent) and its passive-deployment test are ported the same way.

**Rationale**: the scenarios already encode every rule and failure case of the flow (SC-001, SC-002). Reusing them
turns "same behaviour" into a test result instead of a review judgement.

**Alternatives considered**: rewrite the flow in the workflow's own style (rejected: harder to compare, and the
developer asked for as-is); share a library between both services (rejected: the gateway code is deleted afterwards).

## R2. Which subscription the workflow intake uses

**Facts**:

- The gateway read the events through its own durable subscription: client id and subscription name
  `service-cp-crime-results-enforcementgateway.hearing-allocation`, selector
  `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')`, under the `docker` profile, with
  its own listener container factory (`HearingAllocationJmsConfig`). It only ever existed in STE (the gateway release
  branch for SIT and production is discarded).
- A durable subscription keeps the events published while no consumer is connected; one with no consumer at all keeps
  collecting them until it is deleted on the broker.
- The broker accepts one connection per client id at a time. A second one fails (`InvalidClientIDException`) and keeps
  retrying, without consuming anything.

**Decision** (revised 2026-12-22, developer): the intake has **its own durable subscription**, client id and
subscription name `service-cp-crime-results-enforcementworkflow.hearing-confirmed`, same selector, on its own listener container factory (`HearingConfirmedJmsConfig`, a copy of
the gateway's `HearingAllocationJmsConfig`). The client id differs from `spring.jms.client-id`, which the workflow's other listener
uses. In STE, the gateway's old subscription `service-cp-crime-results-enforcementgateway.hearing-allocation` is **deleted on the broker** once the gateway
version without the listener is deployed (quickstart §4, tasks T032).

**Rationale**: the gateway and the workflow of CCT-1222 now always deploy together, the gateway has no listener after
this feature, and events from earlier STE tests are not needed (developer, 2026-12-21). So nothing depends on reusing the
gateway's identity, and a workflow name is clearer.

- **No duplicates**: only the workflow consumes; with a fixed client id, a second replica is refused by the broker.
- **Events across the STE switch**: events published between the old gateway stopping and the workflow's subscription
  first existing are not handled (accepted: test events; QA uses new cases).
- The old STE subscription must be deleted, or it keeps collecting every matching event for ever.

**Alternatives considered**: reuse the gateway's identity (the first decision, 2026-12-17: zero loss at a per-environment
switch-over while the gateway listener was live; no longer needed, and confusing in the workflow's configuration).

**Replicas**: one replica, as in the gateway: with a fixed client id only one pod consumes and the others retry.

## R3. The intake switch

**Decision** (revised 2026-12-21, developer): **no intake flag**. As in the gateway, the intake's listener container
factory takes Spring Boot's `spring.jms.listener.auto-startup` (`ARTEMIS_LISTENER_ENABLED`; default `true` in the
workflow), like the workflow's other listener, and is loaded only under the `docker` profile. When it runs, the workflow's
`StartupPropertiesValidator` requires the Progression system user, the broker URL and the public event topic, as the
gateway's did (the Reference Data system user is already always required in the workflow).

**Rationale**: the gateway and the workflow of CCT-1222 always reach an environment together (the gateway release branch
is discarded), so the intake never has to wait for another gateway. Keeping enforcement off until go-live is a wider need:
an **umbrella enforcement feature flag** for all CCT-1222 enforcement logic in both services (consuming public events,
the notification endpoint and the other entry points), specified and delivered with feature 008.

**Alternatives considered**: a dedicated `HEARING_CONFIRMED_INTAKE_ENABLED` (implemented first, then removed on
2026-12-21: it would overlap with the umbrella flag).

## R4. Progression case lookup

**Facts**: the gateway calls `GET {PROGRESSION_URL}/progression-query-api/query/api/rest/progression/prosecutioncases/{caseId}`,
Accept `application/vnd.progression.query.case+json`, header `CJSCPPUID`, reads
`prosecutionCase.prosecutionCaseIdentifier.{prosecutionAuthorityOUCode, caseURN}`, and returns empty on **any** failure
(logged with the status or the exception class only). The workflow's `ProgressionClient` talks to the same Progression
host (`cp.progression`, used for court documents) but has no case query.

**Decision** (revised 2026-12-21, implementation review: no difference at all): copy the gateway's
`ProsecutionCaseClient` into the workflow **unchanged**, on a copy of the gateway's own client builder
(`hearingConfirmedRestClientBuilder`: default HTTP version, connect and read 10 s, `HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` /
`HEARING_CONFIRMED_READ_TIMEOUT_MS`; the gateway's values, renamed for the workflow on 2026-12-22). Only its settings keys differ: `cp.progression.base-url` and
`cp.progression.cjscppuid`, which read the same `PROGRESSION_URL` and `PROGRESSION_CJSCPPUID`. The workflow's
`ProgressionClient` is not used: its builder forces HTTP/1.1 and connects in 5 s, which would change how the call runs.

**Deployment check**: the gateway uses its own `PROGRESSION_CJSCPPUID` for this query; the workflow's
`PROGRESSION_CJSCPPUID` is the system user for its court-document commands. Before switch-over, confirm that user may
call the case query in each environment, or set the workflow's value to the one the gateway uses (quickstart §3).

## R5. Courtroom location lookup

**Facts**: the workflow's `ReferenceDataClient.findCourtroomOuCode` sends the same request as the gateway's (same
path, Accept media type, `courtRoomUuid` query, `CJSCPPUID`) and reads the first non-blank code, with no cache. On
404 it returns empty, as the gateway does in effect. On any other failure it throws `ReferenceDataUnavailableException`,
where the gateway returns empty.

**Decision** (revised 2026-12-21, implementation review: no difference at all): copy the gateway's `ReferenceDataClient`
**unchanged** as `CourtroomOuCodeClient` (renamed only because the workflow already has a `ReferenceDataClient`), on the
same `hearingConfirmedRestClientBuilder`, with the workflow's `cp.reference-data.*` keys (the same `REFERENCEDATA_URL`
and `REFERENCEDATA_CJSCPPUID`). Any failure returns empty with the gateway's own log line, and the service falls back
to the court centre code exactly as today (FR-005, scenario 21). Looked up at most once per event, only when a
confirmation is sent (the gateway's `once` supplier, copied).

## R6. Enforcement-case rule

**Decision**: compare the case's `prosecutionAuthorityOUCode` with the workflow's existing
`cp.enforcement.authority-code` (`ENFORCEMENT_AUTHORITY_CODE`, default `GAPGD00`): the same setting and default the
gateway uses, already commented in the workflow as "same logic as the enforcement gateway". `EnforcementCaseSelector`
is not used: it works on a hearing-resulted event, not on a Progression case.

## R7. The gateway forward `POST /confirmedHearing`

**Facts**: the contract (0.2.0) already defines `POST /confirmedHearing` (`postConfirmedHearing`, body
`ConfirmedHearing` with 4 required fields; responses 200, 202, 400). The gateway's `HearingResultedController` implements
`EnforcementHearingApi` but leaves `postConfirmedHearing` to the generated default (501). `LibraClient.confirmHearing`
takes a hand-written `dto.ConfirmedHearing`, swallows failures and returns a boolean. `/hearingResulted` failures go
through `GlobalExceptionHandler`: `LibraCallException` → 502 `LIBRA_CALL_FAILED` with `details.libraStatus`.

**Decision**:

- Implement `postConfirmedHearing`: validate (generated Bean Validation, existing 400 `INVALID_PAYLOAD`), forward to
  APIM `/confirmedHearing` unchanged, answer **200** when Libra accepts.
- (Revised 2026-12-21.) `LibraClient.confirmHearing` (name kept, consistent with `resultHearing`) takes the generated
  `ConfirmedHearing` model, makes the
  gateway's confirmedHearing call with its log lines, and **throws** `LibraCallException` on a non-2xx answer or no
  answer, so a failure reaches the workflow as the same 502 `LIBRA_CALL_FAILED` body that `/hearingResulted` uses. The
  earlier non-throwing behaviour (return `false`) went with the gateway's listener (one gateway PR, R11).
- The hand-written `dto/ConfirmedHearing` is deleted (constitution II: generated contract model; its own comment asks
  for this once the contract is published).
- The gateway's own listener path is removed in the same PR (R11); `confirmHearing` serves only the endpoint.

**Constitution note**: Principle I (1.2.2) asks the gateway to report the failure *kind*. Today `/hearingResulted`
answers one 502 for every kind, and the forward does the same. Distinguishing the kinds is feature 008 (for both
endpoints). This is recorded in the plan's Complexity Tracking.

**Alternatives considered**: answer 200 even when Libra fails, so the workflow logs nothing (rejected: hides failures
that the gateway logs today); return the boolean as 202 vs 502 without an error body (rejected: inconsistent with
`/hearingResulted`).

## R8. Contract change

**Decision**: a small, documentation-only change in `api-cp-crime-results-enforcementgateway` (branch
`team/CCT-1222-V2`): add the `502` `ErrorResponse` to `/confirmedHearing`, and note in its description that the workflow
calls it and the gateway forwards it. No schema change, so the generated `ConfirmedHearing` model and the API interface
do not change. The workflow and gateway build against the current draft (`0.0.0-0d0af98`) and move to the new draft
when it is published; the release pins a fixed version as usual (`validateApiSpecVersions`).

**Alternatives considered**: no contract change (rejected: the interface would answer an undocumented status,
constitution II).

## R9. Workflow → gateway call

**Decision**: add `confirmHearing(ConfirmedHearing)` to the workflow's `EnforcementGatewayClient`, using its existing
client builder (connect 5 s, read 50 s; the gateway's total 45 s stays below it). It never throws: it returns whether
the gateway accepted the confirmation and logs the outcome as `LibraClient.confirmHearing` does today (caseUrn and HTTP
status, or the exception class; never a body). The wording names the gateway instead of APIM, since that is what the
workflow calls: `Enforcement gateway confirmedHearing accepted for caseUrn {} (HTTP {})`,
`Enforcement gateway confirmedHearing failed for caseUrn {} with HTTP {}` and
`Enforcement gateway confirmedHearing failed for caseUrn {}: {}` (exception class). This log wording is the only
expectation of the ported listener tests that changes. It adds **no** TEMP DIAGNOSTICS logging (FR-011; the existing
diagnostics are rolled back before main).

## R10. Where the confirmation's values come from

**Decision**: unchanged copies of the gateway rules: the earliest non-null sitting day; converted to `Europe/London`;
`dateOfHearing` is its local date, `timeOfHearing` its local time as `HH:mm`; `hearing-updated` is processed when
`isNotificationAllocationFieldUpdated` is `true` or absent; an event with neither payload key logs a warning. The event
projection `ConfirmedHearingEvent` is copied into the workflow's `event` package as is (unknown fields ignored).

## R11. Delivery and clean-up

**Decision** (revised 2026-12-21, developer: one gateway PR):

1. **Contract** (optional for the build, R8): documentation PR.
2. **Gateway PR** (`team/CCT-1222-V2`): the forward (R7) **and** the clean-up (FR-014). Deleted:
   `HearingAllocationEventListener`, `HearingAllocationJmsConfig`, `EnforcementHearingConfirmationService`,
   `ConfirmedHearingEvent`, `ProsecutionCaseClient`, `ProsecutionCaseDetails`, `ReferenceDataClient`,
   the listener's non-throwing use of `LibraClient.confirmHearing`, the default `restClientBuilder`, the `spring.artemis`/`spring.jms` and `cp.messaging`,
   `cp.progression`, `cp.referencedata`, `cp.enforcement`, `cp.http-client` settings, the Artemis starter and the
   embedded broker test dependency, the matching `StartupPropertiesValidator` checks, and their tests and scenarios.
3. **Workflow PR**: the intake, the moved flow, the copied clients, the ported tests.
4. **STE**: deploy the gateway and the workflow together; the STE values drop the gateway's listener and lookup
   settings. Events that wait in the subscription in between are handled when the intake
   connects, or purged first; they are test events QA does not need.
5. **SIT and production**: the gateway release branch (`team/CCT-1222-hearing-confirmed`) is discarded (developer,
   2026-12-21). This gateway version and the workflow are released there together, behind the umbrella enforcement
   feature flag (feature 008). SIT's gateway values in `cpp-aks-deploy` are cleaned up with that release.

**Rationale**: the two-step approach (forward first, clean-up after switch-over everywhere) protected live
confirmations and allowed rollback by a setting. The developer ruled both out on 2026-12-21: this branch's enforcement
changes are not on SIT yet, and STE test events are disposable. One PR is simpler to review and release.

## Open points

None that block planning. Two checks are deployment steps, not decisions: the Progression system user (R4) and the
release of this version to SIT and production together with the workflow (R11 step 5).
