# Contract: parked jobs (the interface AMS uses, Q4, R10)

A parked job is how every flow in this service ends when retries cannot fix a failure.

## What AMS sees

1. **Log line**: one per park, level `ERROR`, JSON logging as for every log line. Message:
   `PARKED flow=<HEARING_RESULTED|GOB_DATA|HEARING_CONFIRMED|RESULT_NOTIFICATION> stage=<task> id=<row id> job=<job id> kind=<FailureKind> code=<code>`.
   Ids and codes only (FR-025).
2. **Metric**: `enforcement_jobs_parked_total{flow, kind}` (Micrometer counter, `/actuator/prometheus`).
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
 WHERE job_id = :jobId
   AND assigned_task_start_time = '2050-01-01T00:00:00Z';
```

Before restarting:

- **`REJECTED`**: fix the data first, for example reference data or the case in CP.
- **`OUTCOME_UNKNOWN`**: check in GoB (or Notify, for `EMAIL_OUTCOME_UNKNOWN`) that it did not arrive. Until O-1 is
  answered, this check is required.
- **`NOT_DELIVERED`**: check that the outage is over.

A restarted job runs once (T2 interim). If it fails again, it is parked again with a new log line.

This is the interim answer to O-3. If an endpoint is chosen instead, it replaces the SQL. It would be allow-listed
like the notification endpoint, take a job id, and have its own integration test.
