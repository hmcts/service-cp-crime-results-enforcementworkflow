# Specification Analysis Report: 007 Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Run 2**: 2026-12-17, after the fixes below: **READY for `/speckit-implement`**. There are no CRITICAL, HIGH or MEDIUM
findings, and every requirement has a task. Start with T001 (plan HTML artifact) before any code; the workflow work goes
on `team/CCT-1222`, which the developer checks out (the working tree is on `dev/CIMD-4668` now).

**Run 1**: 2026-12-17, `/speckit-analyze` over `spec.md` (16 FR, 5 SC), `plan.md`, `tasks.md` (38 tasks), with
`research.md`, `data-model.md`, `contracts/`, `quickstart.md`, constitution 1.2.2 and CLAUDE.md. Checked against the
gateway code (`team/CCT-1222-V2`, `c2d908c`) and the contract jar `0.0.0-0d0af98`
(`EnforcementHearingApi.PATH_POST_CONFIRMED_HEARING` exists).
**Run 1 result**: **NOT READY for `/speckit-implement`**. 1 HIGH finding is open. It needs a decision from the developer
(constitution: no CRITICAL or HIGH before implementation).

## Findings

| ID | Category | Severity | Location(s) | Summary | Recommendation | Resolution |
|----|----------|----------|-------------|---------|----------------|------------|
| H1 | Process (CLAUDE.md hard rule) | HIGH | spec.md header and Context; tasks.md (tests start at T007) | "Every story must have a linked Jira ticket before the test stage begins." 007 names CCT-1222 and CIMD-4531 Q1 as its origin, but no ticket is linked to this feature or its stories. | The developer decides: track 007 under CIMD-4531 (Q1 is part of it), or under a new ticket. Then add the key to the spec header and to the PR titles. Creating a ticket is a Jira write, so it needs approval. | **Resolved.** The developer chose CIMD-4531 (Q1); spec.md and plan.md headers name it for all four stories. No Jira write needed. |
| M1 | Coverage | MEDIUM | spec.md FR-013; plan.md VIII; tasks T027, T031 | FR-013 (forward reachable only inside the platform, called only by the workflow) depends on deployment configuration. T027 only updates a javadoc, and no task checks the gateway's ingress for `/confirmedHearing`. | Extend T031: check that the gateway's deployment gives `/confirmedHearing` no public route (as for `/hearingResulted`), and that the workflow can reach it. | **Resolved.** T031 and quickstart §3 check that `/confirmedHearing` has no public route and the workflow can reach it. |
| M2 | Underspecification | MEDIUM | research.md R2; quickstart.md §3–§4; tasks T029, T032 | The "no duplicates even by mistake" guarantee assumes the environment's Artemis enforces one connection per client id. That holds for a single live broker (with or without a backup). T029(b) proves it only on the embedded broker. | Add to quickstart §3, and to T032 as its first step, a check that each environment uses one live broker for `public.event`. If it uses a cluster of live brokers, rely on the switch-over order only, and record that. | **Resolved.** research R2 (broker topology), quickstart §3 and T031 check for one live broker; with several, the §4 order is followed strictly. |
| M3 | Inconsistency | MEDIUM | tasks T011, T012, T014, T037; research R9 | T011 and T012 say "unchanged expectations". But the gateway's `JmsListenersIntegrationTest` asserts its own log line, "Libra confirmedHearing callback (via APIM) accepted for caseUrn … (HTTP 200)", which the workflow cannot write (it calls the gateway, not APIM). The scenario files themselves only hold `logMustNotContain` (personal data), which ports unchanged. | T014: fix the workflow's success and failure log lines, e.g. "Enforcement gateway confirmedHearing accepted for caseUrn … (HTTP 200)". T012: assert those instead of the gateway's APIM lines; every other expectation stays unchanged. T037: list the changed log wording as a known difference. | **Resolved.** research R9 fixes the three workflow log lines; T008, T012 and T014 use them; T037 lists the changed wording as a known difference. |
| L1 | Wording | LOW | plan.md Source Code ("own client id") | "own client id" reads as a new id. The factory sets its own client id, and its value is the gateway's (data-model §4). | Change it to "client id from `cp.hearing-confirmed.client-id` (the gateway's value)". | **Resolved.** plan.md source tree reworded. |
| L2 | Inconsistency | LOW | research.md R3; tasks T017 | R3 says the validator requires the Progression and Reference Data system users and the broker settings when the intake is on. T017 requires only the Progression system user. The Reference Data user is already always required; broker settings are not mentioned. | Align them: T017 also requires `spring.artemis.broker-url` and the public event topic when the intake is on (as the gateway's validator does), or R3 drops "broker settings". | **Resolved.** research R3 and T017 aligned (Progression system user, broker URL, public event topic). |
| L3 | Assumption | LOW | plan.md header; tasks Path conventions, T002 | The contract repo branch `team/CCT-1222-V2` is assumed. The developer named it for the gateway only. It is the branch currently checked out there. | The developer confirms it. | **Resolved.** The developer confirmed `team/CCT-1222-V2` for the contract repo. |
| L4 | Assumption | LOW | plan.md header | The workflow branch is not named. The plan says "the branch the developer checks out (currently `dev/CIMD-4668`)". | The developer names it before T003. | **Resolved.** The developer named `team/CCT-1222` for the workflow (spec, plan, tasks updated). |
| L5 | Duplication | LOW | tasks T011, T019 | T019 mostly re-checks scenarios already run by T011; its only new item is the gateway-502 case. | Keep it as a review checkpoint, or fold the 502 case into T011. | **Accepted.** T019 is marked as a review checkpoint (no new test file). |

## Constitution alignment

No CRITICAL issue. Two MUSTs are not met: Principle I ("report the failure kind") and Principle V ("every attempt ends
in a recorded final outcome"). Both are justified in plan.md Complexity Tracking, as the constitution's Governance
allows. They are today's behaviour moved as is, and feature 008 closes them.

The other principles were checked and pass:

- **II**: the generated model is used and the hand-written DTO deleted; the contract documents the 502; the version is
  pinned before release.
- **III**: nothing is stored.
- **IV**: no personal data is stored. The ported scenarios assert that the defendant names in their fixtures never
  reach the logs (`logMustNotContain`), and the listener test asserts that the event body is not logged.
- **VI**: `caseUrn` is passed through unchanged.
- **VII**: every task is tested first; there is an integration test for the new endpoint.
- **VIII**: stated in spec FR-013 and the plan (see M1 for the deployment check).
- **IX**: the intake is off by default.
- **Architecture**: one dedicated durable subscription with a `CPPNAME` selector, `docker` profile only.

## Coverage Summary

| Requirement | Has task? | Task IDs | Notes |
|---|---|---|---|
| FR-001 | Yes | T005, T010, T012, T016 | |
| FR-002 | Yes | T010, T011 (scenarios 02–04), T016 | |
| FR-003 | Yes | T009, T011 (12, 13), T015 | |
| FR-004 | Yes | T007, T009, T011 (05, 06, 18), T013, T015 | |
| FR-005 | Yes | T009, T011 (19–21), T015 | |
| FR-006 | Yes | T009, T011 (07–09), T015 | |
| FR-007 | Yes | T008, T011, T014, T015 | |
| FR-008 | Yes | T007, T011 (10, 11), T013 | |
| FR-009 | Yes | T011 (10, 14), T018, T019 | |
| FR-010 | Yes | T018 | |
| FR-011 | Yes | T008, T011 (16, 17), T012, T038 | |
| FR-012 | Yes | T021–T027 | |
| FR-013 | Yes | T027, T031 | |
| FR-014 | Yes | T033, T034 | |
| FR-015 | Yes | T005, T016, T028 | |
| FR-016 | Yes | T029, T031, T032 | |
| SC-001 | Yes | T011 | |
| SC-002 | Yes | T011, T018, T019 | |
| SC-003 | Yes | T029, T031, T032 | |
| SC-004 | Yes | T033, T034 | |
| SC-005 | Yes | T023, T036 | |

**Tasks not linked to a requirement** (expected): T001, T002, T020, T030, T031, T035, T037.

## Metrics

- Requirements: 16 FR + 5 SC = 21
- Tasks: 38
- Coverage: 100%
- Run 1: Ambiguities 0 · Duplications 1 (L5) · Critical 0 · High 1 · Medium 3 · Low 5
- Run 2: Critical 0 · High 0 · Medium 0 · Low 0 open (L5 accepted)

## Next actions

1. Done: `team/CCT-1222` checked out (workflow), `team/CCT-1222-V2` (gateway, contract).
2. T001: export the implementation-plan HTML artifact, then `/speckit-implement` from T002.

## Update 2026-12-21 (after run 2)

Developer review added the deployment side: T031, T032 and T034 now name the `cpp-aks-deploy` files and values;
new external prerequisite P-1 (the workflow is not yet deployed to SIT) blocks the SIT switch-over and gateway PR B;
T037 lists the connect-timeout difference (research R4); T001's artifact is numbered 009. No requirement or task ID
changed; coverage unchanged.

## Run 3 (2026-12-21, after the deployment update)

Checked against the gateway (`c2d908c`, unchanged), the workflow (`team/CCT-1222`, `0e05bcd`) and the contract
(`0d071ec`; since draft `0d0af98` only tests added). **READY**: 0 critical, 0 high.

| ID | Severity | Finding | Resolution |
|----|----------|---------|------------|
| I1 | MEDIUM | spec Edge Cases said both intakes on would send twice; R2 says the broker refuses the second connection | **Resolved**: spec edge case aligned with R2 (one live broker; several → switch-over order) |
| U1 | MEDIUM | SIT switch-over and PR B depend on P-1 (workflow not in SIT), not stated in the spec | **Resolved**: spec Assumptions name P-1; 007 complete for STE, FR-014/SC-004 after P-1 |
| L1 | LOW | Gateway listener path logs one extra line on a failed send once `confirmHearing` throws | **Resolved**: research R7 and T026 list it for gateway PR A |
| L2 | LOW | Image-tag mechanism in `helmsman_vars/ste.env` unclear (lines commented); `cpp-aks-deploy` not fetched | Open: confirm before T031 |
| L3 | LOW | T001 names a skill folder absent from the checkout | Accepted: artifact made in the existing plans' format |
| L5 | LOW | T011/T019 overlap | Accepted (run 1) |

Also: T016 now says to set `autoStartup` after `configurer.configure(...)`.

## Run 4 (2026-12-21, after the developer's decision: one gateway PR)

Scope: spec FR-014, US4 scenario 3 and Assumptions; plan summary, source tree and delivery; research R7, R11; tasks
T021, T024–T026, T031–T034 and the dependencies; quickstart §1, §3–§5; the subscription contract. Checked against
the gateway working tree after the clean-up and `cpp-aks-deploy` (STE values only). **READY**: 0 critical, 0 high.

| ID | Severity | Finding | Resolution |
|----|----------|---------|------------|
| D1 | MEDIUM | SIT runs the gateway release branch with the listener on; removing SIT's gateway values would stop it starting | **Resolved**: only STE values change; SIT's stay until this version is released there with the workflow (spec Assumptions, R11 step 5, T034) |
| D2 | LOW | Old STE events wait in the subscription between the new gateway and the workflow intake | **Accepted** by the developer (test events); quickstart §3 gives the purge option |
| D3 | LOW | US4 "Independent Test" still describes a listener-off / intake-on switch | **Accepted**: the guarantee (one consumer, shared subscription) is unchanged; deploying the gateway version without the listener is that switch |

Coverage unchanged (16/16 FR); FR-014 and SC-004 now complete in this feature (T033, T034).

## Run 5 (2026-12-21, consistency review after the one-PR change)

Specs against code, and the four contexts against each other. **READY**: 0 critical, 0 high.

Cross-context checks, all consistent: subscription client id, name and selector (workflow = gateway's committed
values); topic `public.event`; endpoint path `/confirmedHearing` from the contract jar `0.0.0-0d0af98`, used by both
services; documented responses (200, 202, 400, 502) match the gateway's behaviour; workflow read 50 s > gateway 45 s;
STE workflow values carry everything the intake reads (Progression, Reference Data, gateway URL, broker, `docker`
profile, intake `"true"`); STE gateway values keep APIM only; shared gateway values and SIT values unchanged for the
release-branch gateway.

| ID | Severity | Finding | Resolution |
|----|----------|---------|------------|
| R1 | LOW | plan.md Testing named the removed `LibraClient.confirmHearing` tests | **Resolved** (later superseded: the name `confirmHearing` was kept, see the naming note) |
| R2 | LOW | Workflow `application.yaml` comment: intake on "once the gateway listener is off" | **Resolved**: "together with the gateway version that has no listener" |
| R3 | LOW | spec US4 Independent Test, the switch-over assumption and research R2 described a listener-off step | **Resolved**: switching = deploying the gateway version without the listener with the intake on |

## Run 6 (2026-12-21, edge-case test review)

Edge cases tested in both services; one defect found and fixed.

| ID | Severity | Finding | Resolution |
|----|----------|---------|------------|
| E1 | MEDIUM | A `null` entry in an event's `prosecutionCases` made the per-case catch block throw (it logs `prosecutionCase.id()`), ending the loop: the enforcement cases after it were not confirmed. Inherited from the gateway. | **Fixed**: `safeCases` skips `null` entries; unit and integration tests; spec Edge Cases updated. Only malformed events change. |

Also pinned by new tests (behaviour as in the gateway): both wrapper keys (confirmed wins); allocation flag `null`
(processed), `"true"` / `"false"` text; empty and array bodies; a `null` or non-object payload logged and the next
event handled; a case without an id; the intake's start decided only by its own flag; gateway forward: unknown field
dropped, APIM 401 → 502, empty body and null field → 400.

## Note (2026-12-21, naming)

`LibraClient.forwardConfirmedHearing` renamed back to `confirmHearing` (developer review): consistent with
`resultHearing`; the temporary second name was needed only while the listener's non-throwing method still existed.
Same behaviour; docs, PR texts and report updated; gateway build green (140 tests).

## Note (2026-12-21, intake flag removed)

Developer decision: `HEARING_CONFIRMED_INTAKE_ENABLED` removed. The intake runs with the workflow's JMS listeners
(`ARTEMIS_LISTENER_ENABLED`), as the gateway's listener did. The gateway release branch is discarded, so the gateway and
the workflow always reach an environment together. An umbrella enforcement feature flag for all CCT-1222 enforcement
logic (FR-028) is added to feature 008 (spec, plan phase 0, research R14, tasks T004–T010 since the renumbering of 2026-12-22) and delivered with the
exception handling. 007 FR-015, US4, R3, R11, data model, quickstart, tasks, contracts and PR texts updated.

## Note (2026-12-22, numbering)

The exception-handling spec folder is now `specs/008-cimd-4531-exception-handling` (was 006: `specs/006-cimd-4256-enforcer-code`
already uses that number), and the plan artifact is `docs/pipeline/artifacts/009-spec007-hearing-confirmed-to-workflow-plan.html`
(the artifact sequence is separate from the spec numbers; the name now carries the spec). All references updated.

## Note (2026-12-22, own subscription and naming)

Developer decision: the intake has its own durable subscription, `service-cp-crime-results-enforcementworkflow.hearing-confirmed`
(was the gateway's `service-cp-crime-results-enforcementgateway.hearing-allocation`, reused for a zero-loss switch-over
that is no longer needed). The gateway's old STE subscription is deleted on the broker at deployment (quickstart §4,
T032). The intake's timeouts are `HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` / `HEARING_CONFIRMED_READ_TIMEOUT_MS` (were the
gateway's generic `HTTP_CLIENT_*` names). Spec FR-016 and SC-003, research R2, the contract, data model, plan, tasks,
quickstart, README, tests and PR texts updated. Class names (`HearingAllocation…`) and the log line QA uses stay:
"hearing allocation" is Listing's term for these events.

## Note (2026-12-22, class names)

Developer decision: the copied classes follow the workflow's "hearing confirmed" naming. `HearingAllocationEventListener`
→ `HearingConfirmedEventListener` (`onHearingConfirmedEvent`), `HearingAllocationJmsConfig` → `HearingConfirmedJmsConfig`
(bean `hearingConfirmedListenerContainerFactory`), their tests likewise, and `contracts/hearing-allocation-subscription.md`
→ `contracts/hearing-confirmed-subscription.md`. The received-event log line is now `Hearing confirmed event received`.
`StartupPropertiesValidator`'s `intakeOn` is `intakeRunning`, and its startup line says
`hearingConfirmedIntake=running|stopped`. Mentions of the gateway's original classes keep their names.
