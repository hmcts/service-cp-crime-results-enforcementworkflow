# Contract: workflow intake of listing events (hearing confirmed / updated)

**Producer**: CP listing context, on `public.event` (Artemis), the same events the gateway consumes today.
**Consumer**: the workflow's existing `PublicEventLoggingListener` (durable subscription, `docker` profile, one
client id). Its selector `cp.messaging.selector` is widened with:

```
OR CPPNAME IN ('public.listing.hearing-confirmed', 'public.listing.hearing-updated')
```

(Superseded 2026-12-21: feature 007 moved the intake as is, with its own subscription and **no intake flag**; the
umbrella enforcement feature flag, FR-028 / research R14, decides whether it consumes. To be regenerated after 007.)

Fields read. The same as the gateway's `ConfirmedHearingEvent` today, plus the hearing id and the event's creation time:

| Field | From |
|---|---|
| `_metadata.createdAt` | Envelope: orders events (newer wins, FR-021) |
| `hearing.id` | `confirmedHearing.id` / `updatedHearing.id` |
| `hearing.courtCentre.code`, `.roomId` | Same object |
| `hearing.hearingDays[].sittingDay` | Earliest is used |
| `hearing.prosecutionCases[].id` | One `hearing_confirmation` row per case |
| `isNotificationAllocationFieldUpdated` | `hearing-updated` only; absent means true (as in the gateway) |

Rules:

- An event without a sitting day or a court centre code is acknowledged and ignored, with an info log. This is the
  gateway's rule.
- **Save first, then acknowledge (FR-019)**: the rows and their jobs are written in the listener's call. If that
  fails, the listener throws, the message is not acknowledged, and Artemis redelivers it.
- No personal data is in these events' read fields; logs carry the hearing id, case ids and outcomes only.
