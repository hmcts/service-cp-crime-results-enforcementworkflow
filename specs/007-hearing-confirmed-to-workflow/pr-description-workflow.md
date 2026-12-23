CIMD-4531 Move hearing confirmed from the enforcement gateway to the workflow, as is

## Summary

Moves the hearing confirmed flow (Listing `hearing-confirmed` / `hearing-updated` → Libra `confirmedHearing`) from
the enforcement gateway into the workflow, **with no behaviour change**. The workflow now receives the events,
looks the case up in Progression, decides whether it is an enforcement case, resolves the courtroom OU code and sends
one confirmation per enforcement case to the gateway's `POST /confirmedHearing`, which forwards it unchanged to
APIM/Libra.

- Jira: CIMD-4531 (decision Q1: hearing confirmed logic lives in the workflow; the gateway only forwards)
- Spec: `specs/007-hearing-confirmed-to-workflow/` (spec, plan, research, tasks, analysis, PR notes)
- Implementation plan: `docs/pipeline/artifacts/009-spec007-hearing-confirmed-to-workflow-plan.html`
- Report: `specs/docs/CIMD-4531-007-hearing-confirmed-move-implementation-report-2026-12-21.pdf`
- Goes with: the gateway PR (forward + listener removal) and the contract PR (`502` documented on
  `/confirmedHearing`), both on `team/CCT-1222-V2`, and the `cpp-aks-deploy` PR (STE values)

## Why

The Tech Lead and Architect agreed (CIMD-4531, Q1) that the hearing confirmed decision belongs in the workflow and the
gateway should only forward to Libra. The move is done on its own, behaviour unchanged, so it is easy to review;
exception handling (feature 008) follows in its own PR.

## What changed

- **Copied from the gateway** (same logic, requests, parsing, timeouts and log lines):
  - `event/ConfirmedHearingEvent`, `client/ProsecutionCaseDetails`
  - `messaging/HearingConfirmedEventListener`, `messaging/HearingConfirmedJmsConfig` (the gateway's
    `HearingAllocationEventListener` / `HearingAllocationJmsConfig`, renamed to the workflow's "hearing confirmed"
    naming)
  - `service/EnforcementHearingConfirmationService`
  - `client/ProsecutionCaseClient`
  - `client/CourtroomOuCodeClient` (the gateway's `ReferenceDataClient`, renamed: the workflow has its own)
  - `RestClientConfig.hearingConfirmedRestClientBuilder` (the gateway's client builder: default HTTP version,
    connect and read 10 s, `HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` / `HEARING_CONFIRMED_READ_TIMEOUT_MS`)
- **New**: `EnforcementGatewayClient.confirmHearing`: POSTs the generated `ConfirmedHearing` to the gateway; never
  throws; logs the caseUrn with the status or the exception class, never a body; no TEMP DIAGNOSTICS.
- **Settings** (`application.yaml`, `cp.hearing-confirmed.*`):
  - `client-id` / `subscription-name`: `service-cp-crime-results-enforcementworkflow.hearing-confirmed`
    (the intake's own)
  - `selector`: `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')`
  - `http-client.connect-timeout-ms` / `read-timeout-ms`: the gateway's
- **No intake flag**: the intake runs with the workflow's JMS listeners (`ARTEMIS_LISTENER_ENABLED`), as the
  gateway's listener did. An **umbrella enforcement feature flag** that keeps all CCT-1222 enforcement logic off until
  go-live is specified and delivered with feature 008 (exception handling).
- **Startup checks** (`StartupPropertiesValidator`): when the intake runs, `PROGRESSION_CJSCPPUID`, the broker URL
  and the topic are required; the startup line adds `hearingConfirmedIntake=running|stopped` and `progressionHost`.
- **`docker-compose.yml`** (fixes the DAST job): the app runs there under the `docker` profile, so the intake starts and
  needs the Progression system user. Added synthetic local `PROGRESSION_CJSCPPUID` and `PROGRESSION_URL` (host);
  without them the app stopped at startup and ZAP could not reach port 8083.
- README: "Hearing confirmed intake" section and the new settings; the local `bootRun` example sets
  `PROGRESSION_URL` / `PROGRESSION_CJSCPPUID` (replacing the unused `CP_MESSAGING_SYSTEM_USER`).

## The intake's own subscription

The intake has its own durable subscription, `service-cp-crime-results-enforcementworkflow.hearing-confirmed`,
with the gateway's selector. Its client id differs from the workflow's other listener, and with one replica the broker
lets only one connection consume. The gateway's old STE subscription
(`service-cp-crime-results-enforcementgateway.hearing-allocation`) has no consumer after this change, so it is deleted
on the STE broker at deployment (quickstart §4); events published in between are STE test events and are not needed.

## Differences from the gateway originals (file by file, comments aside)

- `ConfirmedHearingEvent`, `ProsecutionCaseDetails`: none
- `ProsecutionCaseClient`: setting keys `cp.progression.*` (same `PROGRESSION_URL` / `PROGRESSION_CJSCPPUID`) and
  the builder name
- `CourtroomOuCodeClient`: class name, setting keys `cp.reference-data.*` (same `REFERENCEDATA_*` variables), builder
- `HearingConfirmedEventListener` (was `HearingAllocationEventListener`): subscription and selector keys
  `cp.hearing-confirmed.*` (the intake's own subscription name; the gateway's selector)
- `HearingConfirmedJmsConfig` (was `HearingAllocationJmsConfig`): client id key (the intake's own id); starts with
  `spring.jms.listener.auto-startup`
  (`ARTEMIS_LISTENER_ENABLED`), as in the gateway
- `EnforcementHearingConfirmationService`: `EnforcementGatewayClient` for `LibraClient`, `CourtroomOuCodeClient`
  for `ReferenceDataClient`, the generated `ConfirmedHearing` (same four fields)
- `EnforcementGatewayClient.confirmHearing` vs the gateway's `LibraClient.confirmHearing`: calls the gateway instead
  of APIM (the gateway adds the subscription key); log lines name the gateway:
  `Enforcement gateway confirmedHearing accepted for caseUrn {} (HTTP {})`,
  `... failed for caseUrn {} with HTTP {}`, `... failed for caseUrn {}: {}`

**One deliberate logic change (defect fix):** a `null` entry in an event's case list made the per-case error
handling itself throw, so the cases after it were never confirmed (inherited from the gateway, found by the edge-case
tests). Such entries are now skipped. Only malformed events are affected; every gateway scenario passes unchanged.

**Log line renamed**: the received-event line is now `Hearing confirmed event received: name=…, jmsMessageId=…`
(the gateway logged `Hearing allocation event received: …`). QA should search for the new text.

Known gaps moved on purpose (feature 008 changes them): a failed Progression lookup counts as "not an enforcement
case", a failed send is only logged, and every message is acknowledged.

## Tests

- Copied: `HearingConfirmedEventListenerTest` (the gateway's `HearingAllocationEventListenerTest`, renamed),
  `ProsecutionCaseClientTest`, the gateway's
  `ReferenceDataClientTest` (as `CourtroomOuCodeClientTest`, class name only) and the 21 hearing-confirmed scenario
  folders (`src/test/resources/hearing-confirmed-scenarios/`, byte-identical)
- Ported with the same expectations: `EnforcementHearingConfirmationServiceTest`,
  `HearingConfirmedScenarioIntegrationTest`, `HearingConfirmedListenerIntegrationTest` (from
  `JmsListenersIntegrationTest`), `HearingConfirmedIntakeOffIntegrationTest` (from `PassiveDeploymentIntegrationTest`)
- Added: gateway 502, timeout and redirect not retried; events published while the intake is stopped handled exactly
  once; a second connection with the intake's client id refused; null/blank courtroom codes; empty replies; null case
  URN; missing lists; UK date past midnight; the builder's timeout and the packaged settings equal to the gateway's;
  edge cases: both wrapper keys, allocation flag null or text, empty/array/null payloads, null case entry, case without
  an id, the intake's start decided only by its own flag (`HearingConfirmedJmsConfigTest`)
- `NotificationFlowIntegrationTest`: now expects two listener containers (the intake has its own client id); the
  diagnostic listener is still the only one on `spring.jms.client-id`
- `HearingConfirmedIntakeOffIntegrationTest`: with the workflow's listeners off (`ARTEMIS_LISTENER_ENABLED=false`) the
  intake consumes and calls nothing

Results (`./gradlew clean build pmdMain pmdTest jacocoTestReport`):

- 980 tests + 265 simulator tests, none failing or skipped; PMD clean
- Coverage: 99.8% lines, 94.5% branches overall; every line and branch of the moved and new code covered

## Review

- Spec consistency: `/speckit-analyze` runs 1–5 (`specs/007-hearing-confirmed-to-workflow/analysis.md`), 0 critical
  and 0 high open. The last run checked this PR against the gateway, contract and `cpp-aks-deploy` changes: the intake's
  own subscription identity, same endpoint path and contract version, timeouts within budget, STE values complete.
- The `application.yaml` comment on the intake says it is turned on together with the gateway version that has no
  listener (that gateway PR goes with this one).

## Deployment

- `cpp-aks-deploy` (separate PR, STE only): comments only on the workflow side (no new value)
- Deploy together with the gateway PR's image (which has no listener). Check `hearingConfirmedIntake=running` at startup
  and one "Enforcement gateway confirmedHearing accepted for caseUrn …" for a new test hearing.
- Then delete the gateway's old durable subscription `service-cp-crime-results-enforcementgateway.hearing-allocation`
  on the STE broker (quickstart §4): it has no consumer any more and would keep collecting events.
- Roll back: redeploy the previous images with the previous STE values.
- SIT and production: not in this PR; this gateway version and the workflow go there together, behind the umbrella
  enforcement feature flag (feature 008).

## Before release

- Move to the published contract draft that documents the `502` (T035)
- The existing TEMP DIAGNOSTICS logging is still to be rolled back before main (not added to by this PR)

🤖 Generated with [Claude Code](https://claude.com/claude-code)
