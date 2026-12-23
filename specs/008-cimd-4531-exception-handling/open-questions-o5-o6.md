# Open questions O-5 and O-6 for the Tech Lead (feature 008, task T010)

**Ticket**: CIMD-4531. **Context**: the umbrella enforcement feature flag (FR-028) is implemented with the interim
answers below (ADR-007, Proposed), so both services can be deployed with enforcement off. The answers decide whether
anything changes before go-live.

## O-5: the umbrella enforcement feature flag

Implemented now: `ENFORCEMENT_ENABLED` per service (workflow and gateway), default off, `"true"` in STE only. While off,
the workflow starts no enforcement listener and runs no job, and every enforcement endpoint answers
`503 ENFORCEMENT_DISABLED`.

1. **Answer while off.** The workflow's `POST /enforcement-notifications` answers 503 while enforcement is off. The
   results Function App retries 5xx (FR-026), so it would keep retrying every share in an environment where
   enforcement is off. Should the answer be:
   - (a) 503, and the Function App stops calling while its own flag is off (it already has feature flags), or
   - (b) 202 without storing anything (the share is dropped silently), or
   - (c) another status the Function App does not retry (for example 409 or 422)?
2. **Scope.** Should the same flag also switch the other CCT-1222 contexts (hearing-nows' enforcement NOWs, the
   results Function App's enforcement trigger), or does each keep its own flag, set together at go-live?
3. **Mechanism.** Is an environment variable per service acceptable, or should the flag live in Azure App
   Configuration (the managed option HMCTS guidance prefers, already used by the Function App)? The latter needs an App
   Configuration client and Managed Identity in both services.

## O-6: retention

Feature 008 adds a `hearing_confirmation` table (one row per case and hearing: ids, court codes, the sitting day,
status codes; no personal data) and keeps parked jobs in the jobs table until support restarts them.

4. How long should hearing confirmation rows be kept after they are sent (or found not to be enforcement cases)?
5. How long may a parked job stay before it must be resolved or removed, and who removes it?
6. Do the existing enforcement records (notifications, submissions, team email records) need a retention period too?
   None is defined today.
