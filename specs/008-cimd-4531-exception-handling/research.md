# Research: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

> **On hold (2026-12-17): moving hearing confirmed to the workflow is not part of 008.** By the developer's decision,
> the hearing-confirmed logic moves from the enforcement gateway to the workflow **as is, with no behaviour change**,
> in a separate feature first: [`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/).
> Feature 007 adds the gateway's `POST /confirmedHearing` forward, the workflow intake behind a flag, and removes the
> gateway listener and its parts. After 007 is merged in the workflow and the gateway, 008 is regenerated
> (`/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`) and delivered in its own PR. Until
> then, the hearing-confirmed parts of this folder (User Story 3, R8, data-model §4, the `/confirmedHearing` and
> intake contracts, FR-018/019/027 and their tasks) describe work that 007 takes over; only the exception handling of
> hearing confirmed (retries, parking, newer wins, Progression errors retried) stays in 008's scope.

**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Date**: 2026-12-16

Sources read for this research (local checkouts, 16 Dec 2026):

- **Workflow**: this repository, `dev/CIMD-4668` on top of `team/CCT-1222` @ `0ed9737`.
- **Gateway**: `service-cp-crime-results-enforcementgateway`, `team/CCT-1222-V2` @ `c2d908c`.
- **Contract**: `api-cp-crime-results-enforcementgateway`, `team/CCT-1222-V2` @ `0d071ec` (OpenAPI 0.2.0, draft).
- **hearing-nows**: `cpp-context-hearing-nows`, `team/CCT-1222` @ `ccb77594`.
- **Staging enforcement**: `cpp-context-staging-enforcement`, `main` @ `9e1ac963f` (local copy of 21 Aug 2026).
- **cp-task-manager**: `uk.gov.hmcts.cp:task-manager-service:1.0.11`, read from the jar (no source copy exists).

Every decision below is either one of the 16 Dec answers (Q1–Q7) or follows from it. Open points keep a safe interim
behaviour (constitution IX) and are listed at the end.

---

## R1. How cp-task-manager runs, retries and parks a job

**Facts (task-manager-service 1.0.11)**:

- The jobs table is `jobs(job_id, assigned_task_name, assigned_task_start_time, job_data, priority,
  retry_attempts_remaining, worker_id, worker_lock_time)` (`V1.006`, made nullable in `V1.007`).
- A job is picked when `worker_id IS NULL AND (retry_attempts_remaining IS NULL OR retry_attempts_remaining > 0) AND
  assigned_task_start_time <= now()`.
- A task returning `INPROGRESS` with `shouldRetry=true` is retried: the next delay comes from the task's durations and
  `retry_attempts_remaining` goes down by one.
- A task returning `INPROGRESS` with `shouldRetry=false` and the **same** task name keeps the row's current
  `retry_attempts_remaining` and takes the given start time. `COMPLETED` deletes the job.
- The workflow already adds one trailing retry duration and treats the run that sees `retry_attempts_remaining == 1` as
  the last attempt (`NotificationRetries`).

**Decision**: park a job by returning `INPROGRESS`, same task name, `shouldRetry=false`, `assignedTaskStartTime =
2050-01-01T00:00Z`, from the run that sees one attempt left (or at once for a failure that is not retried). The parked
row keeps `retry_attempts_remaining = 1`, so it runs when AMS brings its start time forward. One shared helper,
`JobParking`, builds this result for every flow.

**Rationale**: the staging enforcement pattern (Q4). It uses the library as it is, with no new table or scheduler.
Keeping one attempt makes a restart run exactly once (T2 interim answer).

**Alternatives considered**:

- Parking with `shouldRetry=true`: the counter drops to 0 and the job never runs again. Rejected.
- Completing the job and keeping only a status row (today's behaviour): this is what CIMD-4635 reports as the defect. Rejected.
- A separate replay table and scheduler (the unused `next_replay_at`): no automatic replay was decided (Q4). Removed (R7).

**Known limit**: a job claimed by a pod that dies keeps its `worker_id` and is never picked up again. When the pod died
during a send to Libra, the stale sweep parks the job (R5). Other cases are not new and are out of scope; the runbook
clears `worker_id` when it restarts a job (R10).

---

## R2. Three kinds of failure: how the gateway tells them apart (CIMD-4635)

**Facts**: in the gateway, `LibraClient.resultHearing` turns every `ResourceAccessException` into "no response", and
`GlobalExceptionHandler` answers **502 `LIBRA_CALL_FAILED`** for every Libra failure. `confirmHearing` swallows every
failure and returns `false`.

**Decision**: the gateway answers with one status per failure kind. These are the O-4 interim values, to be confirmed
with the gateway work:

| Gateway sees | Kind | Gateway answers |
|---|---|---|
| Connection refused, connect timeout, unknown host (cause `ConnectException`, `HttpConnectTimeoutException`, `UnknownHostException`) | Not delivered | **503** `LIBRA_NOT_DELIVERED` |
| Libra/APIM 429, 502, 503, 500 and other 5xx | Not delivered (Q3) | **503** `LIBRA_NOT_DELIVERED`, `details.libraStatus` set |
| Libra/APIM 400, 401, 403, 404, 409, 422 and other 4xx | Rejected | **422** `LIBRA_REJECTED`, `details` carrying Libra's `errorCode`/`errorDescription` as today |
| Read timeout (`HttpTimeoutException` and any other `ResourceAccessException`) | Outcome unknown | **504** `LIBRA_OUTCOME_UNKNOWN` |
| 2xx with an unreadable or incomplete body | Outcome unknown (Libra processed it) | **502** `LIBRA_INVALID_RESPONSE` |
| Request fails the gateway's own validation | Rejected | **400** `INVALID_PAYLOAD` (unchanged) |

The same mapping applies to both `/hearingResulted` and the new `/confirmedHearing` forwarding (R8).

**Rationale**: the gateway stays thin (constitution I). It only reports what happened, and the workflow decides what to
do. The workflow's `EnforcementGatewayClient` already separates "gateway unreachable" (`NOT_SENT`) from "timeout"
(`TIMEOUT`), and keeps doing so.

**Alternatives considered**:

- Keep 502 and let the workflow read `details.libraStatus`: "no response" stays ambiguous, which is the CIMD-4635 case
  itself. Rejected.
- Treating 500 as "outcome unknown": Q3 put "other 5xx" under "not delivered". Kept as agreed, and flagged for Q8/O-1
  with CGI.

---

## R3. The workflow resends a share that was not delivered (CIMD-4635)

**Facts**:

- `SubmissionStore.recordSending` inserts the `SENDING` submission row and its `gob_sent_offence` rows in one
  transaction. Offences therefore count as sent **before** the call.
- `recordFailed` only updates the row.
- The unique key `(correlation_id, case_id, defendant_id)` (correlation = the notification) and `onExisting` mean a
  retry of the same notification never resends: a `FAILED` row ends the notification `GOB_FAILED`.

**Decision**:

1. `EnforcementGatewayClient` maps the gateway's answer to a `FailureKind`:
   - not delivered: gateway unreachable, or 503;
   - rejected: 400 or 422;
   - outcome unknown: 504, 502, gateway read timeout, 3xx or any other answer.
2. **Not delivered**: in one transaction, the submission row goes to `NOT_DELIVERED` (new status) and its
   `gob_sent_offence` rows are deleted, so the offences are free again. The processor then raises
   `GobNotDeliveredException`, which `ProcessNotificationTask` retries (10, 60 and 300 s) and finally parks.
3. On the next run, `recordSending` finds the existing `NOT_DELIVERED` row for the key and **reuses it**: back to
   `SENDING`, with the new payload, `attempt_count + 1` and the offence rows inserted again. The unique key holds, and
   GOB can still get a share only once.
4. **Rejected / outcome unknown**: the row goes to `FAILED` with the kind and a code, as today, and the notification is
   parked at once (`STORED_FAILURE`, `failed_stage=PROCESS`).

**Rationale**: removes the "marked as sent" blocker that made a retry useless, without weakening the unique keys
(constitution III). Offences released in the same transaction as the status change can never be half-released.

**Alternatives considered**:

- Mark offences as sent only on success: a crash mid-call would then let another share send the same offence. Rejected.
- Delete the submission row on not delivered: this loses the audit trail of the attempt. Rejected.

---

## R4. What a restart by AMS resends

**Decision**: a parked job runs again only when a person brings it forward, so every run of a parked job **is** an AMS
restart. On a restart of a `STORED_FAILURE` notification (`failed_stage=PROCESS`), its `FAILED` and `NOT_DELIVERED`
submissions are reopened (R3 step 2), and the share is processed again. Offences sent meanwhile by another share are
skipped by the existing filter. `SUCCEEDED` submissions are never reopened.

**Rationale**: constitution V lets the workflow replay "only while the external system is known not to have received
the request". For "rejected" and "outcome unknown", that knowledge is the AMS check in GOB that the runbook requires
before a restart (until O-1 is answered).

**Alternatives considered**: a restart that only resends "not delivered": a rejected share fixed by AMS could then
never be sent. Rejected.

---

## R5. The stale "sending" sweeper (crash during a call)

**Facts**: `StaleSubmissionSweeper` moves `SENDING` rows older than PT5M to `FAILED` ("INTERRUPTED – outcome at GOB
unknown"), every PT1M. The notification's job, if the pod died, is stuck with its `worker_id`.

**Decision**: keep the sweeper, and give it the "outcome unknown" kind and code `INTERRUPTED`. It also **parks the
share's job** (FR-005): in the same transaction it marks the notification `STORED_FAILURE` (`PROCESS`) and, when the
job's `worker_lock_time` is older than the stale threshold, sets the job's start time to 2050-01-01, clears
`worker_id` and `worker_lock_time` and keeps one attempt. It writes the `PARKED` line and counter through `JobParking`,
so AMS is alerted like any other park (data-model §3). The threshold (PT5M) is far above the workflow's 50 s read
timeout, so a live worker never holds a job that long. Add the same sweep for hearing confirmations (R8).

**Alternatives considered**: leave the job to its own next run (rejected: a job claimed by a stopped pod never runs
again, so nobody is alerted, against SC-001); a generic sweep of every job with an old lock (rejected: out of scope
and riskier; R1 limit stays for jobs that have no stale `SENDING` record).

---

## R6. Lookups that fail must be retried, not read as "no data"

**Facts**:

- Gateway: `ProsecutionCaseClient.findByCaseId` turns every error into `Optional.empty()`, which reads as "not an
  enforcement case" (2A).
- Workflow: reference data, the results cache and Results already throw `*UnavailableException` on 5xx and transport
  errors, and are retried.

**Decision**: the workflow's new Progression case lookup (R8) returns empty **only** for 404, and throws
`ProgressionUnavailableException` (existing type) for anything else, which is retried then parked. The gateway's
lookup is removed with its listener (R8).

---

## R7. Remove the unused automatic replay

**Facts**: `next_replay_at` and `replay_count` (V1.008), the index `idx_en_replay_due`,
`NotificationProperties.replaySchedule` (`NOTIFICATION_REPLAY_SCHEDULE`), `NotificationRetries.nextReplayAt`,
`NotificationStore.markStoredFailure(…, nextReplayAt)` and the never-called
`EnforcementNotificationRepository.findByStatusAndNextReplayAtLessThanEqual`. Nothing schedules a replay, and nothing
increments `replay_count`.

**Decision**: remove all of it. A new migration `V1.015__drop_notification_replay_columns.sql` drops the index and
both columns; applied migrations are not edited (constitution III). The tests that cover it are updated.

---

## R8. Hearing confirmed moves to the workflow (Q1)

**Facts (gateway today)**:

- `HearingAllocationEventListener` (`@Profile("docker")`) subscribes to `public.event` with selector
  `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')`.
- For each prosecution case it looks the case up in Progression; it is an enforcement case when
  `prosecutionAuthorityOUCode == GAPGD00`.
- It resolves `courtHearingLocation`: the room's OU code, else the centre's code.
- It POSTs `{caseUrn, courtHearingLocation, dateOfHearing, timeOfHearing}` (earliest sitting day, Europe/London) to
  Libra `/confirmedHearing`.
- Every failure is logged and the message acknowledged.
- The contract defines `POST /confirmedHearing`, but the gateway leaves it at the generated 501.

**Facts (workflow)**: a second `@JmsListener` fails with `InvalidClientIDException` (one client id). The only listener
is `PublicEventLoggingListener`, whose selector already dispatches the doc-generator events.

**Decision**:

1. **Intake (workflow)**:
   - Widen the existing listener's selector with the two listing events, and dispatch them to a new
     `HearingConfirmedIntake`.
   - The intake saves one `hearing_confirmation` row **per prosecution case and hearing**, plus its
     `CONFIRM_HEARING` job, in one transaction, **before** the listener returns.
   - An exception means the message is not acknowledged and is redelivered (save first, then acknowledge, 2E).
   - Only ids, the sitting day, the court centre code and room id, and the event's `createdAt` are stored. There is no
     personal data, so no ADR is needed (constitution IV).
2. **Newer wins (2D)**:
   - A row holds the `createdAt` of the event it came from.
   - A newer event updates the row's data and restarts its job: start time now, attempts reset. This replaces a
     pending or parked retry, and a completed job gets a new one.
   - If the task is sending at that moment, the job is left alone. The task's version-checked outcome update fails,
     and the task runs again at once with the newer data.
   - An older or equal event is dropped.
   - The table is in data-model §4.
3. **Task `CONFIRM_HEARING` (workflow)**:
   - Steps: Progression case lookup (R6) → enforcement check (`GAPGD00`, the workflow's existing rule) → `caseUrn` →
     `courtHearingLocation` (existing `CourtHearingLocationResolver` rule) → call the gateway.
   - Each call to the gateway goes SENDING → SENT/ERRORED (Q2).
   - Retries are 5, 10 and 20 s (Q5), then the job is parked.
   - "Not an enforcement case" (Progression answered) ends `NOT_ENFORCEMENT`; the job completes.
4. **Gateway**:
   - New `POST /confirmedHearing` implementing the contract's `postConfirmedHearing`. It forwards to Libra and answers
     200 on success, or the R2 statuses.
   - The listener, `HearingAllocationJmsConfig`, `EnforcementHearingConfirmationService`, `ProsecutionCaseClient` and
     the gateway's `ReferenceDataClient` are removed once the workflow intake is live (cut-over, quickstart §5).
5. **Cut-over**:
   - Superseded 2026-12-21 by feature 007: the gateway listener is removed in 007's gateway PR, the intake has its own
     subscription and no flag of its own; the umbrella enforcement feature flag (FR-028, R14) keeps enforcement off
     until go-live.

**Rationale**:

- One owner for state, retries and parking (Q1, constitution I).
- One row per case and hearing makes the "newer wins" rule a database fact (constitution III).
- Reuses the workflow's single listener, avoiding the client-id clash.

**Alternatives considered**:

- Keep the listener in the gateway and add a database there: rejected by Q1.
- A second listener container with its own client id in the workflow: possible, but it duplicates the JMS
  configuration and the selector rules. Rejected for this iteration.

---

## R9. The team email (spec 005) ends parked, and stops waiting for ever

**Facts**:

- `ResultNotificationRetries.retryOrFail` marks the row `DOC_FAILED`/`EMAIL_FAILED` and completes the job.
- `ResolveResultNotificationTask` only logs when its retries run out.
- `INBOX_NOT_FOUND` (reference data 404) completes with an info log.
- `DOC_REQUESTED` and `EMAIL_REQUESTED` wait for an event or a Service Bus reply with no time limit; there is no sweeper.

**Decision**:

1. `retryOrFail` parks instead of completing (R1), after marking the failed state as today. A restart runs the failed
   task only. Completed steps are not repeated, because each task checks the row's state, as spec 005 already
   requires (FR-015).
2. Resolve exhaustion is parked, with code `RESOLVE_FAILED`.
3. `INBOX_NOT_FOUND` is parked at once as a **rejected** kind: the data has to be fixed in reference data, and then
   AMS restarts it.
4. New `ResultNotificationWaitSweeper` (`@Scheduled`, like `StaleSubmissionSweeper`) handles the two waits:
   - A row in `DOC_REQUESTED` longer than `RESULT_NOTIFICATION_DOC_WAIT_LIMIT` (default PT30M) becomes `DOC_FAILED`
     with code `DOC_TIMEOUT`, and a parked `MATCH` job is created for it. The document can be requested again safely.
   - A row in `EMAIL_REQUESTED` longer than `RESULT_NOTIFICATION_EMAIL_WAIT_LIMIT` (default PT30M) becomes
     `EMAIL_FAILED` with code `EMAIL_OUTCOME_UNKNOWN`, and a parked `DISPATCH` job is created for it. Notify may have
     sent it, so AMS checks before restarting.

**Rationale**: closes spec 005's FR-017 gap with the same end state as every other flow (Q4, Q6). The wait limits are
configurable and generous, because the doc generator and Notify normally answer within seconds.

---

## R10. How AMS sees and restarts a parked job (O-3, interim)

**Decision (interim, until O-3 is answered)**:

1. **Alert signal**: every park writes one `ERROR` log line, `"PARKED <flow> <stage> <id> kind=<kind> code=<code>"`,
   with ids and codes only. It also increments a Micrometer counter, `enforcement_jobs_parked_total{flow,kind}`,
   exposed at `/actuator/prometheus`. An Azure Monitor alert rule on either is an operations task for the owner O-3
   names.
2. **Restart**: the runbook (quickstart §6) uses one SQL statement per job:
   `UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL, worker_lock_time = NULL WHERE job_id = :id`.
   This is the staging enforcement way.
3. **No endpoint** in this iteration. If O-3 chooses an endpoint, it is a new, allow-listed REST endpoint with its own
   integration test (CLAUDE.md hard rule) and a contract entry.

**Rationale**: smallest safe step that makes every parked job visible and restartable; the alert wiring depends on
O-3's answer, not on code.

---

## R11. Failure event for held NOWs (Q7; T3 interim: later phase)

**Facts (hearing-nows)**:

- NOW requests for enforcement wait in `NowDocumentRequestStatus.WAITING_FOR_GOB` with no time limit (FR-016 of
  feature 003).
- `FAILED` exists.
- The data-ready event schema is owned by hearing-nows, and the workflow keeps a verbatim copy.

**Decision**:

- New event `public.enforcementworkflow.enforcement-nows-data-failed`: `{hearingId, nows[{requestId,
  masterDefendantId}], reasonCode, sharedTime}`.
  - It is published when Task 1 or Task 2 of a share is parked, from the same publisher as the data-ready event.
  - Its schema is owned by hearing-nows, and the workflow keeps a verbatim copy and validates against it
    (constitution II exception).
- hearing-nows marks the matching `WAITING_FOR_GOB` requests `FAILED` with the reason code. A later data-ready event
  for the same request ids (after an AMS restart) completes them as usual; `FAILED` from this event is accepted as
  "waiting".
- **Phasing**: last phase (T3 interim), behind a flag (`NOWS_DATA_FAILED_EVENT_ENABLED`, default false), so the
  workflow can ship before hearing-nows subscribes.

---

## R12. Function App retry (3A)

**Decision**: no change in this service. Its answers already let a caller tell retryable from final: 202, 400, 403,
409, and 503 (`DataAccessException`/`TransactionException`). The Function App's retry rule (retry 408, 429, 5xx and
network errors; never 400/403/409) is a change in `cpp-context-azure-legalaidagency`, tracked as its own ticket linked
to CIMD-4531. An integration test here pins the 503 answer.

---

## R13. Timeouts across the new hop (constitution V)

| Hop | Connect | Read | Caller's read |
|---|---|---|---|
| APIM → Libra | (APIM) | 35 s | gateway 40 s |
| Gateway → APIM (`/hearingResulted`, `/confirmedHearing`) | 5 s | 40 s | workflow 50 s |
| Workflow → gateway | 5 s | 50 s | (job; no caller) |
| Workflow → Progression query | 5 s | 10 s | (job) |

The gateway's 45 s total stays below the workflow's 50 s read, so an outcome is reported back rather than lost.

---

## R14. Umbrella enforcement feature flag (FR-028, added 2026-12-21)

**Decision**: one flag per service, proposed `ENFORCEMENT_ENABLED` (`cp.enforcement.enabled`), default `false`:

- **Workflow**: every enforcement JMS listener container factory (the hearing confirmed intake of feature 007 and the
  public event listener) gets `autoStartup` = the flag, after Spring Boot's configurer; `POST /enforcement-notifications`
  refuses work while off (interim 503, O-5); the job executor runs no enforcement job while off; the startup line
  says `enforcement=on|off`.
- **Gateway**: `/hearingResulted` and `/confirmedHearing` answer without calling Libra while off (interim 503, O-5; the
  contract documents it).
- **Deployment**: `cpp-aks-deploy` sets `ENFORCEMENT_ENABLED: "true"` in STE for both services; other environments leave
  it unset until go-live.

**Rationale**: feature 007 dropped its own intake flag (developer, 2026-12-21) in favour of a single switch for all
CCT-1222 enforcement logic, so both services can be deployed up to production with enforcement off. It is delivered
with 008 because 008 changes the same entry points (intake, notification endpoint, jobs, gateway answers).

**Alternatives considered**: one flag per flow (rejected by the developer: overlapping switches); the existing
`ARTEMIS_LISTENER_ENABLED` (rejected: it is not about enforcement and does not cover the HTTP entry points).

## Open points and interim behaviour (constitution IX)

| # | Question | Owner | Interim behaviour |
|---|---|---|---|
| O-1 | Does Libra ignore a repeated `hearingResulted` or `confirmedHearing`? | CGI, via the Architect | "Outcome unknown" is parked at once and never resent automatically; AMS checks GOB before a restart. |
| O-2 | Is R1 the staging enforcement pattern meant in Q4? | Tech Lead | As in R1. |
| O-3 | AMS alert channel, runbook owner, SQL vs endpoint restart | Architect, support | R10: log line and counter, runbook SQL, no endpoint. |
| O-4 | Gateway status codes | Developer, with the gateway | R2 table. |
| O-5 | Umbrella flag (FR-028): answers while off, scope across the other CCT-1222 contexts, platform toggle or environment variable | Tech Lead | R14: environment variable per service, default off; 503 while off. |
| T2 | Attempts on a restart | Tech Lead | One (R1). |
| T3 | Failure event in the first release? | Tech Lead | Last phase, behind a flag (R11). |
