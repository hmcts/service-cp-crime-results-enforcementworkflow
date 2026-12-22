# PR notes: feature 007, move hearing confirmed from the gateway to the workflow, as is (CIMD-4531)

Text for the PR descriptions (tasks T026, T037). The developer creates the branches and raises the PRs.

## Workflow PR (`team/CCT-1222`)

The hearing confirmed flow, copied from the enforcement gateway with **no behaviour change**, behind
no new flag: the intake runs with the workflow's JMS listeners (`ARTEMIS_LISTENER_ENABLED`), as the gateway's listener
did. An umbrella enforcement feature flag for all CCT-1222 enforcement logic comes with feature 008. The intake has its own durable subscription
(`service-cp-crime-results-enforcementworkflow.hearing-confirmed`, the gateway's selector); the gateway's old STE subscription is deleted at deployment
(research R2).

### Copied files and every difference from the gateway original (`diff` against gateway `team/CCT-1222-V2`, `c2d908c`)

Comment-only lines aside, these are all the differences. The logic, requests, parsing, timeouts, HTTP settings and log
lines are the gateway's.

| Workflow file | Gateway original | Differences and why |
|---|---|---|
| `event/ConfirmedHearingEvent.java` | same path | none |
| `client/ProsecutionCaseDetails.java` | same path | none |
| `client/ProsecutionCaseClient.java` | same path | settings keys `cp.progression.base-url` / `cp.progression.cjscppuid` (same `PROGRESSION_URL` / `PROGRESSION_CJSCPPUID`); builder `hearingConfirmedRestClientBuilder` |
| `client/CourtroomOuCodeClient.java` | `client/ReferenceDataClient.java` | class name (the workflow already has a `ReferenceDataClient`); keys `cp.reference-data.*` (same `REFERENCEDATA_URL` / `REFERENCEDATA_CJSCPPUID`); builder `hearingConfirmedRestClientBuilder` |
| `config/RestClientConfig.hearingConfirmedRestClientBuilder` | `config/RestClientConfig.restClientBuilder` | none in behaviour: default HTTP version, connect and read 10 s, the intake's own env vars `HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` / `HEARING_CONFIRMED_READ_TIMEOUT_MS`; keys under `cp.hearing-confirmed.http-client` |
| `messaging/HearingConfirmedEventListener.java` | `messaging/HearingAllocationEventListener.java` | class renamed; received-event log line `Hearing confirmed event received`; subscription and selector keys `cp.hearing-confirmed.*` (same values) |
| `messaging/HearingConfirmedJmsConfig.java` | `messaging/HearingAllocationJmsConfig.java` | class and bean renamed; client id key `cp.hearing-confirmed.client-id` (the intake's own value); starts with `spring.jms.listener.auto-startup`, as in the gateway |
| `service/EnforcementHearingConfirmationService.java` | same path | `EnforcementGatewayClient` for `LibraClient`, `CourtroomOuCodeClient` for `ReferenceDataClient`, the generated `ConfirmedHearing` (same four fields) |
| `client/EnforcementGatewayClient.confirmHearing` | `client/LibraClient.confirmHearing` | the call goes to the gateway's `POST /confirmedHearing` (the gateway adds the subscription key and forwards to APIM); log lines name the gateway: `Enforcement gateway confirmedHearing accepted for caseUrn {} (HTTP {})`, `... failed for caseUrn {} with HTTP {}`, `... failed for caseUrn {}: {}`. Never throws, as before. No TEMP DIAGNOSTICS. |
| `config/StartupPropertiesValidator` | gateway's validator | when the intake runs: requires `PROGRESSION_CJSCPPUID`, the broker URL and the topic; startup line adds `hearingConfirmedIntake=running|stopped`, `progressionHost` |

### One deliberate logic change: a defect fix (2026-12-21)

A `null` entry in an event's `prosecutionCases` made the per-case catch block throw (it logs `prosecutionCase.id()`),
which ended the loop: the enforcement cases after it were never confirmed and the whole event was logged as failed.
Inherited from the gateway, found by the edge-case tests. `safeCases` now skips `null` entries. Only malformed events
are affected; every gateway scenario and test passes unchanged.

### What is inherent to the move (not a logic change)

- One extra internal hop: workflow → gateway (connect 5 s, read 50 s) → APIM (as before: connect 5 s, read 40 s). Libra
  receives the same JSON with the same subscription key. If the gateway itself cannot be reached, the workflow logs the
  failure (`... failed for caseUrn …: ResourceAccessException`) and carries on, as a failed APIM call was handled.
- Libra's success and failure lines (`Libra confirmedHearing callback (via APIM) …`) are still logged, by the gateway;
  "Hearing confirmed event received" (was "Hearing allocation event received") and the lookup lines are now in the
  workflow's log.

### Tests

- Ported: `HearingConfirmedEventListenerTest` (the gateway's `HearingAllocationEventListenerTest`, renamed), the 21 scenario folders (`diff -r` identical, now
  under `src/test/resources/hearing-confirmed-scenarios/`).
- Copied unchanged: `ProsecutionCaseClientTest`, `ReferenceDataClientTest` (as `CourtroomOuCodeClientTest`, class name
  only).
- Ported with the same expectations: `EnforcementHearingConfirmationServiceTest` (types only), `HearingConfirmedScenarioIntegrationTest` (the scenario's `apim`
  reply is the stubbed gateway's reply; the subscription key is asserted in the gateway's forward IT instead),
  `HearingConfirmedListenerIntegrationTest` (from `JmsListenersIntegrationTest`: success log names the gateway; 2
  containers counted, the workflow's own listener included), `HearingConfirmedIntakeOffIntegrationTest` (from
  `PassiveDeploymentIntegrationTest`).
- New: `EnforcementGatewayClientTest` confirmHearing cases; validator cases; gateway 502 not retried; restart with
  waiting events handled once; a second connection with the intake's client id refused.

- Added on top of the ported tests (coverage review, 2026-12-21): null/blank courtroom codes skipped, empty reply;
  Progression reply without the case or its identifier; null case URN; event without cases or hearing days; hearing
  day without a sitting day; court centre without a code; a failed send does not stop the next case; UK date past
  midnight; gateway 3xx and 202; gateway timeout logged, not retried, next event handled; the hearing confirmed
  builder's read timeout and the packaged settings equal the gateway's; edge cases: both wrapper keys, allocation flag
  null or text, empty and array bodies, null or non-object payload, null case entry (defect fix), case without an id,
  the intake's start decided only by its own flag (`HearingConfirmedJmsConfigTest`). Every line of the moved and new code is
  covered (JaCoCo), and every branch of it; the remaining partial branches are in older code (`submit`, `parse`).

### Deployment (`cpp-aks-deploy`, separate PR, STE only)

- STE workflow values: a comment on the intake (no new value); shared workflow values: replica comment.
- STE workflow values: the unused `REFERENCEDATA_QUERY_API_URL` removed (neither service reads it; both read the host
  only, `REFERENCEDATA_URL`, and add the query-api path in code). The gateway's unused `*_QUERY_API_URL` values went
  with its clean-up.
- STE gateway values: `ARTEMIS_LISTENER_ENABLED`, `PROGRESSION_*`, `REFERENCEDATA_*` (incl. the query-api URLs) removed.
- Shared gateway values: comments updated; `ARTEMIS_BROKER_URL`, `SPRING_PROFILES_ACTIVE` and one replica kept, and SIT's
  gateway values unchanged: the gateway release branch (`team/CCT-1222-hearing-confirmed`) is discarded, and SIT's
  values are cleaned up when this version is released to SIT with the workflow.
- Deploy the gateway and the workflow to STE together (quickstart §4). Old STE test events waiting in the subscription
  are not needed; delete the gateway's old subscription `service-cp-crime-results-enforcementgateway.hearing-allocation` on the STE broker.

## Gateway PR (`team/CCT-1222-V2`): forward and clean-up in one PR (developer decision 2026-12-21)

- `POST /confirmedHearing` implemented: validated against the contract, forwarded unchanged to APIM with the
  subscription key, 200 when APIM accepts, 502 `LIBRA_CALL_FAILED` (with `details.libraStatus`, null when no answer)
  for any failure, as `/hearingResulted` (R7). `LibraClient.confirmHearing` (name kept) makes the same call with the same
  log lines the gateway's listener used, but throws on failure instead of returning `false`. New `ConfirmedHearingGatewayIntegrationTest`.
- Removed (the flow now runs in the workflow): `HearingAllocationEventListener`, `HearingAllocationJmsConfig`,
  `EnforcementHearingConfirmationService`, `ConfirmedHearingEvent`, `ProsecutionCaseClient`, `ProsecutionCaseDetails`,
  `ReferenceDataClient`, the hand-written `dto/ConfirmedHearing`, the default
  `restClientBuilder`, the `spring.artemis` / `spring.jms` / `cp.messaging` / `cp.progression` / `cp.referencedata` /
  `cp.enforcement` / `cp.http-client` settings and the JMS health setting, the Artemis starter and the embedded broker
  test dependency, the validator's system-user checks (it now logs the APIM host only), their tests and the 21
  hearing-confirmed scenarios (their copies run in the workflow). README updated.
- Kept unchanged: `POST /hearingResulted` and its tests and scenarios (the IT base keeps only its HTTP parts).
- `HearingResultedController` renamed `EnforcementHearingController` (and its test): it implements the generated
  `EnforcementHearingApi`, which holds both operations, so it serves both endpoints. No behaviour change.
- **Wording carried over**: the shared error handler's 400 body says "Request does not match the HearingResultedRequest
  contract" and the 502 message "Libra hearing-result call failed…" for this endpoint too. Changing them would change
  `/hearingResulted`'s answers; left for feature 008 (failure kinds). The workflow logs only the status.
- Forward IT cases: 200, 202, 400 for a missing field, a malformed body and an invalid date, 415 for a wrong content
  type, 502 with Libra's status, 502 on no answer; APIM never called on a 4xx from the gateway; no retry.

## Contract PR (`api-cp-crime-results-enforcementgateway`, `team/CCT-1222-V2`)

`POST /confirmedHearing`: `502` `ErrorResponse` documented and the description updated (caller: the workflow; the
gateway forwards unchanged). No schema change (R8). Once the new draft is published, both services move to it (T035).
