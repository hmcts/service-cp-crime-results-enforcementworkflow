# Implementation Plan: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Branch**: workflow on `team/CCT-1222`; gateway and contract repo on `team/CCT-1222-V2` (spec folder `007-hearing-confirmed-to-workflow`; branches are managed by the developer) |
**Date**: 2026-12-17 | **Spec**: [spec.md](spec.md) | **Jira**: CIMD-4531 (Q1)
**Input**: Feature specification from `specs/007-hearing-confirmed-to-workflow/spec.md`, and the gateway, contract and
workflow code as read on 2026-12-17 ([research.md](research.md)).

## Summary

Move the hearing-confirmed flow from the enforcement gateway to the workflow **with no behaviour change**, so the
exception handling (feature 008) can follow in its own PR.

- **Workflow**: a copy of the gateway's listener, listener container factory and confirmation service, plus a
  Progression case query and a gateway `confirmHearing` call. The intake has **its own durable
  subscription** (`service-cp-crime-results-enforcementworkflow.hearing-confirmed`); the gateway's old STE subscription is deleted (R2). It runs with the
  workflow's JMS listeners (R3).
- **Gateway PR** (one PR, developer decision 2026-12-21): implements the contract's `POST /confirmedHearing` as a pure
  forward to APIM/Libra (R7) and removes the listener, the decision logic and the lookups used only by this flow (R11).
- **Contract**: a documentation-only `502` response on `/confirmedHearing` (R8).
- **Proof of "same behaviour"**: the gateway's 21 hearing-confirmed scenarios and its listener tests run unchanged
  against the workflow (R1).

## Technical Context

**Language/Version**: Java 25, Spring Boot 4.x, Gradle (workflow and gateway, unchanged).
**Primary Dependencies**: existing only: Spring JMS/Artemis, Spring `RestClient`, Jackson (tools.jackson), the
generated `api-cp-crime-results-enforcementgateway` jar (`EnforcementHearingApi`, `ConfirmedHearing`). No new library.
The gateway drops the Artemis starter.
**Storage**: none. The flow stays stateless (data-model.md).
**Testing**:

- Workflow: unit tests copied from the gateway (`EnforcementHearingConfirmationServiceTest`,
  `HearingConfirmedEventListenerTest` (the gateway's `HearingAllocationEventListenerTest`), the case-query part of `ProsecutionCaseClientTest`), new tests for
  `EnforcementGatewayClient.confirmHearing`; integration tests with embedded Artemis and WireMock: the 21 scenarios
  (`HearingConfirmedScenarioIntegrationTest`), the listener tests (`HearingConfirmedListenerIntegrationTest`, from the
  gateway's `JmsListenersIntegrationTest`) and the intake-off test (from `PassiveDeploymentIntegrationTest`).
- Gateway: controller unit test, `LibraClient.confirmHearing` tests, and an integration test for the new endpoint
  (CLAUDE.md: an IT per new endpoint): 200, 400, 502 on a Libra error, 502 on no answer.

**Target Platform**: existing CP AKS deployments; internal ingress only.
**Project Type**: Spring Boot services (workflow, gateway) and an OpenAPI contract repo.
**Performance Goals**: same as today: one Progression call per case, at most one Reference Data call per event, one
confirmation per enforcement case. Each confirmation now takes one extra internal hop (workflow → gateway).
**Constraints**: no behaviour change (spec); no confirmation sent twice (SC-003); ids, caseUrn, statuses
and class names only in logs (FR-011); timeouts: gateway 45 s total < workflow read 50 s (constitution V).
**Scale/Scope**: hearings with enforcement cases only; a handful of events per court per day.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design. Result: **PASS** with two recorded
deviations (Complexity Tracking), both "as is" gaps that feature 008 closes.*

| Principle | Check | Result |
|---|---|---|
| I. Business logic in the workflow, thin gateway | Moves the listener, the Progression and Reference Data lookups and the enforcement decision into the workflow. The gateway keeps only the forward and holds no hearing-confirmed logic (one gateway PR). The forward answers one `502` for every failure, like `/hearingResulted` today; reporting the failure kind (1.2.2) is feature 008. | Pass (improves), deviation recorded |
| II. Compile-time contracts | The forward implements the contract's `postConfirmedHearing`; both services use the generated `ConfirmedHearing`; the gateway's hand-written DTO is deleted. The `502` is documented in the contract (R8). Release pins a fixed contract version. | Pass |
| III. Persistence by convention | No persistence added. | Pass (n/a) |
| IV. Personal data protection | Nothing stored. Logs carry ids, caseUrn, statuses and class names only, as today; the ported scenarios 16 and 17 assert that error bodies are not logged. | Pass |
| V. Bounded, resilient processing | Explicit timeouts on every call (existing builders). A failure for one case or one message never stops the listener. Nothing is retried. As today, a failed confirmation is only logged, not recorded as an outcome. | Pass, deviation recorded |
| VI. Pass-through identifiers | `caseUrn` goes from Progression to Libra unchanged. | Pass |
| VII. Tested and clean | Tests first in `tasks.md`; the gateway's scenarios and listener tests ported; an IT for the new endpoint; `./gradlew build` with PMD in both repos. | Pass |
| VIII. Security boundary | `POST /confirmedHearing` changes Libra's view of a hearing: internal network only, same mechanism as `/hearingResulted`, called only by the workflow (spec FR-013, contracts/gateway-confirmed-hearing-forward.md). Token auth stays the later step owned by the Tech Lead. | Pass |
| IX. Iterative delivery, explicit assumptions | The intake runs with the workflow's listeners, as the gateway's did; the umbrella enforcement feature flag that keeps CCT-1222 off until go-live is delivered with feature 008; one gateway PR, by developer decision (SIT not yet released, STE test events disposable). | Pass |
| Architecture constraints | The CP events are read through a dedicated durable subscription with a `CPPNAME` selector, `docker` profile only. Outbound calls use the existing named `RestClient` builders. | Pass |

## Project Structure

### Documentation (this feature)

```text
specs/007-hearing-confirmed-to-workflow/
├── spec.md
├── plan.md                 # this file
├── research.md             # R1–R11
├── data-model.md           # in-memory shapes and settings (nothing stored)
├── quickstart.md           # settings, local checks, switch-over, clean-up
├── contracts/
│   ├── gateway-confirmed-hearing-forward.md   # POST /confirmedHearing and the 502 documentation change
│   └── hearing-confirmed-subscription.md      # the intake's durable subscription and the events
├── checklists/requirements.md
└── tasks.md                # /speckit-tasks
```

### Source Code

```text
# workflow (this repo)
src/main/java/uk/gov/hmcts/cp/
├── event/ConfirmedHearingEvent.java                    # new: copied from the gateway
├── messaging/HearingConfirmedEventListener.java        # new: the gateway's HearingAllocationEventListener, copied, renamed (docker profile)
├── messaging/HearingConfirmedJmsConfig.java            # new: the gateway's HearingAllocationJmsConfig, copied, renamed; client id from cp.hearing-confirmed.client-id
├── service/EnforcementHearingConfirmationService.java  # new: copied; workflow clients; ref data failure → centre code
├── client/ProsecutionCaseClient.java                   # new: copied unchanged (R4)
├── client/CourtroomOuCodeClient.java                   # new: the gateway's ReferenceDataClient, copied unchanged, renamed (R5)
├── config/RestClientConfig.java                        # changed: hearingConfirmedRestClientBuilder = the gateway's builder (R4)
├── client/ProsecutionCaseDetails.java                  # new: copied
├── client/EnforcementGatewayClient.java                # changed: confirmHearing(ConfirmedHearing) → boolean (R9)
└── config/StartupPropertiesValidator.java              # changed: checks when the intake runs (R3)
src/main/resources/application.yaml                     # changed: cp.hearing-confirmed.* (data-model §4)
src/test/java/uk/gov/hmcts/cp/…                         # ported unit tests; HearingConfirmedScenarioIntegrationTest,
                                                        # HearingConfirmedListenerIntegrationTest, intake-off IT
src/test/resources/hearing-confirmed-scenarios/01…21/   # copied from the gateway unchanged (T006)

# gateway (../service-cp-crime-results-enforcementgateway, team/CCT-1222-V2)
src/main/java/uk/gov/hmcts/cp/controller/EnforcementHearingController.java # renamed from HearingResultedController; adds postConfirmedHearing (forward)
src/main/java/uk/gov/hmcts/cp/client/LibraClient.java                    # changed: confirmHearing takes the generated model and throws
src/main/java/uk/gov/hmcts/cp/dto/ConfirmedHearing.java                  # deleted
src/test/java/uk/gov/hmcts/cp/integration/ConfirmedHearingGatewayIntegrationTest.java # new
deleted (R11): listener, JMS config, service, event, Progression and Reference Data clients, default client builder,
their settings, validator checks, the Artemis starter, tests and scenarios

# contract (../api-cp-crime-results-enforcementgateway, team/CCT-1222-V2)
src/main/resources/openapi/openapi-spec.yml             # /confirmedHearing: 502 ErrorResponse, description (R8)
```

**Structure Decision**: the established single-service layout in each repo (template packages). Copied classes keep
their gateway names and packages so a reviewer can compare them file by file.

## Delivery

| Step | Repo | Content | Depends on |
|---|---|---|---|
| 1 | contract | `502` documentation (R8) | — (builds do not need it) |
| 2 | gateway PR | forward and clean-up (R11) | — |
| 3 | workflow PR | intake (off), moved flow, ported tests | — (merge in any order with step 2) |
| 3a | `cpp-aks-deploy` | workflow STE values: intake flag `"false"`, replica comment (T031) | with step 3 |
| 4 | `cpp-aks-deploy` (STE) | gateway: listener and lookup settings removed; workflow: intake `"true"` (T032, T034) | with steps 2 and 3, deployed together |
| later | release | SIT, then production: this gateway version and the workflow together, behind the umbrella feature flag (008); SIT's old gateway values go then | outside 007 |
| then | workflow | feature 008 regenerated, then delivered in its own PR | step 3 merged |

## Post-design Constitution Re-check

Re-evaluated after [data-model.md](data-model.md) and [contracts/](contracts/): **PASS**, no new deviations. The shared
subscription (R2) keeps the architecture rule of one dedicated durable subscription per consumed flow; the forward
adds no rule to the gateway.

## Complexity Tracking

| Deviation | Why needed | Simpler alternative rejected because |
|---|---|---|
| Work on `team/CCT-1222` (workflow) and `team/CCT-1222-V2` (gateway, contract), not a `007-…` branch | The developer creates and manages branches; speckit's branch hook is skipped (project rule) | An automatic `007-…` branch conflicts with the developer's workflow |
| Gateway forward answers one `502` for every Libra failure (Principle I, 1.2.2 "report the failure kind") | Same as `/hearingResulted` today; the developer's rule is "no behaviour change" in this feature | Adding failure kinds here mixes exception handling into the move; feature 008 adds them to both endpoints |
| A failed confirmation is only logged, not recorded as a final outcome (Principle V) | Today's behaviour, moved as is for review | Recording and retrying it is feature 008's scope (parking, retries, saved state) |
