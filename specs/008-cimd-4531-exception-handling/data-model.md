# Data Model: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Feature**: [spec.md](spec.md) | **Research**: [research.md](research.md)

> **On hold (2026-12-17): moving hearing confirmed to the workflow is not part of 008.** By the developer's decision,
> the hearing-confirmed logic moves from the enforcement gateway to the workflow **as is, with no behaviour change**,
> in a separate feature first: [`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/).
> Feature 007 adds the gateway's `POST /confirmedHearing` forward, the workflow intake behind a flag, and removes the
> gateway listener and its parts. After 007 is merged in the workflow and the gateway, 008 is regenerated
> (`/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`) and delivered in its own PR. Until
> then, the hearing-confirmed parts of this folder (User Story 3, R8, data-model §4, the `/confirmedHearing` and
> intake contracts, FR-018/019/027 and their tasks) describe work that 007 takes over; only the exception handling of
> hearing confirmed (retries, parking, newer wins, Progression errors retried) stays in 008's scope.

All changes go through new Flyway migrations from `V1.015` on; applied migrations are not edited (constitution III).
Migration numbers follow the delivery order (`V1.015`–`V1.017` MVP, `V1.018` team email, `V1.019` hearing confirmed),
so no environment gets a higher number before a lower one (Flyway `outOfOrder` stays off).
No new column holds personal data: only ids, codes, dates, court codes and timestamps. No ADR is needed
(constitution IV).

## 1. Failure kind (new enum `FailureKind`)

| Value | Meaning | Retried? | Parked |
|---|---|---|---|
| `NOT_DELIVERED` | The request certainly did not reach Libra, or a lookup was unavailable | Yes (FR-006) | After the last retry |
| `REJECTED` | Libra, the gateway or reference data refused it (a data or config problem) | No | At once |
| `OUTCOME_UNKNOWN` | It may have been processed (timeout, crash during the call, unreadable 2xx) | No (FR-024, O-1) | At once |

It is stored next to every error code (`failure_kind` column), so AMS can read why a job is parked.

## 2. `hearing_result_submission` (existing, changed)

New columns (`V1.017__add_submission_failure_kind_and_attempts.sql`):

| Column | Type | Rule |
|---|---|---|
| `failure_kind` | `VARCHAR(20)` null | Set on `FAILED` and `NOT_DELIVERED` |
| `attempt_count` | `INT NOT NULL DEFAULT 1` | +1 each time the row is reopened (R3, R4) |

`SubmissionStatus` gains `NOT_DELIVERED`.

```
                  recordSending (new key)
                          │
                          ▼
   ┌──────────────── SENDING ────────────────┐
   │ 2xx                │ not delivered      │ rejected / outcome unknown /
   ▼                    ▼                    ▼ stale sweeper (INTERRUPTED)
SUCCEEDED         NOT_DELIVERED            FAILED
(final)        offences released     (offences stay recorded)
                        │                    │
                        │ retry or AMS       │ AMS restart only (R4):
                        │ restart (R3)       │ offences released
                        └──────► SENDING ◄───┘  in the same transaction
                           (row reused, attempt_count + 1)
```

Invariants:

- The unique key `(correlation_id, case_id, defendant_id)` is unchanged. A retry reuses the row; it never adds one.
- `gob_sent_offence` rows of a submission exist exactly while it is `SENDING`, `SUCCEEDED` or `FAILED`.
  - They are deleted in the same transaction that moves it to `NOT_DELIVERED`, or reopens a `FAILED` row on restart.
  - They are inserted again with the move back to `SENDING`.
- A `SUCCEEDED` row is never reopened.

## 3. `enforcement_notification` (existing, changed)

- Dropped (`V1.015__drop_notification_replay_columns.sql`): `next_replay_at`, `replay_count`, index
  `idx_en_replay_due` (R7).
- Added (`V1.016__add_notification_failure_kind.sql`): `failure_kind VARCHAR(20)` null, next to the existing
  `failed_stage` and `last_error`.

`NotificationStatus.STORED_FAILURE` now means **parked**: the notification's job is in the jobs table with start
time 2050-01-01. A restart of a `STORED_FAILURE` notification runs the stage in `failed_stage` (R4). `GOB_FAILED` is
no longer set for new failures: a failed send now parks the notification as `STORED_FAILURE` (`failed_stage =
PROCESS`). The value stays in the enum for rows written before this feature.

**Stale sweep (R5)**: when the sweeper moves a submission from `SENDING` to `FAILED` (`OUTCOME_UNKNOWN`,
`INTERRUPTED`), it also parks the share in the same transaction: the notification becomes `STORED_FAILURE`
(`failed_stage = PROCESS`, `failure_kind = OUTCOME_UNKNOWN`, code `INTERRUPTED`), and its `PROCESS_NOTIFICATION` job,
if its `worker_lock_time` is older than the stale threshold, gets `assigned_task_start_time = 2050-01-01T00:00Z`,
`worker_id = NULL`, `worker_lock_time = NULL`, `retry_attempts_remaining = 1`. It then writes the `PARKED` line and
increments the counter through `JobParking`. A job whose lock is still fresh is left alone: its own run parks it.

## 4. `hearing_confirmation` (new, `V1.019__create_hearing_confirmation.sql`)

One row per prosecution case and hearing (FR-018, FR-021).

| Column | Type | Rule |
|---|---|---|
| `id` | `UUID PK` | |
| `case_id` | `UUID NOT NULL` | From the listing event |
| `hearing_id` | `UUID NOT NULL` | From the listing event |
| `event_name` | `VARCHAR(80) NOT NULL` | `public.listing.hearing-confirmed` or `…hearing-updated` |
| `event_created_at` | `TIMESTAMPTZ NOT NULL` | `_metadata.createdAt` of the event this row holds; "newer" means later |
| `sitting_day` | `TIMESTAMPTZ NOT NULL` | Earliest sitting day of the event |
| `court_centre_code` | `VARCHAR(7) NOT NULL` | |
| `court_room_id` | `UUID` null | |
| `case_urn` | `VARCHAR(30)` null | Filled by the task from Progression |
| `court_hearing_location` | `VARCHAR(7)` null | Filled by the task (room OU code, else centre code) |
| `status` | `VARCHAR(20) NOT NULL` | See below |
| `failure_kind` | `VARCHAR(20)` null | |
| `last_error` | `VARCHAR(200)` null | Code only, never free text |
| `attempt_count` | `INT NOT NULL DEFAULT 0` | |
| `job_id` | `UUID` null | The `CONFIRM_HEARING` job, so a newer event can restart it |
| `version` | `BIGINT NOT NULL` | Optimistic lock: guards the newer-wins update |
| `created_at`, `updated_at` | `TIMESTAMPTZ NOT NULL` | |

Constraint: `UNIQUE (case_id, hearing_id)`. Index: `(status, updated_at)` for the stale sweep.

```
event saved ──► RECEIVED ──► SENDING ──► SENT (final; job completes)
                   │            │ not delivered: retry 5/10/20 s ─► (last) PARKED
                   │            │ rejected / outcome unknown ─────► PARKED
                   │            └ stale sweep (crash) ────────────► PARKED (OUTCOME_UNKNOWN, INTERRUPTED)
                   ├─ Progression 404 / not GAPGD00 ─► NOT_ENFORCEMENT (final; job completes)
                   └─ Progression unavailable: retry ─► (last) PARKED
older or equal event_created_at: dropped (message acknowledged)
```

A **newer event** for the same case and hearing always replaces the row's event data and sets status `RECEIVED`
(version + 1). What happens to the job depends on where it is:

| Row state when the newer event arrives | Job |
|---|---|
| `RECEIVED`, waiting for a retry, or `PARKED` | Its start time is set to now and its attempts are reset: the pending or parked retry is replaced |
| `SENT` or `NOT_ENFORCEMENT` (job completed) | A new `CONFIRM_HEARING` job is created |
| `SENDING` (the task is running) | Not touched. When the running task records its outcome, the version check fails (the row changed); the task then returns "run again now" instead of finishing, so the newer data is sent next |

## 5. `enforcement_result_notification` (existing, feature 005, changed)

Added (`V1.018__add_result_notification_failure_kind.sql`): `failure_kind VARCHAR(20)` null, `last_error VARCHAR(200)`
null, `waiting_since TIMESTAMPTZ` null (set on entering `DOC_REQUESTED` or `EMAIL_REQUESTED`; read by the wait sweeper).

`ResultNotificationStatus` is unchanged. These states now always come with a parked job:

| State | Kind | Code | How it got there |
|---|---|---|---|
| `DOC_FAILED` | `NOT_DELIVERED` | exception class / `DOC_TIMEOUT` | Retries exhausted / wait sweeper (R9) |
| `EMAIL_FAILED` | `NOT_DELIVERED` / `OUTCOME_UNKNOWN` | exception class / `EMAIL_OUTCOME_UNKNOWN` | Retries exhausted / wait sweeper |
| `INBOX_NOT_FOUND` | `REJECTED` | `INBOX_NOT_FOUND` | Reference data has no inbox (parked at once) |
| `REQUESTED` | `NOT_DELIVERED` | `RESOLVE_FAILED` | Resolve retries exhausted |

## 6. `jobs` (cp-task-manager, unchanged schema)

A **parked job** is a row with `assigned_task_start_time = '2050-01-01T00:00:00Z'` and
`retry_attempts_remaining = 1`. `job_data` holds ids only: the notification id, the hearing confirmation id, or the
result notification id. Restart (runbook):
`assigned_task_start_time = now()`, `worker_id = NULL`, `worker_lock_time = NULL`.

## 7. Failure event `public.enforcementworkflow.enforcement-nows-data-failed` (new, phase 5)

Schema owned by hearing-nows. Draft: [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json).

| Field | Rule |
|---|---|
| `hearingId` | UUID, required |
| `nows[]` | `{requestId, masterDefendantId}`, at least one: the share's request ids |
| `reasonCode` | One of `PROCESS_PARKED`, `PUBLISH_PARKED` |
| `failureKind` | `FailureKind` value |
| `sharedTime` | As in the data-ready event |
