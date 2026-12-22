# Contract: gateway `POST /confirmedHearing` (forward only)

**Owner**: `api-cp-crime-results-enforcementgateway` (OpenAPI, `postConfirmedHearing`, schema `ConfirmedHearing`).
**Implemented by**: `service-cp-crime-results-enforcementgateway` (this feature). **Called by**: the workflow only.

## Request

`POST /confirmedHearing`, `Content-Type: application/json`, body `ConfirmedHearing` (unchanged schema):

```json
{ "caseUrn": "<case URN>", "courtHearingLocation": "<OU code>", "dateOfHearing": "YYYY-MM-DD", "timeOfHearing": "HH:mm" }
```

All four fields are required.

## Behaviour

The gateway validates the body against the contract, then forwards it unchanged to APIM `/confirmedHearing` (`cppi-v4`,
onward to Libra) with the subscription key. It holds no rule about the case and stores nothing.

| Gateway answer | When | Body |
|---|---|---|
| `200` | APIM/Libra answered 2xx | none |
| `400 INVALID_PAYLOAD` | The body fails the contract (existing handler) | `ErrorResponse` |
| `502 LIBRA_CALL_FAILED` | APIM/Libra answered non-2xx, or gave no answer (existing handler, same as `/hearingResulted`) | `ErrorResponse`, `details.libraStatus` when Libra answered |

`202` stays in the contract but is not used. The workflow treats any non-2xx or no answer as "failed": it logs the
caseUrn and the status or exception class, and does not retry (spec FR-009). Telling the failure kinds apart is
feature 008.

## Contract change (documentation only, R8)

Add to `/confirmedHearing` in `openapi-spec.yml`:

```yaml
        '502':
          description: Libra (via APIM) failed or did not answer
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ErrorResponse"
```

Update the operation description: "Sent by service-cp-crime-results-enforcementworkflow when Listing confirms or
changes the hearing of an enforcement case; the gateway forwards it unchanged to APIM (operation
libra-confirmedhearing under cppi-v4)."

## Security (constitution VIII, spec FR-013)

Same mechanism as `POST /hearingResulted`: internal network only, no public ingress, called only by the workflow.
Token-based service authentication is the later step already agreed for `/hearingResulted` (Tech Lead).

## Timeouts

Gateway → APIM: connect 5 s, read 40 s (existing). Workflow → gateway: connect 5 s, read 50 s (existing). The gateway's
45 s total stays below the workflow's read (constitution V).
