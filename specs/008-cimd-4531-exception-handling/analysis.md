# Specification Analysis Report: 008 Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Run 2**: 2026-12-17, `/speckit-analyze` over `spec.md` (27 FR, 7 SC), `plan.md`, `tasks.md` (81 tasks), with
`research.md`, `data-model.md`, `contracts/` and constitution **1.2.2**.
**Result (run 2)**: **READY for `/speckit-implement`** (superseded: run 3 is due after the 2026-12-22 review). There are no CRITICAL or HIGH findings. T001 (the plan HTML artifact)
still comes before any code.

> **Rebased on feature 007 (2026-12-22).** The spec, plan, research, contracts, quickstart and tasks were corrected
> after feature 007 (see "Review 2026-12-22" at the end). Tasks were renumbered: the task IDs in runs 1–2 below are
> the old ones. Run `/speckit-analyze` again before `/speckit-implement`.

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

## Review 2026-12-22 (after feature 007; corrections made, run 3 to follow)

| # | Issue | Correction |
|---|---|---|
| 1 | Every document said "on hold until 007, then regenerate"; 007 is implemented (gateway and contract merged, workflow PR open) | Banners replaced by a "rebased on feature 007" note; spec status "Draft" |
| 2 | R8, the intake contract and T064 widened `PublicEventLoggingListener`'s selector and said a second client id fails; 007 runs its own subscription and client id (`HearingConfirmedEventListener`, `HearingConfirmedJmsConfig`) | Intake builds on 007's listener; no selector change, no new subscription; plan's Architecture row updated |
| 3 | Tasks created what 007 already delivered: `ConfirmedHearingController` (007: `EnforcementHearingController.postConfirmedHearing`), the `/confirmedHearing` IT, the gateway listener removal (old T058, T074), `confirmHearing` in the workflow client | Old T058 and T074 removed; T056, T057, T064, T066, T067, T070, T071 change 007's code instead |
| 4 | The Progression case lookup was a new `ProgressionClient` method with 5 s/10 s timeouts and `PROGRESSION_QUERY_BASE_URL`; 007 copied `ProsecutionCaseClient` (`cp.progression.*`, 10 s/10 s) | T058/T066 change `ProsecutionCaseClient`; R6, R13 and quickstart §1 corrected |
| 5 | The task reused `EnforcementCaseSelector`/`CourtHearingLocationResolver`, unlike the rules 007 moved unchanged | T060/T071 keep 007's `EnforcementHearingConfirmationService` rules; 007's 21 scenarios keep passing (T063) |
| 6 | Scenario folders 63–69 clash with feature 006's `63-bwtd-enforcer-code-resolved-via-fixed-list` | Renumbered 64–70 |
| 7 | The umbrella flag phase (FR-028, plan phase 0) was last in tasks.md | Moved to Phase 2; all tasks renumbered T001–T086 in execution order |
| 8 | `/confirmedHearing` responses, R2 facts and the gateway contract described the pre-007 gateway (501, `false`) | Now 200, 202, 400, 502 and "throws `LibraCallException`" (007) |
| 9 | Stale details: branch `dev/CIMD-4668`, plan artifact name, quickstart cut-over steps, "intake flag" in T059 and the US3 checkpoint, checklist marker count (3 → 4) | Corrected |

## Run 3: 2026-12-22, after the rebase on feature 007

`/speckit-analyze` over spec.md (28 FR, 7 SC), plan.md, tasks.md (86 tasks), research, data-model, contracts and
constitution 1.2.2. Found 0 CRITICAL, 1 HIGH, 3 MEDIUM, 6 LOW. The HIGH and MEDIUM findings were fixed the same day
(developer chose option A for I1 and U1); run 4 is due to confirm.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| I1 | HIGH | Tasks kept 007's "courtroom lookup fails → court centre code", against FR-003 (an outage is retried) | **Resolved (option A).** An outage of `CourtroomOuCodeClient` throws `ReferenceDataUnavailableException`, retried then parked; no room or no mapping still falls back. FR-003, Edge Cases, R6, R8, plan source tree, T058, T060, T063, T066, T071. |
| U1 | MEDIUM | No outcome defined for an enforcement case with no case URN (007 skips it) | **Resolved (option A).** Parked at once as `REJECTED`, code `CASE_URN_MISSING`; AMS restarts once the URN is in Progression. Edge Cases, R8, data-model §4, contracts/parked-job.md, T060, T063, T071. |
| I2 | MEDIUM | The flag phase changes 007's code but only US3 was said to depend on 007; the startup check ignored the flag | **Resolved.** Dependencies: all of 008 builds on 007's workflow PR. T006: intake runs only with the flag on (no `PROGRESSION_CJSCPPUID` needed when off; `hearingConfirmedIntake=stopped`); T004 asserts it. Plan phase 0 row. |
| I3 | MEDIUM | FR-023 said a wait ends "retried, then parked"; R9 and T050 park at once on a timeout | **Resolved.** FR-023 reworded: inbox lookup retried then parked; a wait has a limit and is parked when it is passed. |
| C1 | LOW | FR-014 alert rule blocked on O-3 (T081) | Accepted (Principle IX). |
| A1 | LOW | Four `[NEEDS CLARIFICATION]` markers (O-1, O-3, T3, O-5) | Accepted; `/speckit-clarify` when answered. |
| I4 | LOW | 503 while the flag is off would make the Function App retry (FR-026 vs FR-028) | Open, part of O-5 (T010). |
| L1 | LOW | T019 names `LibraClientTest`; the gateway's `resultHearing` tests are in `LibraClientResultHearingTest` | Resolved in run 4's fixes. |
| L2 | LOW | "quickstart §4 steps 1–3" for the MVP now includes the team email | Resolved in run 4's fixes. |
| L3 | LOW | T071 does not say `CONFIRM_HEARING` falls under T006's job guard | Resolved in run 4's fixes. |

## Run 4: 2026-12-22, after the run-3 fixes

All run-3 fixes were found in place and consistent. Found 0 CRITICAL, 1 HIGH, 1 MEDIUM, and the LOW items carried
over. All but the accepted ones were fixed the same day; run 5 is due to confirm.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| I5 | HIGH | T063 and the plan said feature 007's 21 hearing-confirmed scenarios "keep passing", but 008 changes the outcome of 5 of them (10, 14, 17, 18, 21) and runs the flow through a job | **Resolved.** T063 and plan Testing: 16 keep their expectations (16 also asserts parked `REJECTED`); 5 get new expectations and names (`10-progression-failure-retried-other-cases-sent`, `14-apim-5xx-retried-then-parked`, `17-progression-error-retried-body-not-logged`, `18-enforcement-case-without-case-urn-parked`, `21-reference-data-failure-retried-then-parked`), stated as a change of required behaviour, not a weakened test; the runner waits for the jobs. |
| D1 | MEDIUM | Spec banner, Assumptions, T060 and T071 still said 007's rules are "unchanged" after the two run-3 decisions | **Resolved.** Each now says "unchanged, except the two decided on 2026-12-22"; tasks banner notes them. |
| L1–L3 | LOW | Carried from run 3 | **Resolved**: T019 names `LibraClientResultHearingTest`; MVP references exclude step 3's team email part; T071 registers `CONFIRM_HEARING` under T006's guard and T004 asserts it. |
| C1, A1, I4 | LOW | Alert rule blocked on O-3; four accepted markers; 503 while off vs Function App retry | Accepted / part of O-5 (T010). |

## Run 5: 2026-12-22, after the run-4 fixes

**Result: READY for `/speckit-implement`.** All run-4 fixes were found in place and consistent. 0 CRITICAL, 0 HIGH,
0 MEDIUM; 5 LOW, of which the 2 wording items were fixed the same day and 3 are accepted.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| L4 | LOW | Parallel Examples still named `LibraClientTest` for T019 | **Resolved.** Now `LibraClientResultHearingTest`. |
| L5 | LOW | FR-018 said 007's rules are unchanged without the two 2026-12-22 changes | **Resolved.** FR-018 now says this feature changes two of them (FR-003, Edge Cases). |
| C1 | LOW | FR-014 alert rule blocked on O-3 (T081) | Accepted (Principle IX). |
| A1 | LOW | Four `[NEEDS CLARIFICATION]` markers (O-1, O-3, T3, O-5) | Accepted; `/speckit-clarify` when answered. |
| I4 | LOW | 503 while the flag is off would make the Function App retry (FR-026 vs FR-028) | Part of O-5 (T010). |

Metrics: 35 requirements (28 FR, 7 SC), 86 tasks, 100% coverage (FR-014 partial, accepted), 0 duplications.
Next: T001 (plan artifact `docs/pipeline/artifacts/010-spec008-cimd-4531-exception-handling-plan.html`) before any code;
implementation builds on a branch that contains feature 007's workflow PR, starting with Phase 2 (umbrella flag).

## Best-practice and CPP rules review: 2026-12-22 (after run 5)

Reviewed against the HMCTS/CPP context the SDLC pack defines (`hmcts-standards.md`, `logging-standards.md`,
`azure-cloud-native.md`, the review-checklist overlay; read from the copies in sibling CPP repositories, as this repo
has no `context/` folder) and against common practice for retries, idempotency and messaging. Improvements were
folded into existing tasks, so no task was added or renumbered.

| # | Area | Gap | Improvement |
|---|---|---|---|
| B1 | CPP logging standard (MDC) | Job runs and JMS messages logged no correlating id; the standard requires domain ids in the MDC | FR-029, research R15, `JobLogContext` (T011, T015), asserted in T063 |
| B2 | CPP logging levels | Level of retried failures and parks not stated; the standard puts "retries exhausted" under `WARN` | R10: retried failure `WARN`, park `ERROR` (needs a person), with the reason; contract parked-job |
| B3 | Alerting on state | Only a counter, which restarts at 0 with the pod | Gauge `enforcement_jobs_parked{flow}` from the jobs table (R10, T011, T015, T043, contract) |
| B4 | Poison messages | Save-first rethrows, but redelivery limits and the dead-letter path were not stated; STE sets no explicit limits | FR-019 extended, R16, T063, T070 (unreadable events stay acknowledged), T080 (check broker limits), quickstart §6 step 5, spec edge case |
| B5 | Dual write | The failure event was published straight from the park path: lost if the broker is down, or sent for a park whose status write fails | Transactional outbox: `PUBLISH_NOWS_DATA_FAILED` job saved with the parked status (R11, T074, T077, data-model §6) |
| B6 | HMCTS ADR rule | Restart by a production database update (data handling) and an environment-variable flag (instead of Azure App Configuration, the managed option) had no ADR | Two Proposed ADRs drafted in T001 (`006-parked-enforcement-jobs-and-restart`, `007-umbrella-enforcement-feature-flag`); R10, R14, plan |
| B7 | HMCTS data protection | No retention defined for the new `hearing_confirmation` rows and parked jobs | O-6 open point (research, spec Assumptions, data-model §4), asked in T010 |
| B8 | Retry policy | Jitter, `Retry-After` and a circuit breaker were not considered on record | R1 alternatives: considered and rejected for now, with reasons (one replica, low volume, bounded retries then park) |

Already in line, no change: classified failure kinds with no automatic resend of an unknown outcome; bounded retries
then parking; save before acknowledging; unique keys and optimistic versioning for idempotency and newer-wins; staged
timeouts; stale "sending" sweeps; ids and codes only in logs and error columns; JSON logging to stdout; an
integration test per failure kind and per changed endpoint; the implementation-plan artifact before code.

Run 6 of `/speckit-analyze` is due: 29 FR now (FR-029 added).

## Run 6: 2026-12-22, after the best-practice and CPP rules review

**Result: READY for `/speckit-implement`.** B1–B8 found consistent across all documents; ADR numbers 006 and 007 are
free. 0 CRITICAL, 0 HIGH, 2 MEDIUM and 4 open LOW were fixed the same day; 3 LOW stay accepted.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| U2 | MEDIUM | FR-029's "flow record id" was undefined for a hearing-confirmed message that covers several cases | **Resolved.** For a message: `correlationId` = the hearing id, plus `jmsMessageId`; each case's record id appears once its job runs. FR-029, R15, T015. |
| C2 | MEDIUM | Only the hearing-confirmed IT checked the log context; Task 1/2 and the team email did not | **Resolved.** T028 and T051 assert `correlationId` and `jobId` on every log line of their scenarios. |
| L6 | LOW | Unclear whether the failure event's outbox job is saved while its flag is off | **Resolved.** Saved only while `NOWS_DATA_FAILED_EVENT_ENABLED` is on (R11, T077). |
| L7 | LOW | The parked gauge would query the database on every scrape | **Resolved.** Refreshed on the sweeper's one-minute schedule and cached (R10, T015). |
| C1, A1, I4 | LOW | Alert rule waits on O-3; four accepted markers; 503 while off vs Function App retry | Accepted / part of O-5 (T010). |

Metrics: 36 requirements (29 FR, 7 SC), 86 tasks, 100% coverage (FR-014 partial, accepted), 0 duplications.
Next: T001 (plan artifact and Proposed ADRs 006 and 007) before any code.

## Run 7: 2026-12-22, after the run-6 fixes

**Result: READY for `/speckit-implement`.** Run-6 fixes found in place. 0 CRITICAL, 0 HIGH; 1 MEDIUM and 1 open LOW
were fixed the same day; 3 LOW stay accepted.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| I6 | MEDIUM | T011 and T063 still expected a `jobId` on a hearing-confirmed message's log lines, which since U2 carry the hearing id and `jmsMessageId` | **Resolved.** T011 and T063 now expect `correlationId` + `jobId` for a job run and `correlationId` (hearing id) + `jmsMessageId` for a message. |
| L8 | LOW | The plan's `JobLogContext` comment had the same simplification | **Resolved.** Comment names both cases. |
| C1, A1, I4 | LOW | Alert rule waits on O-3; four accepted markers; 503 while off vs Function App retry | Accepted / part of O-5 (T010). |

Metrics: 36 requirements (29 FR, 7 SC), 86 tasks, 100% coverage (FR-014 partial, accepted), 0 duplications.
Next: T001 (plan artifact and Proposed ADRs 006 and 007) before any code.

## Run 8: 2026-12-22, after the run-7 fixes

**Result: READY for `/speckit-implement`. No new findings.** The run-7 fixes are in place (T011, T063 and the plan's
`JobLogContext` comment match FR-029 and R15); 86 tasks, sequential, no duplicates; no placeholders; only the four
agreed `[NEEDS CLARIFICATION]` markers remain.

| ID | Severity | Summary | Resolution |
|----|----------|---------|------------|
| C1 | LOW | FR-014 alert rule waits on O-3 (T081) | Accepted (Principle IX). |
| A1 | LOW | Four `[NEEDS CLARIFICATION]` markers (O-1, O-3, T3, O-5) | Accepted; `/speckit-clarify` when answered. |
| I4 | LOW | 503 while the flag is off would make the Function App retry | Part of O-5 (T010). |

Metrics: 36 requirements (29 FR, 7 SC), 86 tasks, 100% coverage (FR-014 partial, accepted), 0 duplications,
0 CRITICAL/HIGH/MEDIUM. Further changes wait for the open answers (O-1, O-3, O-5, O-6, T3).


## Implementation review (2026-12-22, after the Polish phase)

Five independent reviews of the uncommitted changes (hearing resulted and parking; hearing confirmed; team email; flag,
held-NOWs event and hearing-nows; gateway and contract), each finding checked against the code before acting.

**Fixed**

| # | Area | Finding | Fix |
|---|---|---|---|
| RV1 | All flows | The flow's parked status committed before cp-task-manager parked the job row; if that later write failed, the job re-ran at once and was taken as a restart, which could resend an outcome-unknown request | `JobParking.parkRunningJob`: the running job's row is parked in its own transaction first (the executor holds no lock on it while the task runs); hearing confirmed uses the same order |
| RV2 | Hearing confirmed | A newer event could be left with no runnable job: job deleted or parked by the finishing run, or locked for ever by a stopped pod | The sweeper recovers a row RECEIVED for longer than the threshold whose job is gone, parked or stuck (`HearingConfirmationTasks.recover`); IT `newerDataStuckUnderAStoppedPodsLockShouldBeSentAfterTheSweep` |
| RV3 | Hearing confirmed | After a failed version-checked write the task always ran again, so a row the sweeper had parked meanwhile could be resent | The row is read again: RECEIVED runs again, PARKED stays parked, finished completes |
| RV4 | Hearing confirmed | An unreadable `_metadata.createdAt` dropped the event; a court code over 7 characters blocked the message | Falls back to the JMS timestamp; `V1.020` widens the two code columns |
| RV5 | Hearing resulted | A run finishing after the stale sweeper parked its share completed (deleted) the parked job | `afterProcessing` keeps it parked |
| RV6 | Hearing resulted | Two sweeps of one stale row both logged `PARKED` and counted it | Only the sweep that moves the row parks it |
| RV7 | Team email | `document-available` marked the row ready, then queued the jobs separately: a failure in between lost the email | One transaction (`markDocReady(id, then)`) |
| RV8 | Team email | A rejected email restarted from DISPATCH with the same address | Parked with a MATCH job; MATCH accepts `EMAIL_FAILED` + `REJECTED` |
| RV9 | Team email | Blobs were purged on SENT, so a parked upload could never be restarted | Purged once SENT and ATTACHED, by whichever finishes last |
| RV10 | Team email | A non-gateway failure during dispatch or match left the row waiting, later reported as outcome unknown | Any failure sets the row back |
| RV11 | Team email | A late `notification-sent` left a parked job counting as parked | The row's parked MATCH/DISPATCH jobs are dropped |
| RV12 | Flag | `@ConditionalOnProperty` read the flag differently from `EnforcementFlag` (`0`/`off` ran the jobs) | One `jobExecutor` bean chosen by `EnforcementFlag` |
| RV13 | Flag | The team-email wait sweeper parked waits while the replies were not consumed (flag off) | Skips while the flag is off |
| RV14 | Held NOWs | The failure event was published for a share already restarted, with the kind read after the restart cleared it | The kind is kept in the outbox job; nothing is published unless the share is still `STORED_FAILURE` |
| RV15 | Runbook | The restart SQL could match a share's job and its outbox job | `assigned_task_name = :stage` added (contract parked-job.md, ADR-006, R10) |
| RV16 | hearing-nows | A failure event after the data was kept left the NOW FAILED for good; the re-wait covered every defendant and used `LIKE` with `_` wildcards | `failWaiting` changes nothing once the data is kept (`DATA_KEPT`); the re-wait is this defendant's NOWs only, after the mismatch check, by material id, with `starts_with` |
| RV17 | Gateway | A TLS handshake failure (nothing sent) was "outcome unknown"; no real-client test of a reset after sending | Not delivered; WireMock connection-reset IT (504) |
| RV18 | Contract | `ErrorResponse` pinned nothing; the 422 text did not mention 3xx | `error` and `message` required; codes and `details` fields documented; 3xx in both 422 texts |

**Developer decisions (2026-12-22: option a for both, implemented)**

| # | Finding | Options |
|---|---|---|
| RV-D1 | The timeout budget makes APIM time out first (35 s < the gateway's 40 s), so a slow Libra surfaces as an APIM 5xx (504/500), which R2 classes as not delivered: the workflow resends it (the CIMD-4635 double send). R2's "5xx = not delivered" was agreed under Q3 and flagged for O-1 | **Decided (a)**: APIM 504 → outcome unknown, 500/502 stay not delivered until O-1 (gateway `LibraCallException.kindOfStatus`, scenario 36, IT `apim504ShouldBecome504OutcomeUnknownWithItsStatus`); (b) every 5xx → outcome unknown; (c) keep R2 and raise with CGI first |
| RV-D2 | The workflow treats any 503 as not delivered; a 503 from the mesh in front of the gateway can come after the gateway forwarded it | **Decided (a)**: 503 is not delivered only with `error` `LIBRA_NOT_DELIVERED` or `ENFORCEMENT_DISABLED` (or the mesh's "no healthy upstream"), else outcome unknown (workflow `EnforcementGatewayClient.kindOf`, both endpoints); (b) keep |

**Accepted, recorded**

- A run whose status write failed at the park (FR-012) restarts only after support sets the row's parked state
  (quickstart §6).
- `V1.015` drops columns the previous version maps: deploy with the single replica stopped first (or the flag off),
  not as a rolling update.
- A failure reply from the document service and the wait sweeper's timeouts write no FR-016 detail line (only
  `PARKED` with ids), as before for replies.
- A race in which `generation-failed` arrives while the match call is still waiting can leave two parked MATCH jobs;
  restarting both is harmless (the second finds the document requested).
- Expression indexes on `jobs.job_data` are not added (library-owned table); to revisit if parked jobs accumulate.


## Test coverage review (2026-12-22)

Line and branch coverage of every production class feature 008 added or changed (67 classes), from the full test run:
all at 100% of lines except `SubmissionStore` (97%) and `SubmissionStatus.isFinal` (unused since feature 003, not
changed here). The lines and branches not reached are defensive ones for races that cannot be produced reliably in a
test without test-only hooks in production code: a reused submission row changing between its read and its write
(`SubmissionStore.resend`/`takeOver`), an integrity violation other than the known keys, the stale sweeper losing the
row to another sweep between its read and its update, a hearing confirmation leaving RECEIVED between the sweeper's
query and its recovery.

The spec's edge cases, each mapped to a test; three had no end-to-end test and were added
(`ParkedShareRestartIntegrationTest`):

| Edge case (spec) | Test |
|---|---|
| Timeout although Libra processed it: parked as outcome unknown | Scenarios 11, 26, 65; `HearingConfirmedIntegrationTest` (504) |
| Restart of a parked share whose offences a later share sent meanwhile: not sent again | **Added**: `aRestartShouldNotResendOffencesALaterShareSentMeanwhile` |
| Reshare while the first share is parked: waits, then parked; restart of both | Scenarios 14, 31, 68 |
| The service stops mid-call, in any flow | `StaleSendingParkedIntegrationTest`, `HearingConfirmedIntegrationTest`, `ResultNotificationFlowIntegrationTest` (wait sweeper) |
| The status cannot be saved after the last retry: still parked | `JobParkingTest`, `NotificationRetriesTest`, `ConfirmHearingTaskTest`, `ResultNotificationRetriesTest` |
| Reference data or the results cache unavailable: not delivered, retried | Scenario 10, `FailureOutcomesIntegrationTest`, `ProcessNotificationTaskTest` |
| Courtroom lookup unavailable: retried, then parked, never the court centre code | Hearing-confirmed scenario 21, `HearingConfirmedIntegrationTest` |
| Enforcement case without a case URN: parked as rejected | Hearing-confirmed scenario 18 |
| The gateway cannot be reached: not delivered | `EnforcementGatewayClientTest`, `StaleSendingParkedIntegrationTest` (503 gateway body) |
| Not an enforcement case only when Progression answered | Hearing-confirmed scenarios 05, 10, 11, 17 |
| A parked job restarted twice by mistake: nothing sent twice | **Added**: `aParkedJobRestartedTwiceByMistakeShouldBeSentOnce` |
| A mapping failure fixed in CP and restarted: mapped and sent | **Added**: `aMappingFailureFixedInCpShouldBeSentOnceAfterARestart` |
| A hearing-confirmed message that cannot be saved: redelivered (the broker's limit, then its DLQ) | `aMessageWhoseSaveFailsShouldBeRedeliveredAndSentOnce`; the broker's limit itself is configuration (R16, open with the platform team) |

hearing-nows: the repository tests run (JDK 17); the event-processor tests and `EnforcementNowsIT` (including the review
fixes) still need the internal Artifactory (T075, T076).


## Final review before the pull requests (2026-12-22)

- `contracts/gateway-failure-responses.md` said a workflow contract test validates every stubbed gateway error body:
  it did not exist. Added: `GatewayContract.errorResponseViolations`, checked for every non-2xx stub in both scenario
  runners (hearing resulted and hearing confirmed), with the error code and message required; two scenario bodies (27,
  31) gained their `message`.
- Hearing-confirmed scenario 16 stubbed a Libra-shaped body with status 400 (the gateway's own validation status): now
  the gateway's 422 `LIBRA_REJECTED` body, still carrying the personal text that must not reach the log.
- The workflow's view in `contracts/gateway-failure-responses.md` lists the 503 rule (RV-D2) and 400/422.
- `plan.md`'s file tree shows `EnforcementHearingConfirmationService` as removed.
- No stray files; every untracked file belongs to the feature (to be added with the commits); no leftover markers in
  code. The only `TODO` in the diff is inside a Confluence export under `specs/docs/`.

### Flag switched off after on (2026-12-22, developer question)

`ENFORCEMENT_ENABLED` is read at startup, so `true` → `false` is a restart into the flag-off state, which
`EnforcementDisabledIntegrationTest` covers. Missing was the case a real environment has after `true`: durable
subscriptions already on the broker. Added `EnforcementSwitchedOffAfterOnIntegrationTest`: both subscriptions exist
(as an earlier run left them), a hearing-confirmed and a document generator event are published, and with the flag
off both stay queued, no listener runs and nothing is called. ADR-007's consequences now state the behaviour both
ways and the backlog a long switch-off leaves on the broker.

## Tech Lead review (2026-12-23)

Two regressions where a successful case was reported as failed; both confirmed and fixed.

**1. Hearing confirmation accepted by Libra, then parked as outcome unknown (`ConfirmHearingTask`).** After SENDING
(version v+1), a database failure on the SENT write threw out of `send()` into `confirm()`'s catch, which only knows
the version read before SENDING (v). Its retry write could never match the row, so the row stayed SENDING and the next
run (or the stale sweeper) parked it as `OUTCOME_UNKNOWN` / `INTERRUPTED`, although Libra had it. The same happened to
a "not delivered" answer whose RECEIVED write failed: certainly not received, yet parked as unknown. A simple version
fix would have been worse: writing RECEIVED at v+1 would resend an accepted confirmation. Fix: when the gateway has
answered but the row cannot be updated, the answer is kept in the job data with the SENDING version
(`gatewayAnsweredAtVersion`, `gatewayAnswer`) on cp-task-manager's run-again path (the only path that saves job data;
no attempt used), and the next run that finds the row SENDING at that version records it: SENT, or not delivered
(retried, parked on the last attempt). An answer for another version is ignored (a newer event and send since). The
request is now built before SENDING, so nothing between the SENDING write and the call can throw. Limit: if the
database is down long enough that the job data cannot be saved either, the next run finds SENDING without an answer and
parks it as outcome unknown, as before: never a resend. Tests: nine unit tests in `ConfirmHearingTaskTest`;
`HearingConfirmedIntegrationTest.anAcceptedConfirmationWhoseSentWriteFailsShouldEndSentNotParked` (a database trigger
refuses the first SENT write; the row ends SENT, one call, no PARKED line).

**2. Notify reply processor off while enforcement is on (`GovUkNotifyServiceBusConfig`).** The processor used
`@ConditionalOnProperty(havingValue = "true")`, which matches only the text `true`, while `EnforcementFlag` binds a
boolean (`true`, `on`, `yes`, `1`, any case). With `ENFORCEMENT_ENABLED=1` every other part of enforcement ran and
team emails were sent, but no reply was read, so each was parked after 30 minutes as `EMAIL_OUTCOME_UNKNOWN`. Fix:
`EnforcementEnabledCondition` reads the flag with the same conversion; a value that is not a boolean fails startup,
as it does in `EnforcementFlag`. Test: `EnforcementEnabledConditionTest` (the condition and the flag agree for every
spelling; absent means off). The gateway reads the flag only through its own `EnforcementFlag`: not affected.

**Same class, not changed (pre-existing, for the Tech Lead):** in the hearing-resulted flow, a database failure on the
write after GOB accepted (`recordSucceeded`) leaves the submission SENDING; the next attempt marks it failed (outcome
unknown, R19, since feature 003) and parks the notification. Never a resend, but the GOB data is not handed over until
support acts. Fixing it needs GOB's reply kept for the next run, a larger change.

### Tech Lead follow-up (2026-12-23): the two lower-severity items, fixed

**3. A failed TLS handshake read as outcome unknown (`EnforcementGatewayClient`).** The "not sent" check of both calls
(`/hearingResulted`, `/confirmedHearing`) listed connection refused, connect timeout and unknown host, but not a failed
TLS handshake, which also ends before any request byte is sent; such a call was parked as outcome unknown instead of
retried. Now one `notSent` helper for both calls includes `SSLHandshakeException`, as the gateway's own
`LibraCallException` already does. Any other TLS failure (`SSLException`) can come after sending and stays outcome
unknown. Tests: three in `EnforcementGatewayClientTest`.

**4. A stale reason in the held-NOWs failure event (`PublishNowsDataFailedTask`).** The job published while the share
was `STORED_FAILURE`, whichever park that was. A share parked, restarted and parked again at another stage or with
another kind before the first job ran was reported twice, the first time with the stale reason code and kind. Now a job
publishes only while the share's current park matches its own (stage and kind; a job queued before the kind was kept
matches on its stage only); otherwise the later park's own job reports the current reason. Tests: four in
`PublishNowsDataFailedTaskTest`; one existing test's fixture (a share parked at another stage and kind than its job)
made consistent.
