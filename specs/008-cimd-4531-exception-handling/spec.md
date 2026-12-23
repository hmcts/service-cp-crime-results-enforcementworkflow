# Feature Specification: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Feature Branch**: `008-cimd-4531-exception-handling` (spec folder only; the developer creates and manages git branches)
**Created**: 2026-12-16
**Status**: Draft, rebased on feature 007 (2026-12-22)
**Input**: User description: "CIMD-4531 Enforcement exception handling, following the plan agreed with the Tech Lead and
Architect on 16 Dec; also covers defect CIMD-4635 and the FR-017 gap of CIMD-4548/4543."

> **Rebased on feature 007 (2026-12-22).** Feature 007 moved hearing confirmed from the enforcement gateway to this
> service **as is**: the gateway's `POST /confirmedHearing` forward, the workflow intake on its own durable subscription
> (no flag of its own), and the removal of the gateway listener and its parts are done there
> ([`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/); gateway and contract merged,
> workflow PR open). This spec keeps only the exception handling of hearing confirmed (save before acknowledging,
> retries, parking, newer wins, Progression errors retried) and builds on 007's code; 007's business rules (enforcement
> case, case URN, court hearing location, date and time) do not change, except two decided on 2026-12-22: a courtroom
> lookup outage is retried instead of falling back, and an enforcement case without a case URN is parked instead of
> skipped.
>
> **Renumbered 2026-12-22: this folder was `006-cimd-4531-exception-handling`.** It became 008 because
> `specs/006-cimd-4256-enforcer-code` (merged 17 Dec) already uses 006. References in 007 and the docs say 008.
>
> **Added 2026-12-21 (developer decision): the umbrella enforcement feature flag (FR-028) is part of 008** and is
> delivered with the exception handling. 007 removed its own intake flag, so until FR-028 is done the hearing confirmed
> intake runs wherever the workflow's JMS listeners run. FR-028 is delivered first (plan delivery phase 0).

## Context

[CIMD-4531](https://hmcts.atlassian.net/browse/CIMD-4531) asks how the CCT-1222 enforcement flows behave when something
they call fails. Three documents in `specs/docs/visualize/` led to this spec:

- `CIMD-4531-exception-handling-analysis-2026-11-30.pdf`: 25 exception points across five flows.
- `CIMD-4531-exception-handling-agreed-approach-review-2026-12-11.pdf`: the approach the Tech Lead and Architect
  proposed, with four objections and four gaps.
- `CIMD-4531-exception-handling-plan-2026-12-16.pdf`: the plan after their answers to Q1–Q7 on 16 Dec. **This spec
  follows it.** The questions still open are in `CIMD-4531-exception-handling-open-questions-2026-12-16.docx`.

Two tickets are delivered by this feature:

- **[CIMD-4635](https://hmcts.atlassian.net/browse/CIMD-4635)** (defect): when the enforcement gateway answered
  `502 LIBRA_CALL_FAILED` "(no response)", the hearing result was recorded as failed, the job was deleted, and nothing
  could retry it. A retry would not have resent it anyway, because its offences stayed marked as sent.
- **FR-017 of [CIMD-4548](https://hmcts.atlassian.net/browse/CIMD-4548)/[CIMD-4543](https://hmcts.atlassian.net/browse/CIMD-4543)**
  (team email, spec 005): spec 005 retries each step, but after the last retry the job ends and recovery is a "manual
  re-trigger" that does not exist. Spec 005 left automatic retry "to a separate story": this one.

### Decisions this spec is built on (Tech Lead and Architect, 16 Dec)

| # | Decision |
|---|----------|
| Q1 | Hearing confirmed keeps its state, retries and parked jobs in this service (the workflow). The enforcement gateway only forwards calls to Libra. |
| Q2 | Every call to Libra is three short steps, each saved on its own: record "sending", make the call with nothing held open, record "sent" or "errored". |
| Q3 | Failures are sorted into three kinds: **not delivered** (retried), **rejected** (parked at once), **outcome unknown** (parked at once, never resent automatically). |
| Q4 | After the last retry, follow the staging enforcement pattern: save the status and error code, and keep the same job in the jobs table with a start date far in the future (1 Jan 2050). Support (AMS) brings the start date forward to run it again. No automatic replay. |
| Q5 | Retry intervals: 5, 10 and 20 s for hearing confirmed and for publishing GOB data; 10, 60 and 300 s for processing a hearing result (results may not be ready yet). Configurable. |
| Q6 | In scope: hearing resulted, hearing confirmed, the team email (CIMD-4548/4543), held NOWs (4A), the Function App's retry (3A). Out of scope: case creation (Flow 1), a separate ticket. |
| Q7 | When processing or publishing for a share is parked, a failure event lets hearing-nows mark that share's held NOWs as failed. It may follow in a later phase. |

## Terms

- **Flow**: one of the enforcement flows this feature covers: *hearing resulted* (processing a share, then publishing
  its GOB data), *hearing confirmed* (telling Libra a hearing is listed), *team email* (spec 005).
- **Task**: one step of a flow that runs as a job: processing a share (*Task 1*), publishing GOB data (*Task 2*),
  confirming a hearing, each step of the team email.
- **Not delivered**: Libra certainly did not get the request (the connection failed, Libra or its API gateway answered
  429, 503 or another 5xx before handling it).
- **Rejected**: Libra got the request and refused it (400, 422): sending it again unchanged cannot succeed.
- **Outcome unknown**: we cannot tell whether Libra got and processed the request (the reply timed out, or the service
  stopped during the call).
- **Errored**: the record of a call that ended in a failure. In the stored data this is `NOT_DELIVERED` or `FAILED`
  for a share's submission and `PARKED` for a hearing confirmation, each with its failure kind.
- **Parked job**: a job kept in the jobs table with a start date of 1 Jan 2050, so it never runs by itself; AMS
  restarts it by bringing the start date forward.
- **AMS**: the application support team that handles parked jobs.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A hearing result reaches GOB despite a short Libra outage (Priority: P1)

A court shares results for an enforcement case. The enforcement gateway cannot reach Libra for a few minutes. The share
is retried and reaches GOB on its own; nobody has to do anything. This is CIMD-4635.

**Why this priority**: Today such a share is lost for good, with no way to send it again. It is the defect QA raised, and
the most common failure (network or Libra outages).

**Independent Test**: Make the gateway answer "not delivered" for the first call and succeed on the next; the share is
sent once, recorded as sent, and its GOB data is published.

**Acceptance Scenarios**:

1. **Given** a share whose send to Libra is not delivered, **When** the first retry after 10 s succeeds, **Then** the
   share is recorded as sent, its GOB data is published, and Libra received it exactly once.
2. **Given** a share whose send is not delivered on the first attempt and both retries, **When** the last retry fails,
   **Then** the share shows a failure with an error code, and its job stays in the jobs table, parked.
3. **Given** a parked share, **When** AMS brings its job's start date forward, **Then** the job runs again and sends
   the offences that have not reached GOB.
4. **Given** a share whose send times out (outcome unknown), **When** the timeout happens, **Then** the share is not
   sent again automatically; it is parked at once with an "outcome unknown" code.
5. **Given** a share Libra rejects (400 or 422), **When** the rejection arrives, **Then** it is parked at once with
   Libra's error code, with no retries.
6. **Given** any of the above, **When** the job data, logs and error fields are inspected, **Then** they hold ids and
   codes only, no payload and no personal data.

---

### User Story 2 - Every failure that needs a person is visible and can be restarted (Priority: P1)

Whatever the flow, a failure that retries cannot fix ends the same way: the status and error code are saved where AMS
can read them, the job is parked, AMS is alerted, and AMS restarts it once the cause is fixed.

**Why this priority**: The agreed end state for every flow (Q4). Without it, failures are either lost (the job ends) or
invisible (a parked job nobody knows about).

**Independent Test**: Force a task of each flow to fail permanently; each one ends with a readable status and code, a
parked job, and an alert; bringing the job forward runs it again.

**Acceptance Scenarios**:

1. **Given** a task that still fails after its last retry, **When** it ends, **Then** its status and error code are
   saved, the same job stays in the jobs table with a start date of 1 Jan 2050, and an alert is raised.
2. **Given** a parked job, **When** AMS brings its start date forward, **Then** the task runs again with at least one
   attempt, and is parked again if it fails again.
3. **Given** a restarted job, **When** part of its work had already reached GOB or Libra, **Then** that part is not
   sent again.
4. **Given** the automatic replay schedule built earlier and never used, **When** this feature is delivered, **Then**
   it no longer exists, and nothing relies on it.

---

### User Story 3 - Hearing confirmations reach Libra reliably (Priority: P2)

Listing confirms a hearing for an enforcement case. Libra is told about it, even if Libra, the gateway or Progression is
briefly unavailable, and an older confirmation never overwrites a newer one.

**Why this priority**: Today a failed confirmation is only logged and the message is acknowledged anyway: it is lost.
It is P2 because it is larger work than the team email; feature 007 already moved the flow to this service (Q1).

**Independent Test**: Confirm a hearing while Libra is unreachable, then reachable; Libra gets the confirmation once.
Send an older confirmation for the same case and hearing after a newer one; Libra keeps the newer one.

**Acceptance Scenarios**:

1. **Given** a hearing-confirmed message, **When** it arrives, **Then** it is saved before the message is acknowledged.
2. **Given** a confirmation that is not delivered, **When** it fails, **Then** it is retried after 5, 10 and 20 s, then
   parked if it still fails.
3. **Given** Progression cannot be reached to check whether the case is an enforcement case, **When** the check fails,
   **Then** the confirmation is retried, not dropped as "not an enforcement case".
4. **Given** a pending or parked confirmation for a case and hearing, **When** a newer confirmation for the same case
   and hearing arrives, **Then** the newer one replaces it; **and when** an older one arrives, **then** it is dropped.
5. **Given** the service stops while a confirmation is being sent, **When** it restarts, **Then** the confirmation is
   marked "outcome unknown" and parked, not left in "sending".

---

### User Story 4 - A failed team email can be restarted (Priority: P2)

The team email (spec 005) fails for good after its retries, for example because the document service is down. Today the
job ends and recovery means editing the database. Now the job is parked like every other flow, and AMS restarts it.

**Why this priority**: Closes the FR-017 gap of CIMD-4548/4543 (Q6). Smaller than story 3, and independent of it.

**Independent Test**: Make a team email step fail on every retry; the notification shows its failure state and code,
its job is parked; bringing it forward completes the email without repeating finished steps.

**Acceptance Scenarios**:

1. **Given** a team email step that still fails after its last retry, **When** it ends, **Then** the notification shows
   its failed state and error code, and the job is parked.
2. **Given** a parked team email job, **When** AMS brings it forward, **Then** only the failed step and the steps after
   it run; no duplicate email is sent.
3. **Given** the team email's inbox lookup fails, **When** it fails, **Then** it is retried and parked like any other
   step, not only logged.

---

### User Story 5 - Held NOWs show that GOB data will not come (Priority: P3)

When processing or publishing a share is parked, hearing-nows is told, so the NOWs it holds for that share are marked
failed instead of waiting for ever (Q7).

**Why this priority**: Agreed, but allowed to follow later (Q7). Needs a change in hearing-nows too.

**Independent Test**: Park Task 1 of a share; hearing-nows receives a failure event for that share's requests and marks
its held NOWs failed.

**Acceptance Scenarios**:

1. **Given** Task 1 or Task 2 of a share is parked, **When** it is parked, **Then** a failure event is published with
   the share's request ids and a reason code, and no personal data.
2. **Given** a parked share is restarted by AMS and then succeeds, **When** its GOB data is published, **Then**
   hearing-nows can complete the NOWs it marked failed.

---

### User Story 6 - A share is not lost when this service is down (Priority: P3)

The results Function App calls this service to start a hearing-resulted flow. If this service is down or busy for a
short time, the Function App's standard retries deliver the call; if it is down longer, the share's run ends failed,
visible and restartable, and is never reported as successful.

**Why this priority**: In scope (Q6, 3A). Decided on 2026-12-22 (developer decision): no change in the Function App.
Its context is shared by many features, and the enforcement call already follows that context's standard pattern:
its shared HTTP retry and the orchestrator's activity retry, plus FR-002a of feature 003 (CIMD-4530), which makes a
share whose notification finally fails end failed and restartable. This service only has to answer in a way that
pattern can act on (research R12).

**Independent Test**: With this service unavailable for a short time, the Function App's call is retried and accepted;
unavailable for longer, the share's run ends failed, and a restart after recovery is accepted once (a repeated call
gets the same answer and notification id).

**Acceptance Scenarios**:

1. **Given** this service answers 5xx or cannot be reached for a short time, **When** the Function App calls it,
   **Then** the Function App's standard retries deliver the call.
2. **Given** this service stays unavailable longer than those retries, **When** they run out, **Then** the share's run
   ends failed (FR-002a, feature 003), visible to support, and its restart after recovery is accepted once.

---

### Edge Cases

- A share's send times out, but Libra did process it: the share is parked as "outcome unknown"; AMS checks GOB before
  restarting it (until O-1 is answered, see FR-024).
- AMS restarts a parked share whose offences were sent by a later share meanwhile: those offences are not sent again.
- A reshare arrives while the first share of the hearing is parked: the reshare waits, as today (first share in
  progress), and is itself parked if the first share is not restarted in time.
- The service stops while a call is in flight, in any flow: the sweeper marks the record "outcome unknown" and parks it.
- The status cannot be saved after the last retry (database unavailable): the job is still parked, so nothing is lost.
- Reference data or the results cache is unavailable: treated as "not delivered" (retried), never as "no data".
- Reference data cannot be reached for a hearing's courtroom: the confirmation is retried, then parked; it is not sent
  with the court centre code.
- An enforcement case has no case URN in Progression: the confirmation is parked as rejected (code
  `CASE_URN_MISSING`); AMS restarts it once the case URN is in Progression.
- The gateway itself cannot be reached: "not delivered" for the workflow.
- A hearing-confirmed message for a case that is not an enforcement case: acknowledged and dropped, as today, only when
  Progression answered; never when Progression could not be reached.
- A parked job is restarted twice by mistake: the second run finds nothing left to send.
- A share's request cannot be built from CP's data (a mapping failure, e.g. a missing jail days prompt): it is parked
  at once as rejected, with the mapping reason as its code; once the data is fixed in CP, AMS restarts it and the share
  is mapped and sent again (developer decision 2026-12-22, US2).
- A hearing-confirmed message keeps failing to save (database down for long): the broker stops redelivering it after
  its limit and keeps it on its dead-letter queue; AMS replays it from there once the database is back (FR-019).

## Requirements *(mandatory)*

### Functional Requirements

**Failure kinds (all flows)**

- **FR-001**: Every call to Libra MUST end in one of: sent, not delivered, rejected, outcome unknown.
- **FR-002**: The enforcement gateway MUST tell the caller which of the three failure kinds happened, with a distinct
  answer for each, instead of one answer for every failure (CIMD-4635). A connection that could not be opened is "not
  delivered"; a reply that did not arrive in time is "outcome unknown".
- **FR-003**: Lookups the flows depend on (Progression, reference data, the results cache) MUST report "unavailable"
  separately from "not found", so an outage is retried instead of being treated as missing data. For hearing confirmed,
  a courtroom lookup that cannot get an answer is retried; only a hearing with no room, or a room with no OU code, falls
  back to the court centre code (feature 007's rule).

**Send steps (all calls to Libra)**

- **FR-004**: Every call to Libra MUST be recorded as "sending" before it is made, and "sent" or "errored" after it, each
  saved on its own; nothing is held open during the call (Q2).
- **FR-005**: A record left in "sending" for longer than the stale threshold MUST be marked "errored, outcome unknown",
  and its job parked, with the same alert as any other parked job, even when the service instance that held the job
  has stopped.

**Retries**

- **FR-006**: A "not delivered" failure, or an unavailable lookup, MUST be retried: after 5, 10 and 20 s for hearing
  confirmed and for publishing GOB data; after 10, 60 and 300 s for processing a share; after spec 005's intervals for
  the team email. The intervals MUST be configurable.
- **FR-007**: A "rejected" or "outcome unknown" failure MUST NOT be retried automatically; the job is parked at once.
- **FR-008**: When a share's send is "not delivered", its offences MUST be released, so the retry sends them again
  (CIMD-4635). Offences that reached GOB MUST stay recorded as sent.

**Parking (Q4)**

- **FR-009**: When a task still fails after its last retry, or fails in a way that is not retried, its status and error
  code MUST be saved, and the same job MUST stay in the jobs table with its start date set to 1 Jan 2050.
- **FR-010**: A parked job MUST run again when its start date is brought forward, with at least one attempt, and MUST be
  parked again if it fails again.
- **FR-011**: A restarted job MUST NOT resend anything that already reached GOB or Libra, nor repeat a team email step
  that completed.
- **FR-012**: If the status cannot be saved when a job is parked, the job MUST still be parked.
- **FR-013**: The automatic replay schedule built in feature 003 (a next replay time and a replay count that nothing
  reads) MUST be removed.
- **FR-014**: How AMS is alerted about parked jobs, and how AMS restarts one in production, MUST follow
  [NEEDS CLARIFICATION: O-3 — who in AMS is alerted and through what; who owns the runbook; whether AMS restarts a job
  with a database update (as in staging enforcement) or through an endpoint this service provides].

**Hearing resulted (Task 1, Task 2)**

- **FR-015**: Task 1 (process a share) and Task 2 (publish its GOB data) MUST follow FR-004 to FR-012.
- **FR-016**: The CIMD-4635 acceptance scenarios (User Story 1) MUST pass.
- **FR-017**: When Task 1 or Task 2 of a share is parked, a failure event MUST be published with the share's request ids
  and a reason code, so hearing-nows can mark its held NOWs failed (Q7). Delivery timing:
  [NEEDS CLARIFICATION: T3 — is the failure event needed in the first release, or can it follow in a later one?].

**Hearing confirmed (Q1)**

- **FR-018**: This service MUST keep one record per case and hearing for the hearing-confirmed messages it receives, and
  send the confirmation to Libra through the gateway; the gateway MUST only forward the call. (Receiving the messages
  here and the gateway's forward were delivered by feature 007, with its business rules unchanged; this feature
  changes two of them (FR-003, Edge Cases) and adds the record.)
- **FR-019**: A hearing-confirmed message MUST be saved before it is acknowledged. A message that cannot be read is
  acknowledged and logged, as today; a message that cannot be saved is redelivered a limited number of times (the
  broker's limit), after which it stays on the broker's dead-letter queue for AMS, never lost silently and never in an
  endless loop.
- **FR-020**: A Progression lookup that fails MUST be retried, never treated as "not an enforcement case".
- **FR-021**: A newer confirmation for the same case and hearing MUST replace a pending or parked one; an older one MUST
  be dropped.
- **FR-027**: The enforcement gateway's confirmed-hearing endpoint changes Libra's view of a hearing, so it MUST accept
  requests only from this service and MUST NOT be reachable from outside the platform's internal network. It uses the
  same mechanism as the hearing-resulted endpoint: network isolation (no public ingress), set in the gateway's
  deployment values. Token-based service-to-service authentication stays the later step already agreed for the
  hearing-resulted endpoint (spec 001, FR-018), owned by the Tech Lead (constitution VIII). Delivered by feature 007
  (its FR-013); this feature keeps it when it changes the endpoint's answers.

**Team email (CIMD-4548/4543 FR-017)**

- **FR-022**: A team email step that still fails after its last retry MUST be parked (FR-009), and restarting it MUST run
  only the failed step and those after it.
- **FR-023**: A failed inbox lookup MUST be retried, then parked. A wait for the document service or GOV.UK Notify MUST
  have a time limit; when it is passed, the step MUST be parked (with an "outcome unknown" code for the email, since
  Notify may have sent it). A failure here MUST never end in only a log line.

**Duplicates at Libra**

- **FR-024**: An "outcome unknown" failure MUST NOT be resent automatically while it is not known whether Libra ignores a
  repeated request. [NEEDS CLARIFICATION: O-1 — does Libra (CGI) ignore a repeated hearingResulted or confirmedHearing
  request? If it does, "outcome unknown" may be retried like "not delivered", and AMS need not check GOB before a
  restart.]

**Umbrella enforcement feature flag (added 2026-12-21, developer decision)**

- **FR-028**: One feature flag MUST switch all CCT-1222 enforcement logic in this service and the enforcement gateway
  on or off, so both can be deployed (up to production) with enforcement disabled until go-live. Off is the default.
  When off:
  - this service MUST NOT consume public events for enforcement: the hearing confirmed intake and its public event
    listener (results and document generator events) do not start, so no durable subscription is created or used;
  - this service MUST NOT accept enforcement work from the Function App (`POST /enforcement-notifications`), start
    enforcement jobs, call the gateway, publish the GOB data event or send the team email;
  - the enforcement gateway MUST NOT forward anything to Libra (`/hearingResulted`, `/confirmedHearing`).

  The flag is read at startup and its state appears in the startup line. [NEEDS CLARIFICATION: O-5 — the answers while
  off (which status the notification endpoint and the gateway give, and whether the Function App should then retry),
  whether the flag also covers the other CCT-1222 contexts (hearing-nows, the results-processing Function App) or each
  has its own, and whether a platform feature-toggle service should be used instead of an environment variable.]

**Logging and correlation (CPP logging standard)**

- **FR-029**: Every log line written while a job runs or a hearing-confirmed message is handled MUST carry the flow
  record id and, for a job, its task name in its log context, so AMS can follow one share, confirmation or team email
  across retries, parks and restarts. For a hearing-confirmed message, which can cover several cases, the ids are the
  hearing id and the message id; each case's record id appears once its job runs. Calls to other services keep
  carrying the trace context.

**Data protection**

- **FR-025**: Job data, logs, status and error fields MUST hold ids and codes only: no payload, no personal data, no free
  text from Libra or from an exception message.

**Function App (3A)**

- **FR-026**: This service MUST keep answering the Function App with 202, 400, 403, 409 or 503 as today, and a repeated
  call MUST get the same answer (202 with the same notification id), so the Function App's standard retries and a
  restart of a failed run are safe. The Function App is not changed (developer decision 2026-12-22, research R12).

### Key Entities

- **Delivery record**: one per call to Libra (a share's submission, a hearing confirmation): its state (sending, sent,
  errored), failure kind and error code, and when each changed. No payload text beyond what is already stored today.
- **Flow status**: the state each flow already keeps (a share's notification, a team email notification) and the new
  hearing confirmation record: what AMS reads to see why a job is parked.
- **Hearing confirmation**: new; one per case and hearing, holding the latest confirmation to send and its state.
- **Parked job**: an existing job in the jobs table whose start date is 1 Jan 2050; it holds ids only.
- **Failure event**: published when a share's processing or publishing is parked: the share's request ids and a reason
  code.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: No share, hearing confirmation or team email is lost: 100% of failures end either sent or parked with a
  status and an error code that AMS can read.
- **SC-002**: A Libra or gateway outage shorter than the retry window (about 6 minutes for a share, 35 s for a hearing
  confirmation) needs no action from anyone; the request reaches Libra once.
- **SC-003**: No request that Libra rejected, or whose outcome is unknown, is sent again without a person deciding to.
- **SC-004**: AMS can restart any parked job without changing its data, and a restarted job never duplicates a send or
  an email.
- **SC-005**: An older hearing confirmation never replaces a newer one at Libra.
- **SC-006**: Zero personal data or payload text in job data, logs, status or error fields, checked by the integration
  tests.
- **SC-007**: Every failure kind of every flow in scope has at least one integration test, and the integration suite
  stays green (CLAUDE.md).

## Assumptions

- **Staging enforcement pattern (O-2)**: Q4 is read from the staging enforcement code (`SubmitToGobTask`, `GobService`,
  `AbstractExecutableTask`): on failure it saves its status and error and reschedules the same job to 1 Jan 2050; support
  brings the start date forward. This feature adds the agreed retries before parking and stores codes only. To be
  confirmed by the Tech Lead.
- **Gateway answers (O-4)**: proposed 503 `LIBRA_NOT_DELIVERED`, 504 `LIBRA_OUTCOME_UNKNOWN`, 422 `LIBRA_REJECTED`
  (with Libra's own error code). The final values are agreed with the gateway work in planning.
- **Restart attempts (T2)**: a parked job keeps one attempt; a restart runs once and is parked again if it fails.
- **Until O-1 is answered**: an "outcome unknown" failure is parked, and AMS checks GOB before restarting it.
- The existing protections stay: one submission per share and offence (GOB never gets the same share twice), the stale
  "sending" sweeper, staged timeouts (API gateway < enforcement gateway < workflow), a reshare waiting for its first
  share, and the gateway's hearing-resulted contract.
- The jobs table and job scheduler (cp-task-manager) this service already uses also run the hearing-confirmed jobs; no
  new database is added to the gateway (Q1).
- Hearing confirmed builds on feature 007: its listener, its own durable subscription and selector, its Progression
  and courtroom lookups and their timeouts stay; the decision rules move into the retried task unchanged, except the
  two decided on 2026-12-22 (FR-003; Edge Cases).
- Case creation (Flow 1) is out of scope and tracked in a separate ticket.
- The Function App is not changed (FR-026, story 6): its standard retry pattern and feature 003's FR-002a are kept
  (research R12).
- The hearing-nows side of the failure event (story 5) is a change in hearing-nows; this feature defines and publishes
  the event.
- The workflow's TEMP DIAGNOSTICS logging is removed before this reaches main; FR-025 applies to the code that stays.
- **Retention (O-6)**: how long hearing confirmation records and parked jobs are kept is not yet defined (HMCTS data
  protection requires it). Until it is answered they are kept, like the workflow's other enforcement records.
- **ADRs**: the parking and restart mechanism (O-3) and the umbrella flag mechanism (O-5) are recorded as Proposed ADRs
  before code starts (HMCTS standards: data-handling decisions and managed-service deviations need an ADR).
- **Umbrella feature flag (FR-028, O-5 interim)**: an environment variable per service, proposed `ENFORCEMENT_ENABLED`
  (`cp.enforcement.enabled`), default `false`, set to `true` in STE (and later environments at go-live) in
  `cpp-aks-deploy`. While off, the notification endpoint answers 503 so nothing is accepted and the gateway answers 503
  without calling Libra, until O-5 decides otherwise. Events published while the flag is off are not consumed (the
  subscription is not used); a subscription that already exists keeps them until the flag is turned on.
