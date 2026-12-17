# Feature Specification: Enforcer code in the hearing result sent to GOB (CIMD-4256)

**Feature Branch**: `006-cimd-4256-enforcer-code` (directory only; the user manages git branches, so the speckit branch
hook was not run)
**Created**: 2026-12-16
**Status**: Implemented (2026-12-17, backfilled to Spec Kit after the fact — see "Note on process" below)
**Jira**: CIMD-4256 (parent epic CIMD-2862 "4. Post hearing results (outcome) back to enforcement"); depends on
CIMD-4336 (Closed — adds the `enforcerCode` prompt to the Warrant result definitions), CIMD-4456 (In Progress —
creates the 15-code fixed list), CIMD-4455 (In Progress — creates the DW result definition); CIMD-4335 (Withdrawn —
would have put a static `enforcerCode = 500` on ABDC's own payload construction, referenced by CIMD-4256 AC2 under
the alias CIMD-4592)
**Input**: User description: "in enforcementworkflow repository if I want to map the enforcerCode when I send result
to GOB .. I need to map the enforcerCode based on this story CIMD-4256, given the mapping of what the prompt is being
selected is being mapped to the fixed list 9977200c-deec-4155-bf36-230265965eb8 and lookup the code based on the
value by making the reference data calls."

## Note on process

This feature was implemented directly from an interactive chat-approved plan (`/home/ram/.claude/plans/...md`),
without first running `/speckit-specify` → `/speckit-plan` → `/speckit-tasks` → `/speckit-analyze`, and without the
CLAUDE.md-mandated implementation-plan HTML artifact being exported before coding started. This document set
(spec.md, plan.md, research.md, data-model.md, quickstart.md, contracts/, checklists/, tasks.md, analysis.md) and the
HTML artifact (`docs/pipeline/artifacts/009-cimd-4256-enforcer-code-plan.html`) were all written **after** the code
and its tests, to backfill the governance trail the constitution and CLAUDE.md require. Where this spec says a
requirement is met, it reflects code already written and tests already passing at the time of writing (verified
2026-12-17: `./gradlew compileJava compileTestJava` and `./gradlew :test` both green).

## Clarifications

### Session 2026-12-16 (user, interactive, before and during planning)

- Q: Should the service keep a configured list of CP result codes (e.g. "every Warrant shortCode") that gates
  whether `enforcerCode` is considered for a result? → A: **No.** "instead of result codes putting in configuration
  can you please check the result definition with the attribute `resultDefinitionGroup`: `Enforcement` and if the
  enforcerCode is present or not empty in the definition use it else use the prompt reference enforcerCode value from
  the results payload and map the code in the fixedlist using the fixedlistId of the result definition." This rules
  out both a CP-side shortCode list and a hardcoded ABDC-specific constant (CIMD-4335's "500"): the gate and the
  direct-value short-circuit are both read live from reference data, per result, every time.
- Q: Once the captured prompt's value and the fixed list are both available, how are they matched? → A: "the steps
  would be load the result definition, look for the promptId [the `enforcerCode`-referenced prompt entry], pick the
  fixedListId and load the fixedList from reference data and filter the value of the prompt and pick the code from
  the fixedList" — later confirmed unchanged: "for the d point try to match the fixedListId of the prompt result
  definition to match the id of the fixed list and map the prompt value from the hearing resulted payload and map it
  to the code." I.e. match `resultDefinition.prompts[].fixedListId` (where `reference == "enforcerCode"`) against the
  fixed list's own `id`, then match the judicial result's captured prompt `value` against that fixed list's
  `elements[].value` to read `elements[].code`.
- Resolved default (not asked, inferred from AC5 "not-in-fixed-lookup" and existing conventions): a result whose
  `enforcerCode` cannot be resolved makes the whole submission unsendable, through the existing
  `MappingResult.Failed` → `MAPPING_FAILED` path (same mechanism `JailDaysResolver`/`PaymentTermsMapper` already use),
  not a new bespoke `{decision, field, reason}` JSON shape as CIMD-4256 AC4/AC5 literally describe. See
  [research.md](research.md) R1.

## Context

When an enforcement hearing is resulted, Common Platform (CP) sends a hearing result request to GOB (Libra) for the
defendant's account (feature 001, CIMD-4246). GOB needs to know which enforcement agent the court assigned for a
Warrant result (`results[i].enforcerCode`, already declared `number` in the gateway's OpenAPI contract), but this
service has never populated it — every `HearingResult` is built without it.

CIMD-4336 added a mandatory `enforcerCode` prompt (a fixed-list prompt, "FIXL") to the Warrant result definitions
(BWTD, BWTU, CLAMPO, CW, NBWT, S136, and DW once CIMD-4455 creates it); the court user picks a label from a 15-code
fixed list that CIMD-4456 is creating (600, 801–806, 900–907). CIMD-4335 would instead have auto-populated ABDC's own
`enforcerCode = 500` directly on its result-definition payload, with no user prompt at all — that story shows
**Withdrawn** in Jira, but per the clarification above this service still reads a direct value defensively from
reference data rather than hard-coding 500, in case it (or an equivalent) is live.

**Per the user's explicit direction, nothing about which result codes get an `enforcerCode` is hard-coded in this
service.** It is driven entirely by what reference data says about each result's own definition, read live for every
judicial result on the share — see "How it works" in [plan.md](plan.md).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A Warrant result's selected enforcer code reaches GOB (Priority: P1)

A court user results a Warrant-type result (e.g. BWTD) and picks an enforcer from the `enforcerCode` fixed-list
prompt CIMD-4336 added. When the result is shared, GOB receives the numeric code of the agent the court selected.

**Why this priority**: this is the core of CIMD-4256 (AC1, AC7); without it GOB cannot tell which enforcement agent
was assigned, and the ticket says such results "may be rejected by GOB" until it is sent (feature 001 Assumptions).

**Independent Test**: share a result whose reference-data definition has `resultDefinitionGroup = "Enforcement"`, an
`enforcerCode`-referenced FIXL prompt (with a `fixedListId`), and a captured prompt value that matches one of that
fixed list's `elements[].value`; check the request GOB receives carries that element's `code` as `enforcerCode`.

**Acceptance Scenarios** (CIMD-4256 AC1, AC7):

1. **Given** a result whose definition's `resultDefinitionGroup` is `Enforcement` and has no direct `enforcerCode`
   value, **When** its `enforcerCode`-referenced prompt was captured with a value matching one element of the fixed
   list its prompt's `fixedListId` names, **Then** the request's matching `results[i].enforcerCode` is that element's
   `code`, as a number.
2. **Given** a share with more than one such result (for example CW and BWTU together), **When** the result is
   shared, **Then** each carries its own resolved `enforcerCode` on its own `results[i]` entry (AC7); a code shared by
   more than one result in the same submission is resolved once and reused for every result carrying it.

---

### User Story 2 - A result definition's own direct enforcer code is used without a prompt (Priority: P1)

Some result definitions (for example ABDC, per CIMD-4335/CIMD-4592, though that story is Withdrawn) carry their own
`enforcerCode` value directly in reference data, with no prompt for the court user to fill in at all. When such a
result is shared, GOB receives that value unchanged.

**Why this priority**: this is CIMD-4256 AC2; it is data-driven here rather than a CP-side "ABDC = 500" constant, so
it covers ABDC or any future such result definition without a code change the day reference data adds one.

**Independent Test**: share a result whose definition has `resultDefinitionGroup = "Enforcement"` and a non-blank
`enforcerCode` field of its own; check the request's matching `results[i].enforcerCode` is that value, with no fixed
list read at all.

**Acceptance Scenarios** (CIMD-4256 AC2):

1. **Given** a result whose definition's `resultDefinitionGroup` is `Enforcement` and whose own `enforcerCode` field
   is a non-blank number, **When** the result is shared, **Then** the request's matching `results[i].enforcerCode` is
   that value, and neither the prompt nor the fixed list is read for it.

---

### User Story 3 - A result that never supports an enforcer code never carries one, and never blocks the submission (Priority: P1)

A result whose definition is not in the `Enforcement` group is shared exactly as before: no `enforcerCode` is added
to its entry. Separately — and confirmed against the CRA-435 static-data patch after this feature first
shipped — several results genuinely are tagged `Enforcement` in real reference data (for example SUMM, AEC, ACNOTE,
REGF, REM, FSN, COLLO, MPSO, NOENF, WDN, TFOOUT) yet carry neither a direct `enforcerCode` value nor an
`enforcerCode`-referenced prompt of their own: reference data simply never gives these results an enforcer code.
Both cases get the same outcome — no `enforcerCode`, submission unaffected — never `MAPPING_FAILED`.

**Why this priority**: this is CIMD-4256 AC6, and it must hold without this service keeping its own list of which
short codes count as "Warrant" results, so that reference data stays the single source of truth (user's
clarification). It was corrected after first shipping an over-eager interpretation: an earlier version of this
resolver treated "Enforcement-group but no prompt configured" as a hard failure
(`ENFORCER_CODE_PROMPT_NOT_CONFIGURED`), which broke every one of the codes above — see research.md R10.

**Independent Test**: share a result whose definition's `resultDefinitionGroup` is anything other than `Enforcement`
(or absent); check its `results[i].enforcerCode` is left out of the JSON entirely (not sent as `null`). Separately,
share one of SUMM/AEC/ACNOTE/REGF/REM/FSN/COLLO/MPSO/NOENF/WDN/TFOOUT (or any other `Enforcement`-tagged result
definition with no direct value and no `enforcerCode` prompt); check the submission still maps successfully, with
`enforcerCode` simply absent.

**Acceptance Scenarios** (CIMD-4256 AC6):

1. **Given** a result whose definition's `resultDefinitionGroup` is not `Enforcement`, **When** the result is shared,
   **Then** its `results[i].enforcerCode` is omitted.
2. **Given** a result whose definition cannot be found in reference data at all, **When** the result is shared,
   **Then** it is treated the same as a non-Enforcement result for `enforcerCode` purposes (existing behaviour:
   without a definition it already has no `shortCode`/GOB code to carry one).
3. **Given** a result whose definition's `resultDefinitionGroup` includes `Enforcement` but carries neither a direct
   `enforcerCode` value nor an `enforcerCode`-referenced prompt (SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO,
   NOENF, WDN, TFOOUT, and any other result definition shaped the same way), **When** the result is shared, **Then**
   its `results[i].enforcerCode` is omitted and the submission is mapped and sent exactly as if that result were not
   in the `Enforcement` group at all — it is never recorded as `MAPPING_FAILED`.

---

### User Story 4 - An unresolvable enforcer code blocks the whole submission (Priority: P2)

When an Enforcement-group result's `enforcerCode` cannot be worked out — the prompt was never captured, was captured
twice with different values, the definition doesn't name a fixed list, or the captured value matches nothing in the
fixed list — the submission is not sent, and the reason is recorded.

**Why this priority**: this is CIMD-4256 AC4 (missing) and AC5 (not in the fixed lookup); it prevents an incomplete
or wrong agent code reaching a live GOB account.

**Independent Test**: share an Enforcement-group result whose `enforcerCode` prompt was never captured; check nothing
is sent to GOB and the submission is recorded as `MAPPING_FAILED` with a reason naming the missing value.

**Acceptance Scenarios** (CIMD-4256 AC4, AC5):

1. **Given** an Enforcement-group result whose `enforcerCode`-referenced prompt was never captured, **When** the
   result is shared, **Then** nothing is sent to GOB and the submission is recorded as unsendable
   (`ENFORCER_CODE_MISSING`), naming the result code only.
2. **Given** an Enforcement-group result whose `enforcerCode` prompt was captured more than once with different
   values, **When** the result is shared, **Then** nothing is sent and the submission is recorded as unsendable
   (`ENFORCER_CODE_CONFLICTING`).
3. **Given** an Enforcement-group result whose captured prompt value matches no element of its fixed list, **When**
   the result is shared, **Then** nothing is sent and the submission is recorded as unsendable
   (`ENFORCER_CODE_NOT_IN_LOOKUP`), naming the result code only, never the captured value (constitution IV).
4. **Given** an Enforcement-group result whose definition's own direct `enforcerCode` value is not a number, **When**
   the result is shared, **Then** nothing is sent and the submission is recorded as unsendable
   (`ENFORCER_CODE_UNREADABLE`).

> **Not a scenario here**: a result definition that names no `enforcerCode` fixed-list prompt at all, and carries no
> direct value either, is **not** unresolvable — it is a result that never supports an enforcer code (see User Story
> 3, scenario 3). `ENFORCER_CODE_PROMPT_NOT_CONFIGURED` existed briefly as a failure reason and was removed: it made
> SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO, NOENF, WDN and TFOOUT unsendable, which was wrong.

---

### Edge Cases

- **A result code shared by more than one `ResolvedResult` in the submission** (the same GOB code resulted at
  offence, defendant, case and hearing level, feature 001/003): `enforcerCode` is resolved once per distinct GOB code
  and reused for every entry carrying it, exactly like `jailDays`.
- **A `ResolvedCodes` with GOB codes but no matching `ResolvedResult`** (seen in several existing unit-test fixtures
  that use the 3-argument `ResolvedCodes` constructor, which defaults `results` to empty): treated as "no definition
  to check", so no `enforcerCode` is added — never a crash. See research.md R5 (a real bug caught and fixed before
  any test ran against it).
- **Duplicate fixed-list labels** (CIMD-4456's own table lists "No Bail Warrant" for both 801 and 901): not resolved
  by this feature; see Open Questions.
- **An `Enforcement`-group result definition with no direct value and no `enforcerCode` prompt** (SUMM, AEC, ACNOTE,
  REGF, REM, FSN, COLLO, MPSO, NOENF, WDN, TFOOUT, confirmed against the CRA-435 static-data patch): resolves to
  `None`, same as a non-Enforcement result — it does **not** make the submission unsendable. An earlier version of
  this feature treated this as `ENFORCER_CODE_PROMPT_NOT_CONFIGURED` and failed the submission; that was a bug, fixed
  after real reference data showed these codes are genuinely tagged `Enforcement` without ever carrying an enforcer
  code (research.md R10).
- **500 used for a non-ABDC result, or by any result other than through its own definition's direct value** (AC5's
  second scenario, "500 reserved for ABDC only"): **not independently enforced** by this service; see Assumptions.
- **`resultDefinitionGroup`/`enforcerCode` not yet present in real reference data** (CIMD-4335 is Withdrawn and the
  checked-in reference-data schema does not currently declare `enforcerCode`): the resolver treats either field as
  entirely optional/unknown-property-safe; with neither populated, every result's outcome is `None` (no
  `enforcerCode`, not a failure) — the same as today, until reference data catches up.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The system MUST read, for every distinct GOB result code in a submission, the reference-data result
  definition of a `ResolvedResult` carrying that code (reusing the existing per-`(resultDefinitionId, on)` cache the
  `shortCode` lookup already uses).
- **FR-002**: The system MUST NOT add `enforcerCode` to a result whose definition's `resultDefinitionGroup` is not
  equal to the configured value (default `Enforcement`), or whose definition cannot be found, and MUST NOT keep any
  CP-side list of result short codes for this purpose (AC6; user clarification).
- **FR-003**: When an Enforcement-group result definition carries its own non-blank `enforcerCode` value, the system
  MUST use that value directly, parsed to a number, with no prompt or fixed-list read (AC2; user clarification).
  Unparsable → unsendable (`ENFORCER_CODE_UNREADABLE`).
- **FR-004**: When an Enforcement-group result definition has no direct `enforcerCode`, the system MUST find, within
  that definition's own `prompts[]`, the entry whose `reference` equals the configured prompt reference (default
  `enforcerCode`), and read its `fixedListId`. Absent → the result simply does not support an enforcer code: the
  system MUST resolve it to `None` (no `enforcerCode`, field omitted) and MUST NOT make the submission unsendable
  for it — confirmed necessary by real reference data, where SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO, NOENF,
  WDN and TFOOUT are all `Enforcement`-tagged with no direct value and no such prompt.
- **FR-005**: The system MUST load the fixed list named by that `fixedListId` from reference data (matching the
  prompt's `fixedListId` against the fixed list's own `id` — there is no by-id filter on the reference-data endpoint,
  so every fixed list is read and matched client-side) and find the element whose `value` equals the result's
  captured `enforcerCode` prompt value (collected the same way `JailDaysResolver` collects a captured duration:
  distinct non-blank values across every `ResolvedResult` carrying the code). None captured → unsendable
  (`ENFORCER_CODE_MISSING`, AC4); more than one distinct captured value → unsendable (`ENFORCER_CODE_CONFLICTING`); no
  matching element → unsendable (`ENFORCER_CODE_NOT_IN_LOOKUP`, AC5).
- **FR-006**: The system MUST send the resolved `enforcerCode` as a number on every `results[i]` entry carrying that
  GOB code (AC7), and MUST leave the field out entirely (not `null`) for every other result (AC6).
- **FR-007**: Any `Unsendable` `enforcerCode` outcome MUST make the whole submission unsendable
  (`MappingResult.Failed` → `MAPPING_FAILED`), through the same mechanism as every other mapping failure in this
  service (`jailDays`, payment terms) — not a new bespoke `{decision, field, reason}` JSON shape, even though CIMD-4256
  AC4/AC5 describe one literally (clarification, "existing unsendable handling" convention).
- **FR-008**: Failure detail text MUST name the result code only, never the captured prompt value (constitution IV).

### Key Entities

- **Result definition** (reference data, extended): now also exposes `resultDefinitionGroup`, a direct `enforcerCode`
  value where reference data carries one, and `prompts[]` (each with a `reference` and, for a FIXL prompt, a
  `fixedListId`).
- **Fixed list** (reference data, new to this service): `{id, elements: [{code, value}]}`; the whole collection is
  fetched per `on` date (no by-id filter) and cached.
- **Enforcer code outcome** (`EnforcerCodeOutcome`, new): `None` (no result in the submission both is
  Enforcement-group and actually supports an enforcer code — whether because none are Enforcement-group at all, or
  because an Enforcement-group result's definition has neither a direct value nor an `enforcerCode` prompt), `Resolved`
  (one `enforcerCode` per GOB code that could be resolved), or `Unsendable` (reason + detail).

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Every Enforcement-group result whose `enforcerCode` can be resolved (directly or via its prompt and
  fixed list) carries that value on its `results[i]` entry; today: 0% (field was never populated).
- **SC-002**: 0 non-Enforcement-group results ever carry `enforcerCode`, with no CP-side shortCode list to keep in
  sync as reference data adds Warrant results (AC6).
- **SC-003**: Every Enforcement-group result whose `enforcerCode` prompt *is* configured but cannot be resolved (not
  captured, captured twice with different values, or not in the fixed list) makes its submission unsendable, with a
  reason naming the problem and never the captured value; 0 submissions sent with an invented or partial value. An
  Enforcement-group result whose definition simply has no `enforcerCode` prompt or direct value at all is not in this
  category (User Story 3, scenario 3) — 0 such submissions are made unsendable.
- **SC-004**: `./gradlew compileJava compileTestJava` and `./gradlew :test` are green with the unit tests across
  `EnforcerCodeResolverTest`, `ReferenceDataClientTest`, `HearingResultedRequestMapperTest`, including real-data-shaped
  fixtures (BWTD/ENFABDC real ids, prompt id and fixed-list id, the real duplicate-labelled fixed list) and the
  `ENFORCER_CODE_PROMPT_NOT_CONFIGURED`-removal fix.

## Assumptions

- **Scope**: this feature covers only `results[i].enforcerCode` itself. The CP↔GOB result-code renaming (feature
  001 FR-008, e.g. WC→DW) and the Enforcement-case/case-shape gating (feature 001 US2) are unchanged and out of
  scope here.
- **"500 reserved for ABDC only" (AC5's second scenario) is not independently enforced.** This service trusts
  reference data's own shape to keep the direct-value path (FR-003) and the prompt/fixed-list path (FR-004/FR-005)
  mutually exclusive per result definition: a definition either carries its own value or names a fixed-list prompt,
  not both in a way that would let 500 leak into a fixed-list-driven result. If CIMD-4335/CIMD-4592 and CIMD-4336 are
  both live for the same result definition, which one reference data lets this service see is reference data's
  decision, not a rule this service re-checks.
- **The fixed list CIMD-4456 describes may have duplicate `elements[].value` labels** (its own table lists "No Bail
  Warrant" for both 801 and 901). Until real reference data is checked, the match (FR-005) takes the first element
  whose `value` equals the captured prompt value; see Open Questions.
- **`resultDefinitionGroup` and a direct `enforcerCode`** are read as entirely optional, unknown-property-safe
  fields. `resultDefinitionGroup` is confirmed genuinely populated in real reference data (the CRA-435 static-data
  patch), but as a **comma-separated list** (e.g. `"Enforcement,bulkResulting"` on BWTD/BWTU/NBWT), not a single
  value — the resolver splits and strips it rather than comparing for exact equality. A direct `enforcerCode` value
  is not confirmed present on any real result definition as of this writing (CIMD-4335/CIMD-4592 is Withdrawn, and
  `cpp-context-reference-data`'s domain/command/event model has no `enforcerCode` field at all today, so even a
  populated value in the static-data patch would not reach this service unchanged). Separately, and confirmed from
  the same patch: several real result definitions (SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO, NOENF, WDN,
  TFOOUT) are tagged `Enforcement` yet have neither a direct value nor an `enforcerCode` prompt — this is normal, not
  a gap to fill, and must resolve to `None` rather than fail (User Story 3 scenario 3, FR-004).
- **No scenario-level (`ScenarioIntegrationTest`) end-to-end test was added** for this feature (see tasks.md,
  analysis.md): `ScenarioIntegrationTest`'s `stubReferenceData` helper only builds a `{id, shortCode}` reply today and
  has no fixed-list stub helper; extending it was not done as part of this backfill. Coverage today is unit-level
  only (`EnforcerCodeResolverTest`, extended `ReferenceDataClientTest`, extended `HearingResultedRequestMapperTest`).

## Open Questions

- **OQ-1 (partially resolved against the CRA-435 static-data patch, 2026-12-17)**: `resultDefinitionGroup` is
  genuinely populated, including `"Enforcement"` on the real Warrant result definitions (BWTD, BWTU, NBWT, CLAMPO,
  DW), but as a comma-separated list, not a single value — handled (see Assumptions). A direct `enforcerCode` value
  is **not** confirmed present on ABDC's (or any) real result definition, and `cpp-context-reference-data`'s own
  domain/command/event model has no `enforcerCode` field at all today — still to confirm with the BA/reference-data
  owner whether/when this path becomes live. Until then every Enforcement-group result without a prompt resolves to
  `None`, which is also now confirmed correct behaviour for results that never support an enforcer code at all
  (SUMM, AEC, ACNOTE, REGF, REM, FSN, COLLO, MPSO, NOENF, WDN, TFOOUT) — not a blocker to merging this code.
- **OQ-2 (confirmed against the CRA-435 static-data patch, 2026-12-17)**: the real fixed list's `elements[].value`
  labels are **not unique** — six pairs repeat across the 800-series and 900-series (e.g. "No Bail Warrant" for both
  801 and 901). FR-005's "first match" is exercised and asserted as current, intentional behaviour in
  `ReferenceDataClientTest`; whether a tie-break is actually wanted is still to confirm with the BA.
- **OQ-3 (recommended next step, not yet done)**: add a `ScenarioIntegrationTest` scenario (extending its
  `stubReferenceData`/`Scenario` shapes and adding a fixed-list stub) covering AC1 end-to-end, per constitution VII
  ("every flow MUST have an integration test"). See tasks.md T015–T017 (unchecked).
