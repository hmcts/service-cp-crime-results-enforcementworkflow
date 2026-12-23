# ADR-007: One umbrella feature flag switches all CCT-1222 enforcement logic, as an environment variable

## Status

Proposed (2026-12-22, feature 008 task T001). For review by the Tech Lead. Open question O-5 (the answers while off,
the flag's scope across the other CCT-1222 contexts, and whether to use a platform feature-toggle service) may change
it.

## Context

The enforcement workflow and the enforcement gateway carry all the CCT-1222 enforcement logic: the hearing confirmed
intake, the public event listener for results and document generator events, the Function App's notification
endpoint, the enforcement jobs, and the gateway's forwards to Libra. Both services need to be deployable to every
environment, up to production, before enforcement goes live.

Feature 007 removed its own intake flag (developer decision, 2026-12-21) in favour of one switch for all of this. The
developer decided that the switch is delivered with feature 008 (FR-028), before any other 008 phase reaches an
environment beyond STE.

The HMCTS cloud-native guidance prefers Azure App Configuration for feature flags and asks for an ADR when a team
chooses a self-managed option such as a config map or environment variable. The results Function App already reads
its feature flags from Azure App Configuration. Neither the workflow nor the gateway has an App Configuration client
today.

## Decision (interim, until O-5 is answered)

1. One flag per service: `cp.enforcement.enabled`, environment variable `ENFORCEMENT_ENABLED`, default `false`.
2. While it is off:
   - the workflow starts no enforcement JMS listener (so no durable subscription is created or used), accepts no
     enforcement notification (interim answer: 503), runs no enforcement job and calls nothing;
   - the gateway forwards nothing to Libra (interim answer: 503 on `/hearingResulted` and `/confirmedHearing`).
3. The flag is read at startup; the startup line says `enforcement=on|off`. Changing it needs a restart.
4. `cpp-aks-deploy` sets `ENFORCEMENT_ENABLED: "true"` in STE only. The shared values file of each service sets `"false"` explicitly, so the off state is
   visible in every environment; an environment's own values file overrides the
   shared one.

## Alternatives considered

- **Azure App Configuration feature flags** (the managed option HMCTS prefers, already used by the Function App):
  flags can change without a redeploy and are managed in one place. Not chosen for the interim because it adds a new
  dependency and Managed Identity setup to both services, and the flag only needs to change once, at go-live. Stays
  open in O-5; if chosen, it replaces the environment variable with no change to what the flag switches.
- **One flag per flow**: rejected by the developer (overlapping switches).
- **The existing `ARTEMIS_LISTENER_ENABLED`**: not about enforcement, and it does not cover the HTTP entry points or
  the gateway.

## Consequences

- Both services can be released to every environment with enforcement off.
- Turning enforcement on or off needs a values change and a redeploy (or restart) per service and environment.
- While off, a notification from the Function App is answered 503, which the Function App may retry (feature 008,
  FR-026). O-5 decides whether that is the right answer.
- Events published while the flag is off are not consumed. A durable subscription that already exists keeps them
  until the flag is turned on.
- The flag works the same both ways, because it is read only at startup: a restart with `false` after `true` gives
  exactly the flag-off service. Every enforcement listener container factory sets `autoStartup` to
  `ARTEMIS_LISTENER_ENABLED && ENFORCEMENT_ENABLED` itself, the Notify reply processor is not created, the job
  executor is the paused one, and the notification endpoint (and the gateway's two endpoints) answer 503.
  `EnforcementDisabledIntegrationTest` checks the off state; `EnforcementSwitchedOffAfterOnIntegrationTest` checks
  off after on: with the durable subscriptions an earlier run left on the broker, new events stay queued, unconsumed,
  and nothing is called. Jobs already queued stay in the jobs table, not run. The stale-send sweepers still run;
  they only update the service's own rows (park an interrupted send, give a waiting confirmation a job again).
- While off, an existing durable subscription keeps collecting matching events on the broker. A long switch-off
  means a backlog that is processed when enforcement is turned back on; to discard it, the platform team removes
  the subscription (it is created again at the next start with the flag on).
