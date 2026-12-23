# Data Model: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Feature**: [spec.md](spec.md) | **Research**: [research.md](research.md)

> **Rebased on feature 007 (2026-12-22).** Feature 007 moved hearing confirmed to the workflow as is, with no table of
> its own ([`specs/007-hearing-confirmed-to-workflow`](../007-hearing-confirmed-to-workflow/)); §4 is the table this
> feature adds for it. The migration numbers below are still free (the newest is `V1.014`).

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
- A `MAPPING_FAILED` row (nothing sent) parks its notification at once as `REJECTED` (code: the mapping reason) and
  is reopened on a restart like a `FAILED` one (developer decision 2026-12-22).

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
| `court_centre_code` | `VARCHAR(20) NOT NULL` | Widened from 7 by `V1.020` (feature 008 review): a longer code must not block the message |
| `court_room_id` | `UUID` null | |
| `case_urn` | `VARCHAR(30)` null | Filled by the task from Progression |
| `court_hearing_location` | `VARCHAR(20)` null (`V1.020`) | Filled by the task (room OU code, else centre code); the contract allows 7, so a longer one is rejected by the gateway and parked |
| `status` | `VARCHAR(20) NOT NULL` | See below |
| `failure_kind` | `VARCHAR(20)` null | |
| `last_error` | `VARCHAR(200)` null | Code only, never free text |
| `attempt_count` | `INT NOT NULL DEFAULT 0` | |
| `version` | `BIGINT NOT NULL` | Optimistic lock: guards the newer-wins update |
| `created_at`, `updated_at` | `TIMESTAMPTZ NOT NULL` | |

`last_error` codes: `CASE_URN_MISSING`, `INTERRUPTED`, a lookup's exception class (`ProgressionUnavailableException`,
`ReferenceDataUnavailableException`), or `GATEWAY_<kind>[_HTTP_<status>]` for a gateway answer.

Its `CONFIRM_HEARING` job holds `hearingConfirmationId` in its job data; a newer event finds the job by it (no job id
is returned when a job is created).

Constraint: `UNIQUE (case_id, hearing_id)`. Index: `(status, updated_at)` for the stale sweep.
Retention: not yet defined (O-6, asked in T010); rows are kept until it is.

```
event saved ──► RECEIVED ──► SENDING ──► SENT (final; job completes)
                   │            │ not delivered: retry 5/10/20 s ─► (last) PARKED
                   │            │ rejected / outcome unknown ─────► PARKED
                   │            └ stale sweep (crash) ────────────► PARKED (OUTCOME_UNKNOWN, INTERRUPTED)
                   ├─ Progression 404 / not GAPGD00 ─► NOT_ENFORCEMENT (final; job completes)
                   ├─ Progression or courtroom lookup unavailable: retry ─► (last) PARKED
                   └─ enforcement case without case URN ─► PARKED (REJECTED, CASE_URN_MISSING)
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

Added (`V1.018__add_result_notification_failure_kind.sql`): `failure_kind VARCHAR(20)` null and `waiting_since TIMESTAMPTZ`
null (set on entering `DOC_REQUESTED` or `EMAIL_REQUESTED`; read by the wait sweeper). `last_error` already exists
(feature 005, `VARCHAR(255)`, found in implementation 2026-12-22); it now holds a code only.

`ResultNotificationStatus` is unchanged. These states now always come with a parked job:

| State | Kind | Code | How it got there |
|---|---|---|---|
| `DOC_FAILED` | `NOT_DELIVERED` | exception class / `DOC_TIMEOUT` / `DOC_GENERATION_FAILED` | Retries exhausted / wait sweeper (R9) / document service `generation-failed` reply |
| `EMAIL_FAILED` | `NOT_DELIVERED` / `OUTCOME_UNKNOWN` | exception class / `EMAIL_OUTCOME_UNKNOWN` / `EMAIL_NOT_DELIVERED` | Retries exhausted / wait sweeper / Notify `notification-failed` reply |
| `EMAIL_FAILED` | `REJECTED` | `EMAIL_REJECTED` | Notify `notification-validation-failed` reply |
| `INBOX_NOT_FOUND` | `REJECTED` | `INBOX_NOT_FOUND` | Reference data has no inbox (parked at once) |
| (no row yet) | `NOT_DELIVERED` | `RESOLVE_FAILED` | Resolve retries exhausted; the job is found by `triggerNotificationId` |

A failure **reply** (design gap 012, developer decision 2026-12-22) changes the row only while it waits
(`DOC_REQUESTED`/`EMAIL_REQUESTED`) and creates a parked job for the step (`MATCH`/`DISPATCH`) in the same transaction;
a reply's own text (Notify's error message, the validation reason and details, the document service's reason) is
neither stored nor logged (FR-025). A late `notification-sent` still marks the row `SENT` and drops its parked job. A
restart runs the step again: `MATCH` from `REQUESTED`, `DOC_FAILED` or `INBOX_NOT_FOUND`, and from `EMAIL_FAILED` with
kind `REJECTED` (a rejected email gets a parked MATCH job, so its restart reads the inbox again: feature 008 review);
`DISPATCH` from `DOC_READY` or `EMAIL_FAILED`; `UPLOAD` attaches only, after a failed attach. `document-available` moves
the row to `DOC_READY` and queues the dispatch and upload jobs in one transaction. The blobs are purged once the email
is `SENT` and the case material `ATTACHED`, by whichever of the two finishes last (FR-018 still holds: never before the
email is sent).

## 6. `jobs` (cp-task-manager, unchanged schema)

A **parked job** is a row with `assigned_task_start_time = '2050-01-01T00:00:00Z'` and
`retry_attempts_remaining = 1`. `job_data` holds ids only: the notification id, the hearing confirmation id, or the
result notification id (plus the reason code for `PUBLISH_NOWS_DATA_FAILED`, the failure event's outbox job, R11). Restart (runbook):
`assigned_task_start_time = now()`, `worker_id = NULL`, `worker_lock_time = NULL`, for the job whose job data holds the
row id (`notificationId`, `resultNotificationId` or `hearingConfirmationId`): cp-task-manager 1.0.11 gives neither the
caller nor the task a job id, so a job is always found by its row id (developer decision 2026-12-22).

## 7. Failure event `public.enforcementworkflow.enforcement-nows-data-failed` (new, phase 5)

Schema owned by hearing-nows. Draft: [contracts/enforcement-nows-data-failed.schema.json](contracts/enforcement-nows-data-failed.schema.json).

| Field | Rule |
|---|---|
| `hearingId` | UUID, required |
| `nows[]` | `{requestId, masterDefendantId}`, at least one: the share's request ids |
| `reasonCode` | One of `PROCESS_PARKED`, `PUBLISH_PARKED` |
| `failureKind` | `FailureKind` value |
| `sharedTime` | As in the data-ready event |
