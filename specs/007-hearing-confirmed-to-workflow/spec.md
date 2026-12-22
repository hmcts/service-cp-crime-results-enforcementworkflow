# Feature Specification: Move Hearing Confirmed from the Enforcement Gateway to the Workflow, As Is

**Feature Branch**: `007-hearing-confirmed-to-workflow` (spec folder only; the developer creates and manages git
branches. Workflow: `team/CCT-1222`; gateway and contract repo: `team/CCT-1222-V2`.)
**Jira**: [CIMD-4531](https://hmcts.atlassian.net/browse/CIMD-4531) (decision Q1). All four user stories are tracked
under it.
**Created**: 2026-12-17
**Status**: Draft
**Input**: User description: "Move the hearing-confirmed logic from the enforcement gateway to the enforcement workflow
as is, with no behaviour change, in its own PRs; feature 008 (exception handling) is regenerated after this is merged."

## Context

When Listing confirms or changes the court hearing of an enforcement case, Libra (GOB) must be told the hearing's
date, time and location. Today the **enforcement gateway** does all of this: it listens for the Listing events,
looks the case up in Progression, decides whether the case is an enforcement case, works out the court location from
Reference Data, and sends the confirmation to Libra.

On 16 Dec the Tech Lead and Architect agreed (CIMD-4531, Q1) that this logic belongs in the **enforcement workflow**,
and that the gateway should only forward calls to Libra. That matches the project rule that all enforcement decisions
live in the workflow and the gateway stays a thin connection point.

On 17 Dec the developer decided to make the move **on its own, before any exception-handling change**: the same
behaviour, in a different service. This keeps each change easy to review and keeps the move apart from new behaviour.
Feature 008 (exception handling) waits for this one and is regenerated after it is merged.

## Terms

- **Hearing-confirmed flow**: what happens after Listing publishes *hearing confirmed* (a hearing is first allocated)
  or *hearing updated* (an allocated hearing changes).
- **Confirmation**: the message sent to Libra for one enforcement case: case URN, court hearing location, date of
  hearing and time of hearing.
- **Intake**: the part of a service that receives the Listing events.
- **Switch-over**: the moment, per environment, when the gateway stops handling the events and the workflow starts.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Libra gets the same confirmations, now sent from the workflow (Priority: P1)

Listing confirms or updates a hearing that includes an enforcement case. With the workflow intake running, Libra receives
exactly the confirmation it receives today, with the same content, for the same cases, and under the same conditions.

**Why this priority**: This is the move itself. Nothing else in the feature matters unless the workflow reproduces
today's behaviour exactly.

**Independent Test**: Replay the same set of Listing events against today's gateway and against the workflow (with
the same Progression, Reference Data and Libra answers). The confirmations sent to Libra, and the cases skipped, are
identical.

**Acceptance Scenarios**:

1. **Given** a *hearing confirmed* event for a hearing with one enforcement case that has a case URN, **When** the
   workflow receives it, **Then** Libra gets one confirmation with that case URN, the courtroom's location code, and
   the date and time (UK local time, HH:mm) of the hearing's earliest sitting day.
2. **Given** a *hearing updated* event where the allocation (date, time or location) changed, or where the event does
   not say, **When** the workflow receives it, **Then** it is handled like a *hearing confirmed* event.
3. **Given** a *hearing updated* event that says the allocation did not change, **When** the workflow receives it,
   **Then** nothing is sent.
4. **Given** a hearing with several cases, some enforcement and some not, **When** the event is received, **Then** one
   confirmation is sent per enforcement case and none for the others.
5. **Given** a hearing whose room has no location mapping, or whose room is not yet known, or whose room lookup fails,
   **When** the confirmation is built, **Then** the court centre's own location code is used.
6. **Given** an event with no sitting day or no court centre code, **When** it is received, **Then** nothing is sent
   and a warning is logged.
7. **Given** an enforcement case with no case URN in Progression, **When** the event is received, **Then** no
   confirmation is sent for it and a warning is logged.

---

### User Story 2 - Today's failure behaviour is kept, unchanged, for review (Priority: P1)

Today, when something the flow depends on fails, the gateway logs it and carries on. The workflow does exactly the
same after the move. Fixing these gaps is the job of feature 008, not this one.

**Why this priority**: The developer's decision is that the move changes nothing. Reviewers need to see that known
gaps were moved on purpose, not introduced or fixed by accident.

**Independent Test**: Make each dependency fail in turn (Progression, Reference Data, the gateway, Libra) and compare
the outcome with today's gateway: the same cases are skipped or sent, the same things are logged, and the event is
acknowledged in every case.

**Acceptance Scenarios**:

1. **Given** Progression cannot be reached or answers an error for a case, **When** the event is processed, **Then**
   that case is treated as not an enforcement case (no confirmation) and the failure is logged.
2. **Given** the confirmation for one case fails (the gateway or Libra fails or does not answer), **When** this
   happens, **Then** the failure is logged, nothing is retried, and the other cases in the same event are still
   processed.
3. **Given** the event cannot be read at all, **When** it is received, **Then** the failure is logged and the event is
   acknowledged, not redelivered.

---

### User Story 3 - The gateway only forwards confirmations to Libra (Priority: P1)

The workflow sends each confirmation to the gateway, and the gateway forwards it to Libra unchanged. The gateway no
longer decides anything about hearing confirmations.

**Why this priority**: The workflow cannot reach Libra itself; every call to Libra goes through the gateway. Without
the forward, the workflow intake cannot work.

**Independent Test**: Send a confirmation to the gateway; Libra (stubbed) receives the same content, and the gateway
answers success. Make Libra fail or not answer; the gateway answers with a failure.

**Acceptance Scenarios**:

1. **Given** a valid confirmation, **When** the workflow sends it to the gateway, **Then** the gateway forwards it to
   Libra unchanged and answers success when Libra accepts it.
2. **Given** an invalid confirmation (a required field missing), **When** it reaches the gateway, **Then** the gateway
   rejects it without calling Libra.
3. **Given** Libra answers an error or does not answer, **When** the gateway forwards a confirmation, **Then** the
   gateway answers with a failure, and the workflow logs it (User Story 2).

---

### User Story 4 - Switch-over with no lost and no double confirmations (Priority: P2)

Each environment moves from the gateway to the workflow when this version of both is deployed there. At no point do
both services send confirmations for the same events.

**Why this priority**: Needed to go live safely, but it is an operations step that follows the code changes.

**Independent Test**: In one environment, with the gateway listener on and the workflow intake not running,
confirmations come from the gateway only. Switch: deploy the gateway version without the listener with the workflow.
Confirmations then come from the workflow only, through its own subscription.

**Acceptance Scenarios**:

1. **Given** the workflow's JMS listeners are switched off (`ARTEMIS_LISTENER_ENABLED=false`), **When** a Listing
   event is published, **Then** the workflow intake consumes nothing and calls nothing (as the passive gateway did).
2. **Given** an environment switching over, **When** the gateway version without the listener and the workflow run,
   **Then** each Listing event is handled by exactly one of them.
3. **Given** the gateway version of this feature is released, **When** it runs, **Then** the gateway no longer
   contains the listener, the hearing-confirmed decision logic, or the Progression and Reference Data lookups it used
   only for this flow (developer decision 2026-12-21: one gateway PR).

---

### Edge Cases

- A hearing spans several days: the earliest sitting day is used, whatever its position in the event.
- A sitting day near midnight UTC: the date and time sent are UK local time, so the date can differ from the UTC date.
- The same hearing's room is needed for several enforcement cases in one event: the location is looked up once.
- A hearing with no enforcement case: no location lookup, nothing sent.
- A `null` entry in the event's case list (malformed event): skipped; the other cases are still processed. In the
  gateway it ended the loop, so later cases were not confirmed (defect found by the 007 edge-case tests, 2026-12-21).
- An event that has neither the *confirmed* nor the *updated* payload: a warning, nothing sent, the event acknowledged.
- Events published in STE between the old gateway stopping and the workflow's own subscription first existing: not
  handled (test events; developer decision 2026-12-21). The gateway's old STE subscription is deleted on the broker.
- Two workflow replicas: the intake's fixed client id lets only one connect; the other retries without consuming.

## Requirements *(mandatory)*

### Functional Requirements

**Same behaviour in the workflow**

- **FR-001**: The workflow MUST receive Listing's *hearing confirmed* and *hearing updated* events from the same
  public event stream the gateway uses today, and only those two for this flow.
- **FR-002**: A *hearing updated* event MUST be processed only when it says the allocation changed, or does not say;
  when it says the allocation did not change, nothing is sent.
- **FR-003**: An event with no sitting day or no court centre code MUST be ignored with a warning.
- **FR-004**: For each case on the event, the workflow MUST look the case up in Progression and send a confirmation
  only when the case's prosecuting authority code is the enforcement code (the same configured code the workflow
  already uses for hearing results) and the case has a case URN; a case with no case URN MUST be skipped with a
  warning.
- **FR-005**: The court hearing location MUST be the room's location code from Reference Data when the hearing has a
  room and a mapping exists, and the court centre's code otherwise, including when the room lookup fails. It MUST be
  looked up at most once per event, and only when a confirmation is to be sent.
- **FR-006**: The date and time of the hearing MUST come from the earliest sitting day, in UK local time, with the time
  as hours and minutes.
- **FR-007**: The confirmation MUST carry exactly the four fields it carries today (case URN, court hearing location,
  date of hearing, time of hearing), with the same values today's gateway would send for the same inputs.

**Same failure behaviour (kept on purpose; changed later by feature 008)**

- **FR-008**: A Progression lookup that fails MUST be treated as "not an enforcement case", as today.
- **FR-009**: A confirmation that fails MUST be logged and not retried; a failure for one case MUST NOT stop the other
  cases of the same event.
- **FR-010**: Every event MUST be acknowledged after processing, including when processing failed; no event is
  redelivered because of a failure.
- **FR-011**: Logs MUST carry ids, the case URN, statuses and error class names only, as today: no event payload, no
  personal data, no error message text.

**Gateway**

- **FR-012**: The gateway MUST offer the confirmation forward already defined in its contract: it accepts a
  confirmation from the workflow, validates it against the contract, forwards it to Libra unchanged, answers success
  when Libra accepts it, and answers a failure when Libra fails or does not answer.
- **FR-013**: The forward MUST be reachable only inside the platform's internal network and called only by the
  workflow, with the same protection as the existing hearing-resulted forward (constitution VIII).
- **FR-014**: The same gateway change that adds the forward MUST remove the gateway's hearing-confirmed listener, its
  decision logic, and the Progression and Reference Data lookups and settings it used only for this flow (developer
  decision 2026-12-21: one gateway PR; see Assumptions).

**Switch-over**

- **FR-015**: The workflow intake MUST run only where the workflow's JMS listeners run (`docker` profile and
  `ARTEMIS_LISTENER_ENABLED`), as the gateway's listener did. Keeping all CCT-1222 enforcement logic off until go-live is
  the umbrella enforcement feature flag, delivered with feature 008 (developer decision 2026-12-21); 007 adds no separate intake flag.
- **FR-016**: In each environment, at most one consumer MUST handle the events at any time: the gateway version of this
  feature has no listener, and the intake's fixed client id lets only one workflow replica connect. The gateway's old
  durable subscription in STE MUST be deleted when this version is deployed there, so it does not keep collecting
  events (revised 2026-12-22: the intake has its own subscription, research R2).

### Key Entities

- **Hearing event**: Listing's *hearing confirmed* or *hearing updated* message: the court centre and room, the sitting
  days, the cases on the hearing, and (for *updated*) whether the allocation changed.
- **Case details**: what Progression says about a case: its prosecuting authority code and its case URN.
- **Confirmation**: the four fields sent to Libra for one enforcement case.

No data is stored by this feature: the flow stays stateless, as today.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: For the same events and the same answers from Progression, Reference Data and Libra, the workflow sends
  100% the same confirmations as today's gateway (same cases, same field values), checked by tests built from today's
  gateway scenarios.
- **SC-002**: Every failure case today's gateway has (Progression failure, room lookup failure, send failure, unreadable
  event) has the same outcome after the move, checked by a test each.
- **SC-003**: After the switch in an environment, zero confirmations are sent twice, and every event published once the
  workflow's subscription exists is handled (events from before it in STE are test events, not needed).
- **SC-004**: After the clean-up, the gateway contains no hearing-confirmed decision logic: its only hearing-confirmed
  role is the forward.
- **SC-005**: The workflow's and the gateway's full test suites, including integration tests, pass with none skipped or
  weakened; the gateway's new forward has its own integration test.

## Assumptions

- **No behaviour change** is the rule for every requirement. Where the workflow already has a piece that gives the
  same result (the enforcement authority code, the courtroom location lookup), it may be reused, provided the outcome
  is the same as today's gateway: for example, a room lookup failure still falls back to the court centre's code
  instead of failing the event.
- The gateway's contract already defines the confirmation forward. If it needs a small change so the forward can
  answer a failure, that change only documents responses; it does not change the confirmation itself.
- Today's gateway listener is off unless an environment turns it on (on in STE and SIT; production is passive). The
  gateway version of this feature has no listener, so an environment switches over when that version is deployed there
  with the workflow (STE in this feature).
- **One gateway PR (developer decision 2026-12-21)**: the forward and the clean-up (FR-012, FR-014) ship together. The
  enforcement changes on the gateway's `team/CCT-1222-V2` branch are not released to SIT yet, so SIT is not affected;
  in STE, events from earlier tests do not matter (QA sets up new cases after the deployment), so the events that wait
  in the subscription between the new gateway and the workflow intake may be handled late or purged.
- The gateway release branch (`team/CCT-1222-hearing-confirmed`) is discarded and not deployed to SIT (developer,
  2026-12-21). The gateway and the workflow of CCT-1222 always reach an environment together.
- No intake flag (developer decision 2026-12-21): an umbrella enforcement feature flag will keep all CCT-1222 enforcement
  logic (consuming public events and the other enforcement entry points) off in both services until go-live. It is
  specified and delivered with feature 008 (exception handling).
- Out of scope, in feature 008: retries, parking, failure kinds, newer-event-wins, saving before acknowledging, and
  treating Progression failures as retryable.
- The workflow's TEMP DIAGNOSTICS logging is unaffected by this feature and is still removed before main.
