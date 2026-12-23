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
| `cp.progression.base-url`, `cp.progression.cjscppuid` | `PROGRESSION_URL`, `PROGRESSION_CJSCPPUID` | as today | Progression case lookup for hearing confirmed: unchanged from feature 007 (R6) |

Feature 007's hearing confirmed settings (`cp.hearing-confirmed.client-id`, `subscription-name`, `selector`,
`HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` / `HEARING_CONFIRMED_READ_TIMEOUT_MS`) stay as they are. The gateway's only new
setting is `ENFORCEMENT_ENABLED` (FR-028); its listener settings were removed by feature 007.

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
2. **Gateway**: the umbrella flag, and the new failure statuses on `/hearingResulted` and `/confirmedHearing`.
3. **Workflow, phases 0–2**:
   - The umbrella flag, `ENFORCEMENT_ENABLED: "true"` in STE only; `"false"` set explicitly in each service's shared values (FR-028).
   - Failure kinds, resend, parking, the replay removal (migration `V1.015`).
   - Team email parking and the wait sweeper.
   - Remove `NOTIFICATION_REPLAY_SCHEDULE` from the Helm values.
4. **Workflow, phase 3**: the hearing-confirmed exception handling, on feature 007's intake (no new subscription).
5. **Cut-over**: none; feature 007 moved hearing confirmed (§5).
6. **hearing-nows, then workflow, phase 5**:
   - hearing-nows subscribes to `enforcement-nows-data-failed`.
   - Then turn on `NOWS_DATA_FAILED_EVENT_ENABLED`.
7. **Function App (3A)**: no change and no release (developer decision 2026-12-22, research R12).
8. **Workflow migrations**: `V1.015` drops two columns the previous version maps, so deploy the workflow with its
   single replica stopped first (or with `ENFORCEMENT_ENABLED` off), not as a rolling update (implementation review).

## 5. Cut-over of hearing confirmed

None in this feature. Feature 007 moved hearing confirmed in one gateway PR (listener removed) and one workflow PR
(intake on its own subscription, no flag of its own); see `specs/007-hearing-confirmed-to-workflow/quickstart.md` §4.
This feature keeps that subscription. Enforcement stays off until go-live through `ENFORCEMENT_ENABLED` (FR-028).

## 6. Runbook for a parked job (interim answer to O-3)

1. Find it. Either:
   - follow the alert, or the log line `PARKED flow=… stage=… id=… kind=… code=…`; or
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
   If the job is parked but the flow's row does not show the parked state (its status write failed: FR-012, logged as
   "Status of … could not be saved before parking"), set the row to its parked state first (`enforcement_notification`:
   `status = 'STORED_FAILURE'`, `failed_stage` as in the `PARKED` line), so the restart is recognised and reopens the
   share (feature 008 review).
5. **Share whose Function App run ended Failed** (this service was unavailable longer than the Function App's standard
   retries, about 30 s, or `ENFORCEMENT_ENABLED` was off and every call was answered 503; research R12): once this
   service is back (or switched on), restart the failed `HearingResultedNowsHandler` orchestration with the usual
   Durable Functions restart. It is safe: a repeated call gets the same 202 and notification id, and nothing is stored
   twice. While the flag is off, expect one Failed run per enforcement share in that window.
6. **Hearing-confirmed message on the dead-letter queue** (database down longer than the broker's redelivery limit,
   research R16): once the database is back, replay the message from `DLQ` to the hearing confirmed subscription queue
   with the platform's DLQ Console (`cpp-dlq-console`); the intake saves it then (newer-wins makes a repeat harmless).
   The broker's redelivery limit for that queue is still to be confirmed with the platform team (R16).

## 7. Before merging to main

- Roll back the workflow's TEMP DIAGNOSTICS logging: FR-025 forbids payload text in logs.
- The contract version is fixed, not draft (`validateApiSpecVersions`).
- The implementation-plan HTML artifact is in `docs/pipeline/artifacts/010-spec008-cimd-4531-exception-handling-plan.html`
  (CLAUDE.md, before Stage 5).
