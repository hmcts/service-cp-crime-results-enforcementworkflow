# Research: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

> **Rebased on feature 007 (2026-12-22).** Feature 007 moved hearing confirmed to the workflow as is
> ([`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/)). R2, R6, R8 and R13 below were
> re-checked against the code after 007; the decisions on exception handling are unchanged.

**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Date**: 2026-12-16

Sources read for this research (local checkouts, 16 Dec 2026):

- **Workflow**: this repository, `dev/CIMD-4668` on top of `team/CCT-1222` @ `0ed9737`.
- **Gateway**: `service-cp-crime-results-enforcementgateway`, `team/CCT-1222-V2` @ `c2d908c`.
- **Contract**: `api-cp-crime-results-enforcementgateway`, `team/CCT-1222-V2` @ `0d071ec` (OpenAPI 0.2.0, draft).
- **hearing-nows**: `cpp-context-hearing-nows`, `team/CCT-1222` @ `ccb77594`.
- **Staging enforcement**: `cpp-context-staging-enforcement`, `main` @ `9e1ac963f` (local copy of 21 Aug 2026).
- **cp-task-manager**: `uk.gov.hmcts.cp:task-manager-service:1.0.11`, read from the jar (no source copy exists).

Re-checked on 22 Dec 2026 after feature 007: workflow `dev/CIMD-4531` (007's workflow PR), gateway `dev/CIMD-4531` @
`4ab1bd6` (007 merged), contract @ `70a717b` (007 merged, `info.version` still 0.2.0). The newest workflow migration is
`V1.014`, and the highest scenario folder is `63-bwtd-enforcer-code-resolved-via-fixed-list` (feature 006).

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
- Random jitter on the retry delays: rejected for now. One replica, tens of jobs a day and fixed, bounded schedules
  (Q5) give no thundering herd; revisit if volumes grow.
- Honouring Libra's `Retry-After` on 429/503: rejected for now. The gateway does not pass it on, and the agreed
  schedule (Q5) is short and bounded; a 429 is "not delivered" and retried on schedule.
- A circuit breaker around the gateway: rejected. Each job retries at most three times and then parks, so an outage
  cannot build an unbounded load, and a breaker would add a state that AMS cannot see in the jobs table.

**Found in implementation (2026-12-22)**: cp-task-manager ignores the attempts a task returns. When the task name stays
the same, the row keeps its current `retry_attempts_remaining`. So a job parked after its last retry keeps one
attempt (a restart runs once, as planned), but a job parked at once (rejected, outcome unknown) keeps the attempts it
had not used: if it fails again as "not delivered" after a restart, it is retried before being parked again. T2 (one
attempt on a restart) is still open with the Tech Lead. The gauge is named `enforcement_jobs_parked_current`, because
Prometheus cannot hold a gauge `enforcement_jobs_parked` next to the counter `enforcement_jobs_parked_total`.

**Known limit**: a job claimed by a pod that dies keeps its `worker_id` and is never picked up again. When the pod died
during a send to Libra, the stale sweep parks the job (R5). Other cases are not new and are out of scope; the runbook
clears `worker_id` when it restarts a job (R10).

---

## R2. Three kinds of failure: how the gateway tells them apart (CIMD-4635)

**Facts**: in the gateway, `LibraClient.resultHearing` turns every `ResourceAccessException` into "no response", and
`GlobalExceptionHandler` answers **502 `LIBRA_CALL_FAILED`** for every Libra failure. Since feature 007,
`confirmHearing` (behind `POST /confirmedHearing`) also throws `LibraCallException` (with Libra's status, or "no
response"), so it gets the same 502.

**Decision**: the gateway answers with one status per failure kind. These are the O-4 interim values, to be confirmed
with the gateway work:

| Gateway sees | Kind | Gateway answers |
|---|---|---|
| Connection refused, connect timeout, unknown host (cause `ConnectException`, `HttpConnectTimeoutException`, `UnknownHostException`) | Not delivered | **503** `LIBRA_NOT_DELIVERED` |
| Libra/APIM 429, 502, 503, 500 and other 5xx except 504 | Not delivered (Q3) | **503** `LIBRA_NOT_DELIVERED`, `details.libraStatus` set |
| APIM 504 (changed in the implementation review, developer decision 2026-12-22: APIM's 35 s timeout comes before the gateway's 40 s, so a slow Libra that may still process the request shows up as an APIM 504) | Outcome unknown | **504** `LIBRA_OUTCOME_UNKNOWN`, `details.libraStatus` 504 |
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
  with CGI. The APIM 504 alone was moved to "outcome unknown" (implementation review RV-D1, option a).
- In the workflow, a 503 is "not delivered" only with the gateway's own codes (`LIBRA_NOT_DELIVERED`,
  `ENFORCEMENT_DISABLED`) or the mesh's "no healthy upstream"; any other 503 may come after the gateway forwarded the
  request, so it is "outcome unknown" (implementation review RV-D2, option a).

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

A share whose request could not be built (`MAPPING_FAILED`) is parked at once as `REJECTED` too (code: the mapping
reason), and a restart reopens it in the same way, so it is mapped again with the fixed data (developer decision
2026-12-22, added to US2).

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

- `ProsecutionCaseClient.findByCaseId` turns every error into `Optional.empty()`, which reads as "not an enforcement
  case" (2A). Feature 007 copied it unchanged from the gateway into the workflow.
- Workflow: reference data, the results cache and Results already throw `*UnavailableException` on 5xx and transport
  errors, and are retried.

**Decision**: the workflow's `ProsecutionCaseClient` (feature 007's copy) returns empty **only** for 404, and throws
`ProgressionUnavailableException` (existing type) for anything else, which is retried then parked. Its request and
timeouts stay as 007 moved them. `CourtroomOuCodeClient` (007's copy) likewise: 404 or no OU code → empty; any other
failure → `ReferenceDataUnavailableException` (existing type), retried then parked, instead of empty (which today makes
the confirmation fall back to the court centre code). The gateway's lookup was removed with its listener by feature 007.
(Developer decision 2026-12-22, analysis run 3, I1 option A.)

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

## R8. Hearing confirmed in the workflow: saved first, retried, parked, newer wins (Q1)

**Facts (after feature 007)**:

- `HearingConfirmedEventListener` (`@Profile("docker")`) consumes `public.event` on its own durable subscription and
  client id (`service-cp-crime-results-enforcementworkflow.hearing-confirmed`, set in `cp.hearing-confirmed.*`), with
  selector `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')`, through its own listener
  container factory (`HearingConfirmedJmsConfig`). It starts with the workflow's JMS listeners. A second client id
  works; the workflow runs one replica.
- `EnforcementHearingConfirmationService` holds the gateway's rules unchanged: for each prosecution case, Progression
  lookup (`ProsecutionCaseClient`); an enforcement case when `prosecutionAuthorityOUCode` equals
  `cp.enforcement.authority-code` (GAPGD00); case URN required; `courtHearingLocation` = the room's OU code
  (`CourtroomOuCodeClient`), else the court centre code; date and `HH:mm` of the earliest sitting day, Europe/London.
- `EnforcementGatewayClient.confirmHearing` POSTs `ConfirmedHearing` to the gateway's `POST /confirmedHearing`
  (`EnforcementHearingController`), which forwards it to Libra. It returns `false` on any failure and never throws.
- Every failure is logged and the message acknowledged; a failure for one case does not stop the others.

**Decision**:

1. **Intake (workflow)**:
   - `HearingConfirmedEventListener` hands the event (read with 007's `ConfirmedHearingEvent`, same ignore rules) to a
     new `HearingConfirmedIntake` instead of the service.
   - The intake saves one `hearing_confirmation` row **per prosecution case and hearing**, plus its
     `CONFIRM_HEARING` job, in one transaction, **before** the listener returns.
   - An exception means the message is not acknowledged and is redelivered (save first, then acknowledge, 2E). The
     container's session is transacted (Spring Boot's configurer), so a thrown exception rolls the message back.
   - Only ids, the sitting day, the court centre code and room id, and the event's `createdAt` are stored. There is no
     personal data, so no ADR is needed (constitution IV).
   - The subscription, client id and selector do not change, so no new subscription is created on the broker.
2. **Newer wins (2D)**:
   - A row holds the `createdAt` of the event it came from.
   - A newer event updates the row's data and restarts its job (found by `hearingConfirmationId` in its job data, as
     cp-task-manager returns no job id): start time now, attempts reset. This replaces a
     pending or parked retry, and a completed job gets a new one.
   - If the task is sending at that moment, the job is left alone. The task's version-checked outcome update fails,
     and the task runs again at once with the newer data.
   - An older or equal event is dropped.
   - The table is in data-model §4.
3. **Task `CONFIRM_HEARING` (workflow)**:
   - Steps: Progression lookup (R6) → 007's rules unchanged (enforcement case, case URN, court hearing location, date
     and time), except that a courtroom lookup outage is retried (R6, FR-003), while no room or no mapping still falls
     back to the court centre code, and an enforcement case without a case URN is parked as `REJECTED`
     (`CASE_URN_MISSING`) instead of skipped (developer decision 2026-12-22, analysis run 3, U1 option A) → call the
     gateway. `EnforcementHearingConfirmationService` keeps only what the task reuses, or is
     removed.
   - Each call to the gateway goes SENDING → SENT/ERRORED (Q2); `confirmHearing` returns a `GatewayResult` with the
     failure kind (R3) instead of `false`.
   - Retries are 5, 10 and 20 s (Q5), then the job is parked.
   - "Not an enforcement case" (Progression answered) ends `NOT_ENFORCEMENT`; the job completes.
4. **Gateway**: `POST /confirmedHearing` (feature 007) keeps forwarding; on a failure it answers the R2 statuses
   instead of 502 for everything.

5. **Found in implementation (2026-12-22)**:
   - The hearing id is `confirmedHearing.id` / `updatedHearing.id` (required by Listing's `confirmedHearing` schema);
     an event without one cannot be keyed and is acknowledged with a warning, like any unreadable event.
   - `_metadata.createdAt` is optional on CPP public events: when it is absent the message's broker timestamp
     (`JMSTimestamp`) orders the events, else the time it was read.
   - A newer event restarts the row's job only when no worker holds it (`worker_id IS NULL`); a running job, in any
     state, is left alone, and its version-checked write sends it round again with the newer data. Every outcome write
     (NOT_ENFORCEMENT, SENDING, SENT, a retry's failure, PARKED) is version-checked.
   - The courtroom OU code is looked up per case (per job), not once per event as in feature 007: each case's
     confirmation runs on its own.
   - Codes in `last_error`: `CASE_URN_MISSING`, `INTERRUPTED`, the lookup exception class, or
     `GATEWAY_<kind>[_HTTP_<status>]` for a gateway answer.
   - A run that finds its row SENDING (interrupted before the sweeper saw it) parks it as outcome unknown,
     `INTERRUPTED`, without calling the gateway.

**Rationale**:

- One owner for state, retries and parking (Q1, constitution I).
- One row per case and hearing makes the "newer wins" rule a database fact (constitution III).
- Building on 007's intake keeps the already-tested rules and the subscription that STE already uses.

**Alternatives considered**:

- Dispatch the listing events from `PublicEventLoggingListener` with a widened selector (this research's first
  decision, 16 Dec): superseded by feature 007's own subscription, which works and is deployed with it.
- Keep calling the gateway from the listener and only retry in memory: no saved state, so a restart loses the
  confirmation (against FR-019). Rejected.

**Implementation review (2026-12-22)**: the park-first order, the recovery of a RECEIVED row left without a runnable
job, the re-read after a failed version check, the `createdAt` fallback and `V1.020` (analysis.md RV1–RV4).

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

5. Found in implementation (2026-12-22):
   - Failures that arrive as a **reply** (document service `generation-failed`, Notify `notification-failed` and
     `notification-validation-failed`) also park, with a parked job created for the step (design gap artifact
     `docs/pipeline/artifacts/012-spec008-team-email-reply-failures-design-gap.html`, data-model §5).
   - The match task marked the row `DOC_REQUESTED` before calling the document service, and a retry took
     `DOC_REQUESTED` as done, so a failed call was never retried. The row now goes back to `REQUESTED` when the call
     fails. This uncovered that every `generate-document` call was reset over HTTP/2 against the test server, unseen
     until then; the client now uses HTTP/1.1, like the Progression client.
   - The dispatch task sent the email, then marked the row; an optimistic-lock conflict with the case material task
     on the same row made its retry send a second email. The row is now marked first and set back if the send fails;
     `document-available` moves only a row waiting for its document (FR-011: no duplicate email).

**Rationale**: closes spec 005's FR-017 gap with the same end state as every other flow (Q4, Q6). The wait limits are
configurable and generous, because the doc generator and Notify normally answer within seconds.

**Implementation review (2026-12-22)**: `document-available` in one transaction, a rejected email restarted from
MATCH, blobs purged once SENT and ATTACHED, any dispatch/match failure sets the row back, stale parked jobs dropped on
a late SENT, the wait sweep skipped while the flag is off (analysis.md RV7–RV11, RV13).

---

## R10. How AMS sees and restarts a parked job (O-3, interim)

**Decision (interim, until O-3 is answered)**:

1. **Alert signal**: every park writes one `ERROR` log line, `"PARKED <flow> <stage> <id> kind=<kind> code=<code>"`,
   with ids and codes only. It also increments a Micrometer counter, `enforcement_jobs_parked_total{flow,kind}`.
   Found in implementation (2026-12-22): the service has no Prometheus registry (so no `/actuator/prometheus`), pushes
   OTLP metrics only when `OTLP_METRICS_EXPORT_ENABLED` is set (no collector runs in our environments), and its
   container runs without the Application Insights agent. So the metrics are recorded but not exported today: the alert
   rule keys on the `PARKED` log line (stdout JSON, collected into Log Analytics) until O-3 decides where metrics go.
   An Azure Monitor alert rule is an operations task for the owner O-3 names. A gauge, `enforcement_jobs_parked_current{flow}` (jobs whose start time is 2050-01-01, read from the jobs table),
   shows the current number, so an alert on "more than 0 parked" still holds after a pod restart, when the counter
   starts again from 0. The gauge's value is refreshed on the stale sweeper's existing one-minute schedule and cached,
   so a metrics scrape never queries the database.
   - Log levels follow the CPP logging standard: a failure that will be retried is `WARN` (degraded dependency); a
     park is `ERROR`, because every parked job needs a person ("unexpected failures that require human attention"),
     even though the standard lists "retries exhausted" under `WARN`. The alert keys on that line or the gauge.
2. **Restart**: the runbook (quickstart §6) uses one SQL statement per job:
   `UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL, worker_lock_time = NULL WHERE job_data::jsonb
   ->> :idKey = :recordId AND assigned_task_name = :stage AND assigned_task_start_time = '2050-01-01T00:00:00Z'` (the flow's job data key and row id:
   cp-task-manager 1.0.11 gives a task no job id, so jobs are identified by their row id; developer decision
   2026-12-22, design gap artifact 011).
   This is the staging enforcement way.
3. **No endpoint** in this iteration. If O-3 chooses an endpoint, it is a new, allow-listed REST endpoint with its own
   integration test (CLAUDE.md hard rule) and a contract entry.

**Rationale**: smallest safe step that makes every parked job visible and restartable; the alert wiring depends on
O-3's answer, not on code. A database update in production is a data-handling decision, so it is recorded as a
Proposed ADR (`docs/pipeline/adrs/006-parked-enforcement-jobs-and-restart.md`, T001) for the Tech Lead's review.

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
  - It is published when Task 1 or Task 2 of a share is parked, from the same publisher as the data-ready event,
    through its own job (`PUBLISH_NOWS_DATA_FAILED`), saved in the same transaction as the parked status: a
    transactional outbox. Publishing straight from the park path would lose the event when the broker is down at that
    moment, or publish it for a park whose status write then fails. The job retries like Task 2 (5, 10, 20 s) and is
    parked when the broker stays unavailable. The outbox job is saved only while `NOWS_DATA_FAILED_EVENT_ENABLED` is
    on, so no idle jobs build up before hearing-nows subscribes.
  - Its schema is owned by hearing-nows, and the workflow keeps a verbatim copy and validates against it
    (constitution II exception).
- hearing-nows marks the matching `WAITING_FOR_GOB` requests `FAILED` with the reason code. A later data-ready event
  for the same request ids (after an AMS restart) completes them as usual; `FAILED` from this event is accepted as
  "waiting".
- **Phasing**: last phase (T3 interim), behind a flag (`NOWS_DATA_FAILED_EVENT_ENABLED`, default false), so the
  workflow can ship before hearing-nows subscribes.
- **Found in implementation (2026-12-22)**:
  - The outbox job is saved by `NotificationStore.markStoredFailure` (every park of Task 1 or Task 2) and by the stale
    sweeper's park (`StaleSendingParker`), each in the same transaction as the parked status.
  - The event lists the share's NOW requests: its defendant's when the share's master defendant is known (as the
    data-ready event does), else all of them. `failureKind` is the share's stored kind. When the share or its requests
    are gone, nothing is published.
  - hearing-nows marks a held NOW `FAILED` with `error_message` `ENFORCEMENT_GOB_DATA_FAILED: <reasonCode> <failureKind>`
    (a conditional update, only from `WAITING_FOR_GOB`, and only the event's master defendant's NOWs). A later data-ready
    event first sets back to `WAITING_FOR_GOB` only the NOWs failed with that prefix, then completes them through the
    existing path; NOWs `FAILED` for any other reason are not touched. A failure event before the NOW arrives changes
    nothing (that NOW then waits, as today).

**Implementation review (2026-12-22)**: the outbox job keeps the park's kind, and nothing is published for a share no
longer parked; hearing-nows fails nothing once the data is kept and re-waits only the event defendant's NOWs
(analysis.md RV14, RV16).

---

## R12. Function App retry (3A)

**Facts (checked 2026-12-22 in `cpp-context-azure-legalaidagency`)**:

- Every outbound call of the context (NOW variants, compliance enforcement, NCES, enforcement) goes through the shared
  `AxiosRetryWrapper`: 3 tries, 1 s apart, on a 5xx or a network error; it stops at once on a status up to 429.
- The orchestrator wraps each activity in `callActivityWithRetry` (3 attempts, 5 s apart).
- When those run out, most features return `Success: false` (the orchestration shows Completed). The enforcement
  notification (`NotifyEnforcementWorkflow`, feature 003, CIMD-4530) uses the same wrapper and retry, and adds FR-002a:
  the orchestration finishes its other steps, then ends **Failed**, visible and restartable, and the NOWs stay held.

**Decision** (developer decision 2026-12-22): no change in the Function App and no ticket. The context is shared by
many features, so its retry mechanism is not changed for one caller, and the enforcement call already follows its
standard pattern. A short outage of this service is covered by those retries (about 30 s in all); a longer one ends the
share's orchestration Failed, and support restarts it after recovery (quickstart §6). This service's answers make both
safe: 202, 400, 403, 409, and 503 (`DataAccessException`/`TransactionException`, and while enforcement is switched
off), and a repeated call gets the same 202 and notification id. An integration test pins the 503 answer and the single
acceptance of the retried call (T078).

**Alternatives considered**: retrying 408, 429 and 5xx with a longer back-off and never 400/403/409 in the Function App
(this research's first decision): rejected, as it changes a retry mechanism shared by other features while FR-002a
already keeps the share; retrying 400/403/409 twice more, as the orchestrator does, is harmless (same answer, nothing
stored twice).

---

## R13. Timeouts across the new hop (constitution V)

| Hop | Connect | Read | Caller's read |
|---|---|---|---|
| APIM → Libra | (APIM) | 35 s | gateway 40 s |
| Gateway → APIM (`/hearingResulted`, `/confirmedHearing`) | 5 s | 40 s | workflow 50 s |
| Workflow → gateway | 5 s | 50 s | (job; no caller) |
| Workflow → Progression query and reference data courtroom lookup (feature 007) | 10 s | 10 s | (job) |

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
- **Deployment**: `cpp-aks-deploy` sets `ENFORCEMENT_ENABLED: "true"` in STE for both services; the shared values
  file of each service sets `"false"` (developer, 2026-12-22: visible, same as
  the default); an environment's own file overrides the shared one, so STE's `"true"` wins.

**Rationale**: feature 007 dropped its own intake flag (developer, 2026-12-21) in favour of a single switch for all
CCT-1222 enforcement logic, so both services can be deployed up to production with enforcement off. It is delivered
with 008 because 008 changes the same entry points (intake, notification endpoint, jobs, gateway answers).

**Alternatives considered**: one flag per flow (rejected by the developer: overlapping switches); the existing
`ARTEMIS_LISTENER_ENABLED` (rejected: it is not about enforcement and does not cover the HTTP entry points); Azure
App Configuration feature flags (the managed service HMCTS prefers for feature flags, already used by the results
Function App): not chosen for the interim because neither service has an App Configuration client today, but it stays
open in O-5, and the choice is recorded as a Proposed ADR (`docs/pipeline/adrs/007-umbrella-enforcement-feature-flag.md`,
T001) because an environment variable is the self-managed option.

## R15. Correlation in logs (CPP logging standard, FR-029)

**Facts**: the CPP logging standard requires domain ids in the MDC on every unit of work. Both services use the
OpenTelemetry starter, so HTTP requests and `RestClient` calls carry the trace context and the gateway logs its
`traceId`. The workflow's jobs (cp-task-manager threads) and JMS messages run outside any request, so their lines
carry no correlating id today; only the message text names the record.

**Decision**: a small `JobLogContext` puts `correlationId` (the notification, result notification or hearing
confirmation id) and `taskName` in the MDC for every enforcement task run and for each hearing-confirmed message, and
clears it in a `finally`. For a hearing-confirmed message, which can cover several cases, `correlationId` is the
hearing id and `jmsMessageId` is added; each case's `hearing_confirmation` id appears once its `CONFIRM_HEARING` job
runs. `JobParking`'s `PARKED` line therefore carries them in the JSON too. Ids only: these are
UUIDs of the workflow's own records, not case references (FR-025).

cp-task-manager 1.0.11 passes a task its job data but not its job id, so the job id is not in the log context; the row
id plus the task name identify the run (developer decision 2026-12-22, design gap artifact 011; a library change to
pass the job id can be asked of its owners later).

**Alternatives considered**: a span per job run through the Observation API: possible later, but it needs a sampler
decision for background work; the MDC fields meet the standard now.

## R16. Poison messages and bounded redelivery (FR-019)

**Facts**: feature 007's listener acknowledges every message. With save-first (R8), a failed save is rethrown and
Artemis redelivers it. Artemis moves a message to the address's dead-letter address after `max-delivery-attempts`
(default 10) and waits `redelivery-delay` between attempts (default 0). The STE Artemis values in `cpp-aks-deploy`
list a `DLQ` address but set no explicit limits for `public.event` subscriptions.

**Decision**: only a failed save is rethrown; an event that cannot be read is acknowledged with a warning, as in 007,
so a malformed message cannot loop. T080 checks the broker's limits and dead-letter address for the hearing confirmed
subscription queue and records them; quickstart §6 tells AMS how to replay a message from `DLQ`.

**Checked in T080 (2026-12-22)**: the STE broker's address settings for the hearing confirmed subscription queue
(`max-delivery-attempts`, `redelivery-delay`, dead-letter address) are not in `cpp-aks-deploy` or
`cpp-automation-terraform` (the Artemis VMs are provisioned there; their `broker.xml` is managed elsewhere), so the
limits could not be confirmed from code. Open question for the platform team: are they the Artemis defaults (10
attempts, no delay, `DLQ`) or unbounded? The platform's standard way to look at and replay a dead-lettered message is
the DLQ Console (`cpp-dlq-console`, deployed by `cpp-aks-deploy/dlq-console-deploy.yaml`, allowed to reach Artemis by
`ccm_policies.yaml.j2`); quickstart §6 uses it.

**Alternatives considered**: catching every failure and acknowledging (today): loses the confirmation (2E).
Retrying inside the listener: blocks the listener thread and the other messages (constitution V).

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
| O-6 | Retention of hearing confirmation records and parked jobs (HMCTS data protection) | Tech Lead, information governance | Kept, like the workflow's other enforcement records; asked in T010. |
