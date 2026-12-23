# ADR-006: Failed enforcement jobs are parked in the jobs table and restarted by support

## Status

Proposed (2026-12-22, feature 008 task T001). For review by the Tech Lead. Open question O-3 (alert channel, runbook
owner, how a job is restarted in production) may change the restart part.

## Context

CIMD-4531 asks how the CCT-1222 enforcement flows end when a call they depend on fails. Today they end in one of two
bad ways:

- **The job ends and the work is lost.** A share whose send to Libra failed is recorded as failed and its job is
  deleted, so nothing can retry it (defect CIMD-4635). The team email's last retry ends its job too (the FR-017 gap of
  CIMD-4548/4543).
- **A failure is only logged.** A failed hearing confirmation is logged and its message acknowledged.

The Tech Lead and Architect agreed on 16 Dec (Q4) to follow the staging enforcement pattern: after the last retry,
save the status and error code, keep the same job in the jobs table with a start date far in the future
(1 Jan 2050), and let support (AMS) bring the start date forward to run it again. No automatic replay.

HMCTS standards require an ADR for every data-handling decision. Restarting a job means changing a row in a production
database, so this decision is recorded here.

## Decision

1. **Parking.** A task that still fails after its last retry, or fails in a way that is not retried (rejected, or
   outcome unknown), returns the cp-task-manager result "in progress, same task, do not retry, start at
   2050-01-01T00:00Z". The job row stays, with one attempt left. Its status, failure kind and error code are saved in
   the flow's own table. If that save fails, the job is still parked.
2. **Visibility.** Every park writes one `ERROR` log line (`PARKED flow=… stage=… id=… kind=… code=…`, ids and
   codes only), increments the counter `enforcement_jobs_parked_total{flow,kind}`, and is counted in the gauge
   `enforcement_jobs_parked_current{flow}`. The metrics are recorded but not exported today (no Prometheus registry, OTLP
   push off), so the alert rule keys on the log line until O-3 decides; it is set up by the owner O-3 names.
3. **Restart (interim, until O-3 is answered).** AMS follows the runbook (feature 008 quickstart §6): check the cause
   by failure kind (for "outcome unknown", check in GOB or Notify that it did not arrive), then run one statement per
   job:

   ```sql
   UPDATE jobs
      SET assigned_task_start_time = now(), worker_id = NULL, worker_lock_time = NULL
    WHERE assigned_task_name = :stage AND job_data::jsonb ->> :idKey = :recordId
      AND assigned_task_start_time = '2050-01-01T00:00:00Z';
   ```

   `:idKey` is the flow's job data key (`notificationId`, `resultNotificationId` or `hearingConfirmationId`) and
   `:recordId` the row id and `:stage` the task name from the `PARKED` line. cp-task-manager 1.0.11 does not give a task its own job id, so jobs
   are identified by their row id (developer decision 2026-12-22,
   `docs/pipeline/artifacts/011-spec008-job-id-design-gap.html`).

   The job runs once. If it fails again, it is parked again. A restarted job never resends what already reached GOB
   or Libra.
4. The unused automatic replay schedule (`next_replay_at`, `replay_count`) is removed.

## Alternatives considered

- **A restart endpoint in the workflow** (allow-listed, takes the row id, audited in the service's logs): safer than a
  manual SQL update and needs no database access for AMS. Not chosen for the first iteration because O-3 has not
  said who restarts jobs and through what. If O-3 chooses it, it replaces the SQL, with its own contract entry and
  integration test.
- **Automatic replay on a schedule** (the unused `next_replay_at`): rejected by Q4.
- **Completing the job and keeping only a status row**: this is the defect CIMD-4635 reports.
- **A dead-letter table or queue for failed jobs**: a second place to look and a second restart mechanism; the jobs
  table already holds everything needed to run the job again.

## Consequences

- No new table, scheduler or library: cp-task-manager is used as it is.
- AMS needs read access to the flow tables and, for the interim restart, an approved way to run the update in
  production. Until O-3 is answered, the runbook must say who may run it and how the change is recorded.
- Parked jobs stay in the jobs table until restarted. Their retention is open question O-6.
- Restarting an "outcome unknown" job without checking GOB first could send a duplicate to Libra, until O-1 confirms
  whether Libra ignores repeats. The runbook check is mandatory.
