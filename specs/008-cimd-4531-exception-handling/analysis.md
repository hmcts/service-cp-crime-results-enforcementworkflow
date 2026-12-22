# Specification Analysis Report: 008 Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Run 2**: 2026-12-17, `/speckit-analyze` over `spec.md` (27 FR, 7 SC), `plan.md`, `tasks.md` (81 tasks), with
`research.md`, `data-model.md`, `contracts/` and constitution **1.2.2**.
**Result**: **READY for `/speckit-implement`** (superseded by the on-hold note below: 008 waits for 007). There are no CRITICAL or HIGH findings. T001 (the plan HTML artifact)
still comes before any code.

> **On hold (2026-12-17): moving hearing confirmed to the workflow is not part of 008.** By the developer's decision,
> the hearing-confirmed logic moves from the enforcement gateway to the workflow **as is, with no behaviour change**,
> in a separate feature first: [`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/).
> Feature 007 adds the gateway's `POST /confirmedHearing` forward, the workflow intake behind a flag, and removes the
> gateway listener and its parts. After 007 is merged in the workflow and the gateway, 008 is regenerated
> (`/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`) and delivered in its own PR. Until
> then, the hearing-confirmed parts of this folder (User Story 3, R8, data-model §4, the `/confirmedHearing` and
> intake contracts, FR-018/019/027 and their tasks) describe work that 007 takes over; only the exception handling of
> hearing confirmed (retries, parking, newer wins, Progression errors retried) stays in 008's scope.

Run 1 (same day) found 2 CRITICAL, 4 HIGH, 5 MEDIUM and 6 LOW. They were fixed as listed below. Tasks were renumbered
when 4 were added, so task IDs in this report are the new ones.

## Run 1 findings and how they were resolved

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| C1 | CRITICAL | Principle I ("upstream status and body unchanged") conflicted with the gateway's failure statuses | **Resolved.** Constitution 1.2.2 (PATCH, `/speckit-constitution`). The gateway returns Libra's successful answer unchanged. On a failure it reports the failure kind with a status defined in the contract and keeps Libra's own status and code in `details`. plan.md Constitution Check (I) updated. |
| C2 | CRITICAL | The spec did not say how `POST /confirmedHearing` is protected (Principle VIII) | **Resolved.** spec.md FR-027: callable only by this service, internal network only, no public ingress. Token authentication is a later step, owned by the Tech Lead. Plan row VIII references it. T075 checks the gateway chart's ingress. |
| H1 | HIGH | Migration numbers clashed with the delivery order (`V1.019` would arrive before `V1.018`) | **Resolved.** Renumbered in delivery order: `V1.016` notification failure kind, `V1.017` submission failure kind and attempts, `V1.018` result notification, `V1.019` hearing_confirmation. Changed in data-model.md (with a note on the rule), plan.md, T011, T025, T045 and T059. |
| H2 | HIGH | A job left stuck after a crash mid-send was never parked, so no alert | **Resolved.** R5 decision changed. The sweeper parks the share's job in the same transaction. That covers jobs whose lock is older than the threshold: it sets the 2050 start time, clears the lock, keeps one attempt and writes `PARKED` plus the counter. Changed in data-model §3, FR-005, R1 known limit, T032, T039, T055 and T066. Hearing confirmed uses the same job update. |
| H3 | HIGH | Integration tests missing for some failure kinds (SC-007) | **Resolved.** T056 adds hearing confirmed 503-until-parked-then-restarted, 422 and 504. T034 adds scenario 69 (publish fails until parked, then restarted). T044 adds team email "document service 503 until parked, then restarted". plan.md Testing updated (7 / 4 / 9 scenarios). |
| H4 | HIGH | FR-012 had no test and covered only one flow | **Resolved.** `JobParking.parkAfter` is built in Foundational (T008) with its test (T004). Every flow uses it (T028, T040, T046, T065), and its tests cover a failed status write (T041, T053). |
| M1 | MEDIUM | The plan listed a "stale sending" IT that tasks.md did not have | **Resolved.** Scenario 68 (T033). |
| M2 | MEDIUM | No personal-data log check for team email or the failure event | **Resolved.** Checks added to T044 and T068. |
| M3 | MEDIUM | No tests for `confirmHearing` mapping, `HearingConfirmedProperties`, or notification `failure_kind` | **Resolved.** New T054. T019 now asserts `failure_kind`. |
| M4 | MEDIUM | The alert rule was not a task | **Resolved.** T076, blocked until O-3 is answered. The plan's delivery phase 4 mentions it. |
| M5 | MEDIUM | US3's dependency on the gateway failure-kind task was missing | **Resolved.** US3 now depends on T022 and T024. |
| L1 | LOW | 3 `[NEEDS CLARIFICATION]` markers | **Accepted.** Allowed by Principle IX (owners and interim behaviour are in research.md). `/speckit-clarify` when the answers arrive. |
| L2 | LOW | "errored" in the spec vs the stored statuses | **Resolved.** Spec Terms now defines "Errored". |
| L3 | LOW | Plan phases and tasks phases numbered differently | **Resolved.** Each tasks phase heading names its plan delivery phase. |
| L4 | LOW | A test used a schema copy created by a later task | **Resolved.** The schema copy is now T067, before the publisher test (T068). |
| L5 | LOW | T038's wording named two classes | **Resolved.** Rewritten (now T040). |
| L6 | LOW | CLAUDE.md requires a Jira ticket per story before tests. US3 and US5 sit under CIMD-4531; the US6 ticket is not raised yet (T073). | **Open.** Needs the user's decision. A Jira write needs approval. This does not block US1 or US2 (MVP, CIMD-4635). |

## Run 2 findings

| ID | Category | Severity | Location(s) | Summary | Recommendation | Resolution |
|----|----------|----------|-------------|---------|----------------|------------|
| N1 | Style | LOW | spec.md FR-027 | FR-027 sits after FR-021 (hearing confirmed section), not at the end of the list. That is intentional: IDs are only ever added, so existing references stay valid. | None. | Accepted |
| N2 | Process | LOW | tasks T073; CLAUDE.md | L6 carried over. | Confirm before the US3 test stage that CIMD-4531 covers US3 and US5. Raise the US6 ticket when approved. | Open |

No duplication, conflict or unresolved placeholder was found. Every constitution MUST checked passes: I and VIII after
the fixes; III (the new job update touches the workflow-owned `jobs` table, with no new migration); IV (personal-data
log checks in every flow's ITs); V (timeouts in R13; the sweeper parks only after the 5 min threshold, well beyond the
50 s read timeout); VII (tests come before each implementation task).

## Coverage Summary

| Requirement | Has task? | Task IDs | Notes |
|---|---|---|---|
| FR-001 | Yes | T012, T015, T022, T024 | |
| FR-002 | Yes | T012–T014, T022–T023 | Constitution 1.2.2 |
| FR-003 | Yes | T051, T060 | Ref data, results cache and Results already throw `*UnavailableException` (R6) |
| FR-004 | Yes | T016, T026, T065 | |
| FR-005 | Yes | T032, T033, T039, T055, T066 | |
| FR-006 | Yes | T017, T028, T031, T038, T041, T053 | |
| FR-007 | Yes | T017, T019, T020, T028, T053, T056 | |
| FR-008 | Yes | T016, T026 | |
| FR-009 | Yes | T004, T005, T008, T028, T038, T046 | |
| FR-010 | Yes | T005, T029, T033, T034 | T2 interim: one attempt |
| FR-011 | Yes | T030, T037, T042, T047 | |
| FR-012 | Yes | T004, T008, T040, T041, T046, T053, T065 | |
| FR-013 | Yes | T006, T009, T010 | |
| FR-014 | Yes | T004, T036, T076 | T076 blocked by O-3 |
| FR-015 | Yes | T028, T031, T034, T038 | |
| FR-016 | Yes | T018–T020, T029 | |
| FR-017 | Yes | T067–T071 | T3 interim: last phase, behind a flag |
| FR-018 | Yes | T049, T050, T057–T065 | |
| FR-019 | Yes | T052, T056, T063, T064 | |
| FR-020 | Yes | T051, T053, T060 | |
| FR-021 | Yes | T052, T056, T063 | |
| FR-022 | Yes | T041, T042, T046, T047 | |
| FR-023 | Yes | T042, T043, T047, T048 | |
| FR-024 | Yes | T019, T056 | O-1 interim: parked, never resent |
| FR-025 | Yes | T021, T044, T056, T068 | |
| FR-026 | Yes | T072, T073 | |
| FR-027 | Yes | T050, T075 | |
| SC-001 | Yes | parking tasks, T033 | |
| SC-002 | Yes | T018, T053, T056 | 370 s and 35 s windows match Q5 |
| SC-003 | Yes | T019, T020, T053, T056 | |
| SC-004 | Yes | T029, T030, T034, T042 | |
| SC-005 | Yes | T052, T056 | |
| SC-006 | Yes | T021, T044, T056, T068 | |
| SC-007 | Yes | T018–T020, T029, T033, T034, T035, T044, T050, T056 | |

**Tasks not linked to a requirement** (expected: gates, operations, polish): T001, T003, T074, T077–T081.

## Metrics

- Requirements: 27 FR + 7 SC = 34
- Tasks: 81
- Coverage: 100% (every requirement has at least one task; FR-014's alert rule waits for O-3)
- Ambiguities: 3 (the clarification markers, allowed by Principle IX)
- Duplications: 0
- Critical: 0 · High: 0 · Medium: 0 · Low: 2

## Next actions

1. T001: export the implementation-plan HTML artifact to `docs/pipeline/artifacts/` (CLAUDE.md hard rule). Then
   `/speckit-implement` can start with the MVP (T001–T040, CIMD-4635).
2. Before the US3 test stage: decide on N2 (Jira coverage for US3, US5 and US6).
3. When O-1, O-3 or T3 are answered: `/speckit-clarify`, then T076, T067–T071 and the affected tasks.
