# Contract: `enforcement_area` reference-data lookup (CIMD-4389 / CIMD-4831) — CONFIRMED

This dependency is no longer open. CIMD-4831 (the ticket that added a full enforcement-area query to reference
data) confirmed the shape, and `EnforcementAreaClient` and `ReferenceDataClient` were updated to match it. The
request path, response field and error handling this file previously *assumed* (`GET
.../enforcement-area/internal/{divisionCode}`, a `teamEmail` field) do not exist and were never implemented against;
they are replaced below by the real contract.

## Request

`GET` by Division Code, the same `enforcement_area` endpoint {@link uk.gov.hmcts.cp.client.ReferenceDataClient}
already uses for CIMD-4640 (`findAccountDivisionCodeByPostcode`/`findAccountDivisionCodeByLjaCode`) - not a separate
target system or a separate path:

```text
GET {ENFORCEMENT_AREA_URL}/referencedata-query-api/query/api/rest/referencedata/enforcement-area?accountDivisionCode={divisionCode}
Accept: application/vnd.referencedata.query.enforcement-area.v2+json
CJSCPPUID: {cjscppuid}
```

`accountDivisionCode` is only honoured when neither `postcode` nor `localJusticeAreaNationalCourtCode` is also
supplied (cpp-context-reference-data's `EnforcementAreaQueryView.getEnforcementArea`); this client never supplies
either of those alongside it.

## Response (fields this feature reads)

| Field | Meaning | Used by this feature? |
|---|---|---|
| `email` | the enforcement area's own contact email | Yes - this *is* the team inbox address (`team_email` on `enforcement_result_notification`); reference data has no separate `teamEmail` field |
| `accountDivisionCode` | echo of the lookup key | No - never trusted back as authoritative; `area` is always computed locally from the Confiscation Division Code set (FR-003) |

Every other field in the v2 response (phone, address, payment-queries address, bank details, `ncesArea`,
`ncesNotificationEmail`, `areaName`, ...) is read by `service-cp-crime-results-enforcementworkflow` for CIMD-4831's
`enforcementAreaDetails` (a different feature, same lookup) but not by feature 005.

## Error handling (mirrors `ReferenceDataClient`'s existing pattern)

| Outcome | Handling |
|---|---|
| 404 / 400 (confirmed no match, or an enforcement area found with no usable email) | `Optional.empty()` → row transitions to `INBOX_NOT_FOUND` (FR-006), not cached |
| Any other HTTP error, timeout, connection failure | `EnforcementAreaUnavailableException` (unchecked, the same CIMD-4640 class - no longer a separate `TeamInboxUnavailableException`) → **transient**, retried like every other external call in this codebase - must **not** collapse into `INBOX_NOT_FOUND` |

## History

Superseded content kept for context only: this file originally documented an *assumed, unconfirmed* shape
(`/enforcement-area/internal/{divisionCode}`, `teamEmail`) per constitution Principle IX, with the reference-data
team named as owner of resolving it (plan.md Dependency D1). That assumption was replaced wholesale once CIMD-4831
confirmed the real contract above - it was never a partial match to be merged, so nothing of the old assumption
carries forward.
