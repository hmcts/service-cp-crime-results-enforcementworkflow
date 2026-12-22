# Contract: the hearing confirmed subscription (events the workflow consumes)

**Publisher**: Listing (`cpp-context-listing`), on the CP `public.event` topic. **Consumer**: the workflow, through its own
durable subscription (research R2). The gateway version of this feature has no listener.

## Subscription identity

| Item | Value |
|---|---|
| Topic | `public.event` (`cp.messaging.public-event-topic`) |
| Client id | `service-cp-crime-results-enforcementworkflow.hearing-confirmed` |
| Durable subscription name | `service-cp-crime-results-enforcementworkflow.hearing-confirmed` |
| Selector | `CPPNAME IN ('public.listing.hearing-confirmed','public.listing.hearing-updated')` |
| Profile | `docker` only |
| Started when | with the workflow's JMS listeners (`ARTEMIS_LISTENER_ENABLED`); the umbrella enforcement feature flag comes with feature 008 |

The broker accepts one connection per client id, so only one replica consumes at a time. Changing the selector or the
names creates a new subscription; the old one keeps collecting events until it is deleted on the broker. In STE, the
gateway's former subscription `service-cp-crime-results-enforcementgateway.hearing-allocation` is deleted when this version is deployed (quickstart §4).

## Events

| `CPPNAME` | Payload key | Processed when |
|---|---|---|
| `public.listing.hearing-confirmed` | `confirmedHearing` | always |
| `public.listing.hearing-updated` | `updatedHearing` | `isNotificationAllocationFieldUpdated` is `true` or absent |

Neither key: a warning, nothing sent. Fields read: see [data-model.md](../data-model.md) §1. The message body is never
logged: only the event name, the JMS message id, case ids, the case URN, statuses and exception class names.

## Acknowledgement (unchanged, FR-010)

Every message is acknowledged after processing, also when processing failed (the listener catches every failure and
logs its class). Nothing is redelivered. Saving before acknowledging is feature 008.
