# Quickstart: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

## 1. Settings

**Workflow**: no new environment variable; the intake runs with the workflow's JMS listeners (`ARTEMIS_LISTENER_ENABLED`).
The umbrella enforcement feature flag comes with feature 008. Reused: `ARTEMIS_BROKER_URL`, `ARTEMIS_USER`,
`ARTEMIS_PASSWORD`, `PROGRESSION_URL`, `PROGRESSION_CJSCPPUID`, `REFERENCEDATA_URL`, `REFERENCEDATA_CJSCPPUID`,
`ENFORCEMENT_AUTHORITY_CODE`, `ENFORCEMENT_GATEWAY_URL`. The subscription identity (client id, subscription name,
selector) is fixed in `application.yaml`; it is the intake's own ([contracts/hearing-confirmed-subscription.md](contracts/hearing-confirmed-subscription.md)).

**Gateway** (one PR, developer decision 2026-12-21): nothing new; `POST /confirmedHearing` uses the existing
`LIBRA_APIM_BASE_URL`, `LIBRA_APIM_SUBSCRIPTION_KEY` and Libra timeouts. The listener and its settings are removed:
`PROGRESSION_*`, `REFERENCEDATA_*`, `ENFORCEMENT_AUTHORITY_CODE`, `ARTEMIS_*`, `ARTEMIS_LISTENER_ENABLED` and the HTTP
client timeouts are no longer read.

**Where**: all values live in `cpp-aks-deploy` (`ansible/group_vars/resultsenforcement{workflow,gateway}-service_values.yaml.j2`
shared, `ansible/group_vars/<env>/…` per environment, image tags in `helmsman_vars/<env>.env`). The developer raises
those PRs. Today the workflow is deployed only to STE. The gateway release branch (`team/CCT-1222-hearing-confirmed`) is
discarded; the gateway and the workflow of CCT-1222 always go to an environment together.

## 2. Local checks

```bash
# workflow
./gradlew clean build            # unit + integration tests (embedded Artemis, WireMock), PMD
./gradlew test --tests '*HearingConfirmed*'
# gateway (../service-cp-crime-results-enforcementgateway, team/CCT-1222-V2)
./gradlew clean build
./gradlew test --tests '*ConfirmedHearing*'
```

Expected: the 21 hearing-confirmed scenarios pass in the workflow with the same expectations as in the gateway; the
gateway's forward IT passes (200, 400, 502 for Libra error, 502 for no answer).

## 3. Before deploying to STE

- The workflow's `PROGRESSION_CJSCPPUID` may call Progression's case query (`progression.query.case`); in STE it is
  the same Vault secret the gateway used (research R4).
- The workflow can reach the gateway's `/confirmedHearing` (same route as `/hearingResulted`), and the gateway's
  deployment gives it no public route (spec FR-013).
- The environment uses one live Artemis broker for `public.event` (research R2).
- The workflow intake creates its own durable subscription
  `service-cp-crime-results-enforcementworkflow.hearing-confirmed` when it first connects; events published before that are not handled (test events).

## 4. STE deployment (one step, developer decision 2026-12-21)

1. Deploy the gateway PR and the workflow PR together, with the STE values (tasks T034): gateway listener and lookup
   settings removed.
2. Check the workflow log: the intake connects (`hearingConfirmedIntake=running` at startup), and "Hearing confirmed event
   received" for new events.
3. Delete the gateway's old durable subscription on the STE broker (Artemis console, or `artemis queue delete`). Artemis
   names its queue `<client id>.<subscription name>`, here
   `service-cp-crime-results-enforcementgateway.hearing-allocation.service-cp-crime-results-enforcementgateway.hearing-allocation`.
   It has no consumer any more and would keep collecting events for ever.
4. Confirm one hearing for a new test enforcement case: one "Enforcement gateway confirmedHearing accepted for caseUrn …"
   in the workflow log and one "Libra confirmedHearing callback (via APIM) accepted for caseUrn …" in the gateway log.

**Roll back**: redeploy the previous gateway and workflow images with their previous STE values. The previous gateway
recreates its old subscription when its listener starts; events published in between are not handled (test events).

**SIT and production** (outside this feature): this gateway version and the workflow are released there together, behind
the umbrella enforcement feature flag (feature 008); SIT's old gateway values are removed with that release.

## 5. Deployment record

| Environment | Date | Result |
|---|---|---|
| STE | | |
| SIT | | when this version is released to SIT, with the workflow |
| Production | | when this version is released to production, with the workflow |
