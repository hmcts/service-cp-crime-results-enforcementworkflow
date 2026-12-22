# Contract: gateway `POST /confirmedHearing` (forward only, Q1)

**Owner**: `api-cp-crime-results-enforcementgateway` (operation `postConfirmedHearing` already in the spec, 0.2.0).
**Implemented by**: `service-cp-crime-results-enforcementgateway` (today it answers the generated 501).
**Called by**: the workflow's `CONFIRM_HEARING` task.

Request: the existing `ConfirmedHearing` schema. All fields are required:

| Field | Source (workflow) |
|---|---|
| `caseUrn` | Progression case (`prosecutionCaseIdentifier.caseURN`), passed through unchanged (constitution VI) |
| `courtHearingLocation` | The room's OU code from reference data, else the court centre code (CIMD-4667 rule) |
| `dateOfHearing` | Earliest sitting day, Europe/London date |
| `timeOfHearing` | Same sitting day, Europe/London `HH:mm` |

The gateway forwards the body unchanged to Libra `POST {LIBRA_APIM_BASE_URL}/confirmedHearing`, with the APIM
subscription key. Its answers:

- **200**: Libra answered 2xx. The body is Libra's reply as defined in the contract; the workflow reads only the status.
- **Errors**: as in [gateway-failure-responses.md](gateway-failure-responses.md).

The spec's documented responses change from `200, 202, 400` to `200, 400, 422, 502, 503, 504`. `202` is removed, since
it was never produced.

**Security (constitution VIII)**: the same mechanism as `POST /hearingResulted`: internal network only, with no public
ingress, and the caller is the workflow. The endpoint changes Libra's view of a hearing, so it MUST NOT be reachable
from outside the platform. The integration test asserts the endpoint exists and forwards. The ingress rule is part of
the gateway's Helm values review.

**Removed from the gateway** at cut-over: `HearingAllocationEventListener`, `HearingAllocationJmsConfig`,
`EnforcementHearingConfirmationService`, `ProsecutionCaseClient`, the gateway's `ReferenceDataClient` and the
`cp.messaging` listener settings (quickstart §5).
