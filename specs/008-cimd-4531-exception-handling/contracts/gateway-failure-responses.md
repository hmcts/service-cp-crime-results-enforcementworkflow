# Contract: enforcement gateway failure responses (O-4 interim values)

**Owner**: `api-cp-crime-results-enforcementgateway` (OpenAPI). This file is the proposed change. The contract repo
gets it as `info.version` **0.3.0** (draft during development; fixed before release, `validateApiSpecVersions`).
**Applies to**: `POST /hearingResulted` and `POST /confirmedHearing` (added by feature 007). Both answer 502
`LIBRA_CALL_FAILED` for every Libra failure today.

The body is the existing `ErrorResponse {error, message, details, timestamp, traceId}`. `details` keeps
`{libraStatus, errorCode, errorDescription}`, where Libra's `errorDescription` stays in the gateway's response only.
The workflow never stores or logs it (FR-025).

| Status | `error` | When (gateway's view) | Workflow's `FailureKind` |
|---|---|---|---|
| 200 | — | Libra answered 2xx with a valid body | (sent) |
| 400 | `INVALID_PAYLOAD` | The request fails the gateway's own validation (unchanged) | `REJECTED` |
| 422 | `LIBRA_REJECTED` | Libra/APIM answered 4xx other than 429 (400, 401, 403, 404, 409, 422, …), or 3xx (redirects are not followed: an APIM configuration problem; decided in implementation, 2026-12-22) | `REJECTED` |
| 502 | `LIBRA_INVALID_RESPONSE` | Libra answered 2xx but the body is empty, unreadable or incomplete | `OUTCOME_UNKNOWN` |
| 503 | `LIBRA_NOT_DELIVERED` | Connection refused, connect timeout, unknown host or a failed TLS handshake; or Libra/APIM answered 429 or a 5xx other than 504 | `NOT_DELIVERED` (only with this code or `ENFORCEMENT_DISABLED`; any other 503, e.g. from the mesh after the request reached the gateway, is `OUTCOME_UNKNOWN` in the workflow, except the mesh's "no healthy upstream") |
| 504 | `LIBRA_OUTCOME_UNKNOWN` | No reply within the read timeout, the connection broke after the request was sent, or APIM answered 504 (APIM gives up at 35 s, before the gateway's 40 s, while a slow Libra may still process it; developer decision 2026-12-22, implementation review RV-D1) | `OUTCOME_UNKNOWN` |

The workflow's own view of the gateway (`EnforcementGatewayClient`):

| Workflow sees | `FailureKind` |
|---|---|
| Gateway unreachable (connect refused, connect timeout, unknown host) | `NOT_DELIVERED` |
| Gateway read timeout (50 s) | `OUTCOME_UNKNOWN` |
| 503 with `error` `LIBRA_NOT_DELIVERED` or `ENFORCEMENT_DISABLED`, or the mesh's "no healthy upstream" | `NOT_DELIVERED` |
| Any other 503 (e.g. from the mesh after the request reached the gateway; implementation review RV-D2) | `OUTCOME_UNKNOWN` |
| 400, 422 | `REJECTED` |
| 3xx, or any status not in the table above | `OUTCOME_UNKNOWN` |

`LIBRA_CALL_FAILED` (502 for everything) is retired. Tests in the gateway cover each row, and a workflow contract test
validates each stubbed error body against the published schema.
