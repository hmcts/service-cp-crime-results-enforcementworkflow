CIMD-4531 Forward POST /confirmedHearing to Libra; hearing confirmed logic moved to the workflow

## Summary

The enforcement gateway becomes a pure forwarder for hearing confirmations. It now implements the contract's
`POST /confirmedHearing`, called by the workflow, and forwards each confirmation unchanged to APIM/Libra. The
hearing-allocation listener, the confirmation logic and the Progression and Reference Data lookups are removed: they
now run in the workflow, copied as is.

- Jira: CIMD-4531 (decision Q1: hearing confirmed logic lives in the workflow; the gateway only forwards)
- Spec: `service-cp-crime-results-enforcementworkflow/specs/007-hearing-confirmed-to-workflow/`
- Goes with: the workflow PR (`team/CCT-1222`), the contract PR (`502` documented on `/confirmedHearing`,
  `team/CCT-1222-V2`) and the `cpp-aks-deploy` PR (STE values)
- One PR for the forward and the clean-up (developer decision 2026-12-21): this branch's enforcement changes are not
  released to SIT yet, and STE test events from before the deployment are not needed

## Added: `POST /confirmedHearing`

- Validated against the contract (`ConfirmedHearing`, four required fields): 400 `INVALID_PAYLOAD` otherwise,
  415 for a wrong content type; APIM is not called
- Forwarded unchanged to APIM (`libra-confirmedhearing` under `cppi-v4`) with `Ocp-Apim-Subscription-Key`
- 200 when APIM answers any 2xx
- 502 `LIBRA_CALL_FAILED` when APIM answers non-2xx (including 3xx, not followed) or does not answer, with
  `details.libraStatus` (null when no answer), as `POST /hearingResulted`
- `LibraClient.confirmHearing` (name kept): the call the listener made before (same JSON, header and log lines:
  `Libra confirmedHearing callback (via APIM) accepted for caseUrn {} (HTTP {})` / `... failed ...`), but it throws
  `LibraCallException` so the endpoint can answer 502. Error bodies are never logged.
- Access as `/hearingResulted`: in-cluster only, called by the workflow (the ingress route stays inert)

## Renamed: `HearingResultedController` → `EnforcementHearingController`

The contract tags both operations `enforcement-hearing`, so they are generated into one interface,
`EnforcementHearingApi`. Only one controller can implement it (a second would map `/hearingResulted` twice), so the
existing controller now serves both endpoints and is named after the interface. Its test class is renamed the same
way; no behaviour change.

## Removed (now in the workflow)

- `messaging/HearingAllocationEventListener`, `messaging/HearingAllocationJmsConfig`
- `service/EnforcementHearingConfirmationService`, `event/ConfirmedHearingEvent`
- `client/ProsecutionCaseClient`, `client/ProsecutionCaseDetails`, `client/ReferenceDataClient`
- The hand-written `dto/ConfirmedHearing` (the generated contract model is used)
- The default `restClientBuilder` (only the Libra builder remains)
- Settings: `spring.artemis`, `spring.jms`, `cp.messaging`, `cp.progression`, `cp.referencedata`, `cp.enforcement`,
  `cp.http-client`, and `management.health.jms`
- Dependencies: `spring-boot-starter-artemis`, `artemis-jakarta-server` (test), the `javax.jms` exclusions
- `StartupPropertiesValidator`: no system users to check any more; logs `Effective configuration. libraApimHost=…`
- Tests: `JmsListenersIntegrationTest`, `PassiveDeploymentIntegrationTest`, `HearingConfirmedScenarioIntegrationTest`
  and its 21 scenario folders, `HearingAllocationEventListenerTest`, `EnforcementHearingConfirmationServiceTest`,
  `ProsecutionCaseClientTest`, `ReferenceDataClientTest`. Their copies run in the workflow with the same expectations.

## Unchanged

- `POST /hearingResulted`, its tests and its 35 scenarios. `GatewayIntegrationTestBase` keeps only its HTTP parts
  (no broker, no `docker` profile).

## Tests

- `ConfirmedHearingGatewayIntegrationTest` (new, 12 cases): 200 and 202 forwarded unchanged with the subscription key;
  an unknown extra field dropped; 400 for a missing or null field, a malformed or empty body and an invalid date; 415
  for a wrong content type (APIM not called); 502 with Libra's status (500, 401); 502 on no answer; no retry; APIM's
  error body not logged
- `LibraClientTest`: `confirmHearing`: same JSON and key, accepted, Libra failure, redirect, error body not
  logged, no answer
- `EnforcementHearingControllerTest` (renamed from `HearingResultedControllerTest`): forward and 502 for
  `/confirmedHearing`
- `StartupPropertiesValidatorTest`, `RestClientConfigTest`: updated for the removed settings

Results (`./gradlew clean build pmdMain pmdTest jacocoTestReport`):

- 140 tests, none failing or skipped; PMD clean
- Coverage: 95.4% lines, 91.2% branches; `confirmHearing`, the controller and the error handler fully
  covered (the remaining misses are in the existing `resultHearing`)

## Reviewer notes

- The shared error handler's texts mention "hearing-result" for this endpoint too ("Request does not match the
  HearingResultedRequest contract", "Libra hearing-result call failed…"). Changing them would change
  `/hearingResulted`'s answers; left for feature 008 (failure kinds). The workflow logs only the status.
- The new IT's WireMock runs without plain HTTP/2, as the existing IT base does: the JDK client's h2c upgrade makes
  WireMock reset streamed POST bodies. Real APIM is HTTPS.

## Review

- Spec consistency: `/speckit-analyze` runs 1–5 (in the workflow repo,
  `specs/007-hearing-confirmed-to-workflow/analysis.md`), 0 critical and 0 high open. The last run checked this PR
  against the workflow, contract and `cpp-aks-deploy` changes: the workflow has its own subscription (this service's
  former STE subscription is deleted at deployment), both services use `/confirmedHearing` from contract
  `0.0.0-0d0af98`, the documented responses
  (200, 202, 400, 502) match this endpoint, and the workflow's 50 s read outlasts this service's 45 s towards APIM.

## Deployment

- `cpp-aks-deploy` (separate PR, STE only): `ARTEMIS_LISTENER_ENABLED`, `PROGRESSION_*` and `REFERENCEDATA_*` (with
  the query-api URLs) removed from the STE gateway values; the workflow's STE intake turned on.
- Shared gateway values: comments only. `ARTEMIS_BROKER_URL`, the `docker` profile, one replica and SIT's gateway
  values stay for now: the gateway release branch (`team/CCT-1222-hearing-confirmed`) is discarded, and they are
  cleaned up when this version is released to SIT with the workflow, behind the umbrella enforcement feature flag
  (feature 008).
- Deploy to STE together with the workflow PR. Either order is safe: an older gateway image without
  `ARTEMIS_LISTENER_ENABLED` starts passive.
- After deploying, delete this service's old durable subscription
  `service-cp-crime-results-enforcementgateway.hearing-allocation` on the STE broker (the workflow has its own); it has
  no consumer any more.
- Roll back: redeploy the previous images with the previous STE values.

## Before release

- Move to the published contract draft that documents the `502` (T035)

🤖 Generated with [Claude Code](https://claude.com/claude-code)
