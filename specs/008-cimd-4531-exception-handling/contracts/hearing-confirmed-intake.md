# Contract: workflow intake of listing events (hearing confirmed / updated)

**Producer**: CP listing context, on `public.event` (Artemis).
**Consumer**: the workflow's `HearingConfirmedEventListener` (feature 007): its own durable subscription and client id
`service-cp-crime-results-enforcementworkflow.hearing-confirmed`, `docker` profile, listener container factory
`HearingConfirmedJmsConfig`, selector (unchanged by this feature):

```
CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')
```

With this feature the listener hands each event to `HearingConfirmedIntake` (save first) instead of processing it at
once. Whether it consumes at all is decided by the umbrella enforcement feature flag (FR-028, research R14).

Fields read. The same as feature 007's `ConfirmedHearingEvent`, plus the hearing id and the event's creation time:

| Field | From |
|---|---|
| `_metadata.createdAt` | Envelope: orders events (newer wins, FR-021). Optional on CPP public events: when absent, the message's `JMSTimestamp` (found in implementation 2026-12-22) |
| `hearing.id` | `confirmedHearing.id` / `updatedHearing.id`, required (Listing's schema); an event without it is acknowledged with a warning |
| `hearing.courtCentre.code`, `.roomId` | Same object |
| `hearing.hearingDays[].sittingDay` | Earliest is used |
| `hearing.prosecutionCases[].id` | One `hearing_confirmation` row per case |
| `isNotificationAllocationFieldUpdated` | `hearing-updated` only; absent means true (as in the gateway) |

Rules:

- An event without a sitting day or a court centre code is acknowledged and ignored, with a warning, as feature 007
  does (the gateway's rule).
- **Save first, then acknowledge (FR-019)**: the rows and their jobs are written in the listener's call. If that
  fails, the listener throws, the message is not acknowledged, and Artemis redelivers it.
- No personal data is in these events' read fields; logs carry the hearing id, case ids and outcomes only.
