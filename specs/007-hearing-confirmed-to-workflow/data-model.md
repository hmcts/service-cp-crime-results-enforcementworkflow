# Data Model: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Feature**: [spec.md](spec.md) | **Research**: [research.md](research.md)

**Nothing is stored.** The flow stays stateless, as in the gateway today: no table, no migration, no job. Below are
the in-memory shapes the flow reads and builds, copied from the gateway unchanged.

## 1. Hearing event (`event/ConfirmedHearingEvent`, copied as is)

A projection of `public.listing.hearing-confirmed` (payload under `confirmedHearing`) and
`public.listing.hearing-updated` (payload under `updatedHearing`, plus the top-level `isNotificationAllocationFieldUpdated`).
Unknown fields are ignored.

| Field | Type | Use |
|---|---|---|
| `courtCentre.code` | string | Court centre OU code; required (else the event is ignored with a warning); fallback location |
| `courtCentre.roomId` | UUID, optional | Courtroom to look up in Reference Data |
| `hearingDays[].sittingDay` | date-time (UTC on the wire) | Earliest non-null one gives the date and time; required |
| `prosecutionCases[].id` | UUID | Each case is looked up in Progression |

## 2. Case details (`client/ProsecutionCaseDetails`, new in the workflow, same shape as the gateway's)

| Field | Source in the Progression reply | Rule |
|---|---|---|
| `prosecutionAuthorityOUCode` | `prosecutionCase.prosecutionCaseIdentifier.prosecutionAuthorityOUCode` | Enforcement when equal to `cp.enforcement.authority-code` |
| `caseUrn` | `prosecutionCase.prosecutionCaseIdentifier.caseURN` | Required; blank or missing → case skipped with a warning |

Any lookup failure or "not found" gives no details: the case is treated as not an enforcement case (FR-008).

## 3. Confirmation (generated `uk.gov.hmcts.cp.openapi.model.ConfirmedHearing`)

The contract's `ConfirmedHearing` schema, unchanged. The gateway's hand-written copy (`dto/ConfirmedHearing`) is deleted.

| Field | Value |
|---|---|
| `caseUrn` | The case details' case URN, unchanged (constitution VI) |
| `courtHearingLocation` | Courtroom OU code from Reference Data; otherwise the court centre code (no room, no mapping, lookup failed) |
| `dateOfHearing` | Earliest sitting day in `Europe/London`, as a date |
| `timeOfHearing` | Earliest sitting day in `Europe/London`, `HH:mm` |

## 4. Configuration added to the workflow

No intake flag (R3, revised 2026-12-21): the intake starts with the workflow's JMS listeners (`ARTEMIS_LISTENER_ENABLED`).
The umbrella enforcement feature flag comes with feature 008.

| Setting | Env var | Default | Meaning |
|---|---|---|---|
| `cp.hearing-confirmed.client-id` | — | `service-cp-crime-results-enforcementworkflow.hearing-confirmed` | The intake's own subscriber; not `spring.jms.client-id` (R2) |
| `cp.hearing-confirmed.subscription-name` | — | `service-cp-crime-results-enforcementworkflow.hearing-confirmed` | The intake's own durable subscription (R2) |
| `cp.hearing-confirmed.selector` | — | `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')` | Same selector as the gateway (R2) |
| `cp.hearing-confirmed.http-client.connect-timeout-ms` / `read-timeout-ms` | `HEARING_CONFIRMED_CONNECT_TIMEOUT_MS` / `HEARING_CONFIRMED_READ_TIMEOUT_MS` | `10000` / `10000` | The gateway's timeouts for the Progression and courtroom lookups (R4) |

Reused as they are: `cp.messaging.public-event-topic`, `cp.enforcement.authority-code`, `cp.progression.*`,
`cp.reference-data.*`, `cp.enforcement-gateway.*`.
