# Contract: parked jobs (the interface AMS uses, Q4, R10)

A parked job is how every flow in this service ends when retries cannot fix a failure.

## What AMS sees

1. **Log line**: one per park, level `ERROR`, JSON logging as for every log line. Message:
   `PARKED flow=<HEARING_RESULTED|GOB_DATA|HEARING_CONFIRMED|RESULT_NOTIFICATION> stage=<task> id=<row id> kind=<FailureKind> code=<code>`.
   Ids and codes only (FR-025).
2. **Metrics** (Micrometer, recorded but not exported today: no Prometheus registry, OTLP push off, no Application
   Insights agent; the alert keys on the log line until O-3 decides): `enforcement_jobs_parked_total{flow, kind}` (counter of parks) and
   `enforcement_jobs_parked_current{flow}` (gauge of the jobs parked now, from the jobs table; survives pod restarts).
   The log line is `ERROR` and carries `correlationId` (the row id) and `taskName` in its JSON MDC fields (R15); retried failures
   before it are `WARN`.
3. **Status row**: the flow's own table holds the status, `failure_kind` and `last_error` code:
   - `enforcement_notification`: `STORED_FAILURE`, `failed_stage`;
   - `hearing_confirmation`: `PARKED`;
   - `enforcement_result_notification`: the failed state, see data-model §5.
4. **Job row**: `jobs.assigned_task_start_time = 2050-01-01T00:00:00Z`, `retry_attempts_remaining = 1`, `job_data`
   with the row id.

The alert rule (Azure Monitor / App Insights on the log line or the metric) and who receives it are set by the O-3
owner.

## How AMS restarts one

```sql
UPDATE jobs
   SET assigned_task_start_time = now(), worker_id = NULL, worker_lock_time = NULL
 WHERE assigned_task_name = :stage
   AND job_data::jsonb ->> :idKey = :recordId
   AND assigned_task_start_time = '2050-01-01T00:00:00Z';
```

`:idKey` is the job data key of the flow: `notificationId` (hearing resulted, GOB data), `resultNotificationId` (team
email), `triggerNotificationId` (team email resolve, `RESOLVE_FAILED`: no result notification row exists yet, so the
id is the share's notification id) or `hearingConfirmationId` (hearing confirmed); `:recordId` is the row id from the `PARKED` line or the flow's
table; `:stage` is the `stage` of the `PARKED` line (the job's task name). One row can have two parked jobs: a share's
own job and, with the held-NOWs event switched on, its `PUBLISH_NOWS_DATA_FAILED` job, both keyed by `notificationId`
(found in the feature 008 review), so the task name picks the one to restart. With it, this matches one job. cp-task-manager 1.0.11 does not give a task its
own job id, so the job is found by its row id (design gap, developer decision 2026-12-22,
`docs/pipeline/artifacts/011-spec008-job-id-design-gap.html`).

Before restarting:

- **`REJECTED`**: fix the data first, for example reference data or the case in CP (`CASE_URN_MISSING`: the case
  needs its case URN in Progression).
- **`OUTCOME_UNKNOWN`**: check in GoB (or Notify, for `EMAIL_OUTCOME_UNKNOWN`) that it did not arrive. Until O-1 is
  answered, this check is required.
- **`NOT_DELIVERED`**: check that the outage is over.

A restarted job runs once (T2 interim). If it fails again, it is parked again with a new log line.

This is the interim answer to O-3. If an endpoint is chosen instead, it replaces the SQL. It would be allow-listed
like the notification endpoint, take the row id, and have its own integration test.
