# GOB (Libra) simulator

A non-live simulator of three endpoints of the vendor Libra Gateway hearing-event API
(`POST /auth/token`, `POST /hearing`, `POST /hearing/result`), so CP can exercise the enforcement
hearing-result flow without waiting for the real Libra integration.

## What it is not

- **Not an authentication implementation.** `/auth/token` issues a token to anyone who asks —
  credentials are not checked, because the contract declares no client registry. What *is*
  enforced is that the token came from here: `/hearing` and `/hearing/result` require
  `Authorization: Bearer <token>` naming a token this instance issued and has not expired, and
  return 401 otherwise. See [ADR-004](../docs/pipeline/adrs/004-enforce-issued-bearer-tokens.md).
  403 remains unreachable — there are no roles or scopes to violate.
- **Not a shape the real Libra necessarily returns.** It follows the **published OpenAPI
  contract** bundled at
  [`src/main/resources/openapi/libra-gateway-hearing-events-v0.6.0.yml`](src/main/resources/openapi/libra-gateway-hearing-events-v0.6.0.yml)
  — **not** the CIMD-4372 ticket's example response bodies, which do not validate against that
  contract. See [ADR-002](../docs/pipeline/adrs/002-contract-over-ticket-examples.md) for why, and
  [pipeline artifact 001](../docs/pipeline/artifacts/001-libra-v030-contract-gaps.html) for the
  full gap analysis. If you are building against this simulator expecting the ticket's nested
  shapes (e.g. `accountWarrantNumber` as an object), you will be surprised — the contract wins.
- **Not part of the service artefact.** It builds and ships as its own boot jar. It is never
  published and never copied into the root `Dockerfile`'s image. See
  [ADR-001](../docs/pipeline/adrs/001-enforcement-workflow-simulator-subproject.md).
- **Not deployable to a live environment**, by design — see "Guard layers" below.

## How to run it

```bash
SPRING_PROFILES_ACTIVE=enforcement-workflow-simulator ./gradlew :enforcement-workflow-simulator:bootRun
```

Listens on port `8091` (override with `SERVER_PORT`). The `enforcement-workflow-simulator` profile is the default
if `SPRING_PROFILES_ACTIVE` is unset (see `src/main/resources/application.yaml`), but the guard
below requires it to be present explicitly among the active profiles in any environment that sets
its own profile list.

Every call to `/hearing` or `/hearing/result`, rejected ones included, writes two INFO lines to
stdout: `Hearing request received` and `Hearing response sent`. The bodies appear as nested JSON
in `requestBody` / `responseBody`, so you can pipe the output through `jq`:

```bash
... bootRun | grep '^{' | jq 'select(.message | startswith("Hearing ")) | {message, status, requestBody, responseBody}'
```

Logging full bodies deliberately deviates from the logging standard; see
[ADR-005](../docs/pipeline/adrs/005-log-hearing-request-response-bodies.md). The `Authorization`
header is never logged.

## Guard layers — why it cannot start in a live environment

Three independent layers, so a single mistake in any one of them does not put fabricated court
data into a real environment:

1. **Nothing packages it.** The root `Dockerfile` is `COPY build/libs/*.jar`, which is
   root-project-relative. `:enforcement-workflow-simulator`'s boot jar lands in `enforcement-workflow-simulator/build/libs/`, which
   that `COPY` cannot reach. The simulator has no path into the service's container image.
2. **A profile allow-list.** `application.yaml` only activates the simulator's beans under the
   `enforcement-workflow-simulator` Spring profile.
3. **A pre-bean fail-fast.** `LiveEnvironmentGuard` listens for
   `ApplicationEnvironmentPreparedEvent` — which fires before any bean is created, earlier than
   `@PostConstruct` — and throws `IllegalStateException` if any of `prod`, `production`, `live`,
   `perf`, or `preprod` is an active profile, or if `enforcement-workflow-simulator` is not. A misdeployed pod
   crash-loops visibly rather than serving fabricated data.

See `LiveEnvironmentGuard`, `LiveEnvironmentGuardTest` and `LiveEnvironmentGuardStartupTest`.

## Architecture, briefly

Three YAML catalogue resources under `src/main/resources/enforcement-workflow-simulator/catalogue/` encode the
CIMD-4372 business mapping table as data:

- `entity-names.yaml` — the 12 `NowsDataItemName` request values CP can ask for, mapped to the
  real `NowsDataItems` schema properties they resolve to (not a camelCase transform — see
  ADR-002).
- `field-paths.yaml` — field label → JSON path into the response tree, with type and default
  value.
- `result-codes.yaml` — for each of the 42 `resultCode` values Libra published in the v0.6.0 enum
  (plus a few alias/historic rows), which field labels a posted result code requires.

**Result codes are free strings (CIMD-4530, 2026-10-22).** As agreed with the GOB/Libra team, CP
sends every result code, not just GOB's old curated list, so the bundled contract carries a LOCAL
AMENDMENT: the `HearingResult.resultCode` enum is removed and only `maxLength: 10` remains. The
simulator behaves the same way: any `resultCode` of 1–10 characters is accepted; a blank or
longer one is a 400 (bean validation, `The request body failed validation.`). A code with no
`result-codes.yaml` row is **not** rejected — it simply contributes no extra NOWS data fields
(the response is what a `fields: []` code such as `NOENF` would produce). The published v0.6.0
enum is kept, frozen, in
`src/main/resources/openapi/libra-gateway-hearing-events-v0.6.0-published-result-codes.yaml` as
the "codes GOB used before" list the catalogue checks below run against; it no longer gates what
is accepted.

`CatalogueLoader` loads and validates these against each other and against the bundled OpenAPI
contract **at startup**: an entity name pointing at a property the schema doesn't declare, a field
path rooted at an unknown property, an unmapped label with no reason, a code from the frozen
published v0.6.0 list missing from the catalogue, a catalogue code longer than the contract's
`resultCode` `maxLength` — any of these aborts the application context. The catalogue must
never silently return a wrong or empty answer.

`NowsDataItemsAssembler` then, per request:

1. Unions the field labels required by every posted `resultCode` (a code with no catalogue row
   contributes none).
2. Filters that union to the entities (`NowsDataItemName` values) CP actually requested.
3. Resolves each field's value from a per-case seed (`SeedStore`/`ValueResolver`) or its catalogue
   default.
4. Fills in a requested entity no posted code touched at all. For an object-typed entity (one
   whose field-paths.yaml rows nest further under it, e.g. `offences.accountTotal`) this fills
   only its `baseline: true` rows, not every row mapped to it — see "`baseline: true` in
   `field-paths.yaml`..." below for why. A scalar entity (a single leaf value, e.g.
   `accountBalance`) always gets its one value. Either way, a requested entity is never missing
   from the response — see "the default-content floor" below for why it is also never `{}`.
5. Fills schema-required gaps left by a posted code's own *partial* contribution to an entity,
   without overwriting anything that code already supplied (`baseline: true` — see below).
6. Converts the resulting `Map` tree to `NowsDataItems` via Jackson. A path the contract doesn't
   declare fails this conversion rather than reaching CP — the typed records make an
   undeclared property structurally impossible to emit.

### `baseline: true` in `field-paths.yaml` drives two independent things

This is the single easiest thing to get wrong when editing the catalogue, so it is stated here
plainly. `baseline: true` does **not** mean "this row was added later", and it does **not** mean
"no result code posts this" — those are independent facts that happen to coincide for some rows.
It means one, or both, of:

1. **The OpenAPI schema requires this property** on its entity.
   `NowsDataItemsAssembler.mergeBaselineGaps()` reads the flag to backfill a schema-required field
   that a posted code's own (partial) contribution to an entity left unfilled, without touching
   anything the posted code did supply. Marking a row `baseline: true` for this reason when the
   property is not actually schema-required — or missing the flag on one that is — breaks
   conformance for any result code that only partially populates that entity. If you are unsure
   whether a property is schema-required, check the bundled OpenAPI contract's `required:` list
   for that schema component directly; don't infer it from whether a result code happens to post
   it.
2. **It is the chosen non-empty floor for an object-typed entity with no other baseline row.**
   `defaultFor()` unions only `baseline: true` rows for an object-typed entity that no posted code
   touched at all (see "the default-content floor" below); an entity with zero baseline rows
   would otherwise come back as `{}` in that case even though its schema has no `required` block
   forcing it to. `Payment Terms` (`terms`) and `Warrant Contact Details Line 1`
   (`warrantContactDetails`; `Clamping Contractor name` until the CCT-1222 table made the contractor "not in the GOB
   API", 2026-12-03) are flagged for this reason alone — `Terms` and
   `WarrantContactDetails` declare no `required:` list in the contract, so this is not a
   schema-required backfill; it exists purely to keep those two entities from ever being emitted
   empty.

**Since CIMD-4689 (QA, 2026-12-02) every mapped row is `baseline: true` (one row per path), and rows cover all 92
properties of the v0.8.0 `NowsDataItems` schema: every requested entity comes back with every property, mandatory and
optional, whichever result code is posted. A result code's field list no longer changes which properties appear; only
the entities CP requests do. The paragraph below describes the earlier, per-code design and is kept for history.**

There were **15** `baseline: true` entries in `field-paths.yaml` before CIMD-4689. `Account Date Imposed` (`accountDateImposed`) keeps
that root filled when CP requests it, since `Date Imposed` became the offence's date (CCT-1222 table, 2026-12-03). Ten of
them (`Account Total`,
`Defendant Name`, `Offence Date Imposed`, `Offence Code`, `Offence Title`, `Offence Total`,
`Imposition Amount Paid`, `Imposition Balance`, `CT Account Number`, `CT Sort Code`) have no CIMD-4372
result-code row of their own and exist purely for reason 1 (`Account Total` is `offences.accountTotal`;
"Balance Outstanding" is `accountBalance`, BA 2026-11-20). Two more (`Amount Paid or Cancelled`,
`Amount Imposed`) **do** have result-code rows in the CIMD-4372 table
**and** are schema-required — both facts are true at once, for unrelated reasons, but the flag is
still there for reason 1. The remaining two (`Payment Terms`, `Clamping Contractor name`) exist
purely for reason 2, as described above.

### The default-content floor: a requested-but-untouched entity is never `{}`

Finding I4 narrowed `defaultFor()` so that, for an object-typed entity, it unions only its
`baseline: true` rows when no posted code touched that entity at all — otherwise posting an
additional `fields: []` gap code on top of a code that only partially populated the same entity
could make it look like adding a result code *removed* fields (see
`NowsDataItemsAssemblerTest#posting_an_additional_fields_empty_code_never_shrinks_an_entity`).
That fix is correct for monotonicity, but it means an object-typed entity with **no** `baseline`
row at all would be emitted as `{}` for a request that never touches it, even where its schema
imposes no `required` block that would forbid `{}`. Two of the five object-typed entities
(`terms`, `warrantContactDetails`) had exactly zero baseline rows, so this was live — a requested
`Account Terms to Pay` or `Warrant Contact Details` with no posted code contributing to it came
back empty. Both now carry one representative `baseline: true` row (`Payment Terms` and
`Clamping Contractor name` respectively — see reason 2 above), so every object-typed entity
(`defendant`, `offences`, `terms`, `warrantContactDetails`, `ctBankDetails`) has at least one
baseline row and none of them is ever emitted empty.

Deliberately **not** extended beyond those two rows: flagging every field-paths.yaml row
`baseline: true` would make every requested entity fully populated regardless of which result
codes were actually posted, destroying the simulator's ability to differentiate result codes by
their field lists. `NowsDataItemsAssemblerTest` asserts this floor directly (a requested,
untouched entity is non-empty for every object-typed root) and separately asserts that two
deliberately non-baseline fields (`Imposition type`, `Place of offence`) stay absent unless their
own result code is posted — see
`NowsDataItemsAssemblerTest#unions_required_fields_across_several_posted_codes`.

`paymentHistory`/`transactionHistory` are unaffected: they have no field-paths.yaml rows at all
(so `NowsDataItemsAssembler#isObjectTyped` does not even class them as object-typed), and their
schema components declare no `required` block, so `{}` already validates for them.

## How to add a seed file

`SeedStore` resolves per-`caseUrn` stub data in two places, external directory first:

1. `${ENFORCEMENT_WORKFLOW_SIMULATOR_SEED_DIR}/<caseUrn>.json` — an external directory, if the environment variable
   is set and the file exists.
2. `enforcement-workflow-simulator/seeds/<caseUrn>.json` on the classpath — bundled seeds, under
   `src/main/resources/enforcement-workflow-simulator/seeds/`.

A seed file is a JSON object shaped like the `NowsDataItems` subtree it seeds — nested objects and
arrays, not flat dotted keys — see `E011122334.json` for a worked example covering account, offence
and defendant fields. Any field the seed doesn't cover falls back to its catalogue default. To add one:

1. Create `src/main/resources/enforcement-workflow-simulator/seeds/<caseUrn>.json` (or drop it in the directory
   named by `ENFORCEMENT_WORKFLOW_SIMULATOR_SEED_DIR` for a non-bundled environment).
2. Populate only the fields you need to control; everything else defaults.
3. Post a hearing result with that `caseUrn` and check the response.

**A seed is not limited to paths `field-paths.yaml` declares.** `NowsDataItemsAssembler.mergeSeed()`
deep-merges the seed's own subtree for each requested entity after the catalogue passes have run, so
a seed can contribute a field no result code posts (`defendant.imposingCourt`, `offence.caseNumber`)
and — because every catalogue path is pinned to index `[0]` — additional array elements, such as a
second and third `imposition`. Before this existed a seed could only ever override a value the
catalogue already reached, and anything else in the file was silently dropped.

**Write `terms` the way GOB does**: `english_due` and `english_firstDate` as `DD Mon YYYY` dates, `english_instalment`
and `english_lumpsum` as currency text with the pound sign (`£80.00`). hearing-nows prints them on the notice as they are;
`FieldPathDefaultFormatTest` holds the catalogue defaults to these formats.

**Write monetary values at two decimal places** (`220.00`, not `220`). AC4 requires amounts at two
decimal places. `ValueResolver` coerces to that scale, but only for values it resolves from a
catalogue row — an amount the seed alone contributes reaches the response exactly as authored.
`SeedStore`'s `ObjectMapper` is configured (`USE_BIG_DECIMAL_FOR_FLOATS` plus
`JsonNodeFactory.withExactBigDecimals(true)`) so the file's scale survives parsing, and
`HearingResultFixturePairIT.returns_every_amount_at_two_decimal_places` fails the build if any
amount reaches the wire at another scale. Integers (`ljaCode`, `daysInDefault`) are unaffected —
write them without a decimal point.

### Precedence: what wins when three sources disagree

The assembler runs five passes over one tree, in this order:

| # | Pass | Contributes |
|---|---|---|
| 1 | posted result codes | the field labels those codes declare, via `field-paths.yaml` |
| 2 | `defaultFor` | a floor for a requested entity no posted code touched |
| 3 | `mergeBaselineGaps` | schema-required gaps a code populated only partially |
| 4 | `mergeSeed` | the seed's own subtree — **gaps only**, never overwriting 1–3 |
| 5 | `mergeOverrides` | the posted `defendantDetails` — **overwrites** everything above |

So: **posted request > seed > catalogue default.** Pass 4 fills gaps rather than overwriting because
it would gain nothing by overwriting — `ValueResolver` has already read the same seed for every path
a catalogue row covers — and would cost AC4 by replacing the coerced two-decimal scale with whatever
the file was authored at.

Pass 5 (`DefendantDetailsOverlay`) echoes the request: `forename`+`surname` → `defName`,
`dateOfBirth` → `DoB` (reformatted to the contract's `dd MMM yyyy`), `nationalInsuranceNumber`,
`homeTelephoneNumber` → `homeTelNo`, `workTelephoneNumber` → `businessTelNo`,
`mobileTelephoneNumber` → `mobileTelNo`, `address1..3`+`postcode` → `defAddress.*`, and
`prosecutorDefendantId` → `accountNumber`. A field the caller omits produces no overlay entry, so
the seed still supplies it. `address4`/`address5` are dropped — `DefAddress` has no property for
them. All passes are restricted to the entities the request actually asked for, so AC2 holds.

> **Open against the ACs, for the BA:** `prosecutorDefendantId` → `accountNumber` follows the
> ticket's own sample response, but AC8 names `ACC0001` as the unseeded default for Account No. and
> AC4 declares Account No. as `A(7)` while a `prosecutorDefendantId` is longer. The bundled contract
> puts no pattern on `accountNumber`, so both are schema-valid and `conformsToSpec()` cannot settle
> it. Flagged, not silently resolved.

### Recording a request/response pair as a test

Every request/response pair CP cares about should be pinned. Create a directory under
`src/test/resources/enforcement-workflow-simulator/fixtures/<name>/` containing `request.json` and
`expected-response.json`. `HearingResultFixturePairIT` discovers it automatically — **no Java edit
is needed to add a pair.** Each pair is posted at the real endpoint and compared strictly against
the recorded body, with three deliberate rules: `timestamp` is excluded (it is `Instant.now()`, and
nothing in the request supplies a time of day); numbers compare by value, so a recorded `340` matches
an emitted `340.00`; and a `correlationId` in the recorded body is sent as the `X-Correlation-ID`
header, keeping the fixture self-describing. Every pair is also checked against the bundled contract,
so no fixture can record a response the schema forbids.

## How to change the catalogue

When the CIMD-4372 mapping table changes, or the contract moves to a new version:

1. Edit the relevant YAML file(s) under `src/main/resources/enforcement-workflow-simulator/catalogue/`. Add new
   result codes, field labels, or entity mappings as new rows — don't restructure the shape
   without checking `CatalogueLoader`'s parsing of it first.
2. If a field label has no corresponding schema property, mark it `unmapped: true` with a
   `reason:` string — `CatalogueLoader` fails startup if either is missing.
3. A new CP result code needs no contract change (any 1–10 character code is accepted); add a
   `result-codes.yaml` row only to give it fields. If the code isn't in the frozen published
   v0.6.0 list, mark its row `postable: false` so `CatalogueCoverageTest` (which asserts
   "in the published list" ⇔ "postable") doesn't fail. Don't edit the frozen list to track new
   codes.
4. If the contract version changes, replace the file under `src/main/resources/openapi/` and
   update the two hard-coded path constants that point at it: `CatalogueLoader.OPENAPI_SPEC_PATH`
   and `OpenApiConformance.SPEC_PATH`. Diff the two contract versions first — the v0.3.0 → v0.4.0
   upgrade changed only the `resultCode` enum; if a future version changes `NowsDataItems` itself,
   the hand-written records in `api/model/nows/` need updating to match, by hand — they are not
   generated.
5. Run `:enforcement-workflow-simulator:test` (below) — a broken catalogue fails fast at Spring context startup in
   every integration test, so you will not get a silent wrong answer.

## Running the tests and PMD

```bash
./gradlew :enforcement-workflow-simulator:test
```

**PMD is opt-in and does not run as part of `build`.** Run it explicitly with the bare task name:

```bash
./gradlew pmdMain
```

(equally, `./gradlew :enforcement-workflow-simulator:pmdMain` — `gradle/pmd.gradle` matches either form). It is
disabled entirely for test sources (`pmdTest`).

### `failFast` truncates multi-failure diagnosis

`gradle/test.gradle` sets `failFast = true` for every project it's applied to, including this one.
**A failing test run stops at the first failure and does not run the rest.** If you are
diagnosing what looks like one failure, be aware you may be looking at only the first of several —
this has caused real confusion during development (see `task-8-report.md`). To see everything
that's actually broken, either fix and re-run iteratively, or temporarily flip `failFast` off
locally while diagnosing (do not commit that change without team agreement — it is a deliberate
CI setting).

### JDK toolchain

The build requires a **JDK 25 toolchain** (`gradle/java.gradle`). If it isn't auto-detected on
your machine, point Gradle at it explicitly:

```bash
./gradlew :enforcement-workflow-simulator:test :enforcement-workflow-simulator:pmdMain \
  -Porg.gradle.java.installations.paths=/path/to/jdk-25 \
  -Porg.gradle.java.installations.auto-detect=false
```

Cold builds against this module are slow (15–30 minutes has been observed) — don't assume a hang.

## Known gaps and open questions

These are current, known limitations — not things to silently work around:

- **15 result codes have no field mappings.** `ACNOTE`, `ACON`, `ADJNN`, `BPOC`, `BPOCRFSD`, `CSC`,
  `ENFTEXT` (spelt `"ENF TEXT"` before v0.6.0), `FIDIP`, `MP`, `ORD`, `REMCC`, `REMF`, `RT`, `TEXT`, `WDRN` were in the published
  `resultCode` enum but the CIMD-4372 source table defines no required fields for them — they are
  explicit `fields: []` rows in `result-codes.yaml`, not an oversight. Posting them returns only
  default-filled entities. **Mappings are pending from the vendor.** (Two further codes, `NOENF`
  and `WDN`, are also `fields: []`, but for a different reason: they were in the enum with no
  CIMD-4372 table row at all, rather than being new-in-v0.4.0 codes awaiting mapping.)
- **Six field labels have no property anywhere in the bundled contract**: `Date of Offence`,
  `Start time of offence`, `End time of offence`, `Reserve Terms`, `Reason for decision`, and
  `[Directions]`. Each is marked `unmapped: true` with a `reason:` in `field-paths.yaml`. Several
  are required by result codes CP *can* post (e.g. `Date of Offence` by `BWTU`/`NBWT`/`S136`).
  Those labels are simply never emitted for those codes.
- **`Imposition.creditor` is omitted** from the response records — no CIMD-4372 field label maps
  into it. This is safe today because these records are only ever serialised outward (the
  simulator never parses an inbound Libra response into them), but it becomes a real gap the
  moment something needs creditor data out of this simulator.
- **403 is unreachable.** The contract's `ClientCredentials` scheme declares no scopes, so there
  is no authorisation decision to fail — only authentication, which returns 401. 401 became
  reachable in ADR-004; tokens are held in memory, so a restart invalidates every outstanding
  token and two replicas would not share them.
- **404, 405, and 415 are reachable, but 405 and 415 are not among the contract's declared
  responses for these operations.** The bundled contract only declares 400/401/403/404/500 for
  `/hearing` and `/hearing/result`. `GlobalExceptionHandler` (Finding I6) maps a framework 404
  (unknown URL), 405 (unsupported HTTP method), and 415 (unsupported `Content-Type`) to
  contract-shaped `ErrorResponse` bodies at their real status — 404 is declared and expected, but
  405/415 are a deliberate, documented deviation: the response *body* still conforms to the
  contract's `ErrorResponse` shape, and returning the framework's true status beats masking a
  routine client mistake as a 500 with a stack trace. See `GlobalExceptionHandlerIT` and spec §15
  for the acceptance of this trade-off.
- **`SeedStore`'s path-traversal guard is looser than its name suggests.** The only guard against
  `../../application`-style escapes via `ENFORCEMENT_WORKFLOW_SIMULATOR_SEED_DIR` is the regex
  `^[A-Za-z0-9-]{1,36}$` on the caseUrn — any 1-36 character run of ASCII letters, digits, and
  hyphens, not specifically "E followed by 9 digits" (a real caseUrn's actual shape). It is
  effective against traversal (no `.`, `/`, or `\` is ever accepted), but it is not a caseUrn
  format validator, and a future caller should not assume it rejects a malformed-but-traversal-safe
  caseUrn.
- **Amounts carry two decimal places by convention, not by contract.** The OpenAPI contract types
  amounts as JSON `number`, which has no scale. `BigDecimal` scale 2 is used throughout to
  preserve pounds-and-pence formatting, but nothing in the schema enforces that.
- **A latent trap in `NowsDataItemsAssembler.write()`**: the indexed-and-last-segment branch pads
  a list with non-null placeholder objects (`newBranch()`) up to the target index *before* the
  `putIfAbsent` guard runs (`overwrite || list.get(index) == null`). Because the placeholder is
  non-null, that guard would treat an index it just padded as "already occupied" and silently skip
  writing the real value — for a `baseline: true` path, that means the baseline default is
  silently dropped rather than the intended "don't overwrite what a posted code already supplied".
  **No current catalogue path has an indexed segment as its last segment** (the existing indexed
  paths, e.g. `offences.offence[0].impositions.imposition[0].amountImposed`, end in a plain field
  name), so this is dormant, not active. A code comment marks the exact line in `write()`. If a
  future catalogue entry needs a `baseline: true` path ending in `[n]`, this needs fixing first.

## Contract version

Bundled: `libra-gateway-hearing-events-v0.6.0.yml`. The v0.3.0 → v0.4.0 upgrade changed only the
`resultCode` enum (24 → 42 values). The v0.4.0 → v0.6.0 upgrade changed:

- `HearingConfirmedRequest`: `dateOfHearing` and `timeOfHearing` are now required (missing → 400).
- `HearingResultedRequest`: `paymentTerms` and `nowsDataRequest` are now optional, and so is
  `NowsDataRequest.nowsDataItems` (an empty list is still a 400 under `minItems: 1`).
- `HearingResultedResponse.nowsDataItems` is now optional. The simulator omits it when the caller
  requests no NOWS entities.
- `PaymentTerms.paymentTerms` is renamed `instalmentFrequency`.
- `resultCode` value `"ENF TEXT"` is respelt `ENFTEXT`.

LOCAL AMENDMENT (CIMD-4530, 2026-10-22) to the bundled copy: the `HearingResult.resultCode` enum is
removed (every CP result code is sent, as agreed with the GOB/Libra team; `maxLength: 10` kept).
The published enum is preserved in `libra-gateway-hearing-events-v0.6.0-published-result-codes.yaml`.
Replace both with Libra's next published version.

`NowsDataItems` and its nested schemas are byte-identical to v0.3.0. The core divergence this
simulator works around — the CIMD-4372 ticket's nested response shapes versus the contract's
flatter one — was **not** resolved by either upgrade and remains open with the vendor. See [pipeline artifact 001](../docs/pipeline/artifacts/001-libra-v030-contract-gaps.html).
