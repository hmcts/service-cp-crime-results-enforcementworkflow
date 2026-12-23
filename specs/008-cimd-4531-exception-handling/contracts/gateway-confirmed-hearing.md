# Contract: gateway `POST /confirmedHearing` (forward only, Q1): its failure answers

**Owner**: `api-cp-crime-results-enforcementgateway` (operation `postConfirmedHearing`, 0.2.0).
**Implemented by**: `service-cp-crime-results-enforcementgateway`, `EnforcementHearingController.postConfirmedHearing`
(feature 007: forwards to Libra; any failure answers 502 `LIBRA_CALL_FAILED`, as `/hearingResulted`).
**Called by**: today feature 007's `EnforcementHearingConfirmationService`; with this feature, the `CONFIRM_HEARING`
task.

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

The spec's documented responses change from `200, 202, 400, 502` (feature 007) to `200, 400, 422, 502, 503, 504`.
`202` is removed, since it was never produced.

**Security (constitution VIII)**: the same mechanism as `POST /hearingResulted`: internal network only, with no public
ingress, and the caller is the workflow (feature 007, its FR-013). The endpoint changes Libra's view of a hearing, so
it MUST NOT be reachable from outside the platform. This feature changes only its failure answers.

**Removed from the gateway** by feature 007: `HearingAllocationEventListener`, `HearingAllocationJmsConfig`,
`EnforcementHearingConfirmationService`, `ProsecutionCaseClient`, the gateway's `ReferenceDataClient` and the
`cp.messaging` listener settings.
