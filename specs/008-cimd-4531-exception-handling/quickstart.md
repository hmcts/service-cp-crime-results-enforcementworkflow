# Quickstart: Enforcement Exception Handling (CIMD-4531, with CIMD-4635)

**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md)

## 1. Configuration (workflow)

| Property | Env var | Default | Purpose |
|---|---|---|---|
| `cp.notification.retry-durations` | `NOTIFICATION_RETRY_DURATIONS` | `10s,60s,300s` | Task 1 (process a share), unchanged |
| `cp.notification.publish-retry-durations` | `NOTIFICATION_PUBLISH_RETRY_DURATIONS` | `5s,10s,20s` | Task 2 (publish GOB data), new (Q5) |
| `cp.notification.replay-schedule` | `NOTIFICATION_REPLAY_SCHEDULE` | — | **Removed** (R7): delete the variable from every environment's Helm values |
| `cp.enforcement.enabled` | `ENFORCEMENT_ENABLED` | `false` | Umbrella enforcement feature flag (FR-028, R14): all CCT-1222 enforcement logic, incl. the hearing confirmed intake; `"true"` in STE |
| `cp.hearing-confirmed.retry-durations` | `HEARING_CONFIRMED_RETRY_DURATIONS` | `5s,10s,20s` | Q5 |
| `cp.hearing-confirmed.stale-sending-threshold` | `HEARING_CONFIRMED_STALE_SENDING_THRESHOLD` | `PT5M` | Sweep of crash-left SENDING rows |
| `cp.result-notification.doc-wait-limit` | `RESULT_NOTIFICATION_DOC_WAIT_LIMIT` | `PT30M` | Team email: longest wait for a document (R9) |
| `cp.result-notification.email-wait-limit` | `RESULT_NOTIFICATION_EMAIL_WAIT_LIMIT` | `PT30M` | Team email: longest wait for Notify's reply (R9) |
| `cp.notification.nows-data-failed-event-enabled` | `NOWS_DATA_FAILED_EVENT_ENABLED` | `false` | Publish the failure event (R11, last phase) |
| `cp.clients.progression.query-base-url` | `PROGRESSION_QUERY_BASE_URL` | local default | Progression case lookup for hearing confirmed (R6, R8) |

The gateway has no new settings. Its listener settings (`cp.messaging.*`, `ARTEMIS_LISTENER_ENABLED`) are removed
at cut-over (§5).

## 2. Run the checks locally

```bash
# workflow
./gradlew :test :pmdMain :pmdTest        # unit + scenario integration tests (embedded Artemis, local Postgres)
./gradlew build                          # everything, as CI

# gateway and contract repo (their own README commands)
./gradlew build
```

The integration tests reproduce each failure with WireMock stubs. No real Libra, APIM or Progression is needed.

## 3. See CIMD-4635 fixed (integration scenario)

1. Stub the gateway to answer **503 `LIBRA_NOT_DELIVERED`** once, then 200.
2. Notify a share. The first send fails, the submission goes `NOT_DELIVERED`, and the offences are released.
3. After the 10 s retry (shortened in tests), the share is sent: the submission is `SUCCEEDED` with `attempt_count=2`,
   GOB data is published, and the gateway received the request twice, Libra once.
4. Stub the gateway to answer 503 every time. After the last retry, the notification is `STORED_FAILURE`, the job's
   start time is 2050-01-01, and the log has one `PARKED … kind=NOT_DELIVERED` line.
5. Run the restart SQL (§6) and stub 200. The share is sent.

The same scenario with **504** parks at once (`OUTCOME_UNKNOWN`, no resend). With **422**, it parks at once
(`REJECTED`).

## 4. Deployment order

1. **Contract**: publish `api-cp-crime-results-enforcementgateway` 0.3.0 (draft, then fixed for release).
2. **Gateway**:
   - The new failure statuses and `POST /confirmedHearing`.
   - Its listener stays as it is, off by default.
3. **Workflow, phases 1–2**:
   - Failure kinds, resend, parking, the replay removal (migration `V1.015`).
   - Team email parking and the wait sweeper.
   - Remove `NOTIFICATION_REPLAY_SCHEDULE` from the Helm values.
4. **Workflow, phase 3**: the hearing-confirmed exception handling (the intake itself is feature 007's).
5. **Cut-over**: done by feature 007 (§5).
6. **hearing-nows, then workflow, phase 5**:
   - hearing-nows subscribes to `enforcement-nows-data-failed`.
   - Then turn on `NOWS_DATA_FAILED_EVENT_ENABLED`.
7. **Function App (3A)**: its own ticket and release.

## 5. Cut-over of hearing confirmed

Superseded 2026-12-21: feature 007 does the move in one gateway PR (listener removed) and the workflow intake has its
own subscription and no flag of its own (`specs/007-hearing-confirmed-to-workflow/quickstart.md` §4). Enforcement stays
off until go-live through the umbrella feature flag `ENFORCEMENT_ENABLED` (FR-028). To be regenerated after 007.

## 6. Runbook for a parked job (interim answer to O-3)

1. Find it. Either:
   - follow the alert, or the log line `PARKED flow=… id=… job=… kind=… code=…`; or
   - query the flow's table: `enforcement_notification` (`STORED_FAILURE`), `hearing_confirmation` (`PARKED`) or
     `enforcement_result_notification` (failed states).
2. Decide by `kind`:
   - `NOT_DELIVERED`: the outage is over? Restart.
   - `REJECTED`: fix the data, then restart.
   - `OUTCOME_UNKNOWN`: check GoB (or Notify) that it did not arrive. If it did arrive, do not restart; record the
     decision in the ticket. Otherwise restart.
3. Restart with the SQL in [contracts/parked-job.md](contracts/parked-job.md). The job runs within one poll interval
   (5 s).
4. If it is parked again, look at the new code.

## 7. Before merging to main

- Roll back the workflow's TEMP DIAGNOSTICS logging: FR-025 forbids payload text in logs.
- The contract version is fixed, not draft (`validateApiSpecVersions`).
- The implementation-plan HTML artifact is in `docs/pipeline/artifacts/` (CLAUDE.md, before Stage 5).
