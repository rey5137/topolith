# 17 — Extraction report

This file specifies the build-time extraction report's goal, static findings, precision and output.
The reactor and dependency boundaries are in `delivery/61-build-release.md`; diagnostics are in
`reference/90-catalog.md`; R-TEST-07 specifies the recorded evidence format.

## Rules

### R-REP-01 — Goal and output

`topolith:report` is an unbound Maven goal run in a host project with `-Dtopolith.module=<id>` (D-211). It reads the
host runtime class path: module and API descriptors, compiled classes, packaged baselines and every migration script.
It treats `db/modules/<id>` scripts as the selected module's own. It does not start a Spring context. The report models
this host with the selected module moved to another process and other modules retaining their host placement.
With `-Dtopolith.target=<deployable>`, the target's `internal` peers are co-located with the moved module for boundary
findings. All other peers are across the boundary. The target must run the moved module `internal` (TL0088).
File selection follows R-TOPO-02 (D-246). TL0085 or TL0088 during target selection fails the goal and writes both
reports with the diagnostic and an empty findings list (D-250).

The `@Incubating` `ExtractionReport.analyze(classPath, moduleId, options)` API lives in build-time
`topolith-tooling` (D-214). Use `ExtractionReport.analyze(classPath, moduleId, options, target)` for targeted analysis.
`ExtractionReport.withTarget(file, deployable)` creates the immutable `@Incubating` target value (D-250).
It writes, through its report writers, Markdown at `target/topolith/report/<id>.md` and
JSON at `target/topolith/report/<id>.json`; both carry `report-version: 1`. An unknown module or a module whose
implementation is absent from the host class path fails with TL0081. `topolith.report.fail-on` defaults to `none`;
`blocker` fails with TL0082 when the report contains any blocker and with TL0083 when an input was unreadable (D-225).
A malformed recorded file fails with TL0083 under either setting (R-REP-03, D-229). Valid but incomplete recording
evidence fails with TL0084 under either setting (D-232).

**Versioning (D-223).** `report-version` stays 1 for additive changes: new kinds, new optional keys (including new
evidence keys) and new `inputs` counts. Consumers must ignore unknown keys and kinds. Removing or renaming a key or
constant, or changing a key's meaning, bumps the version. `ExtractionReport.Options` retains its four M13 components
and uses `Options.defaults().withX(…)` for its switches (D-223, D-250). No report
value names an absolute local path: a directory host and the same host packaged as a jar give identical reports
when supplied the same recorded evidence (D-228).

**JSON vocabulary.** Keys appear in the order listed. Markdown carries the same content: an input table, one table per
finding with `severity`, one `evidence.<key>` row per role, one `class` and one `member` row per list entry, `message`
and `fix`, and a "Not visible to bytecode" list.

| Location | Keys or constants |
| --- | --- |
| Top level | `report-version`, `module-id`, `inputs`, `findings`, `not-visible` |
| Top level (always) | `recording` (additive; R-REP-03, D-239) |
| `inputs` | `modules`, `apis`, `baselines`, `migrations`, `classes`, `skipped-classes` (integers), `unreadable` (string array: dotted class names ASM cannot read and migration paths that do not parse, sorted; D-225) |
| `inputs` (recorded) | `recorded-files`, `recorded-tests` (integers; R-REP-03) |
| `findings[]` | `kind`, `severity`, `evidence` (object of strings, keys in the order below), `classes`, `members` (string arrays in analysis order), `message`, `fix` |
| `severity` | `BLOCKER`, `COST`, `INFO` |
| `kind` | `FROZEN_NON_API_REFERENCE`, `PROHIBITED_TYPE`, `UNROUTABLE_CONTRACT`, `SHARED_TABLE`, `REMOTE_CALL_SITE`, `TRANSACTIONAL_BOUNDARY`, `CALL_IN_LOOP`, `EVENT_BOUNDARY`, `REQUIRED_PEER`, `AUDIENCE_ROUTE` |
| `kind` (recorded) | `CHATTY_CALL`, `BOUNCE_BACK`, `MEASURED_CALL_VOLUME` |

Evidence keys per kind. Class values are binary names; a `member` is `Owner#name` plus a method descriptor, a field
`Owner#name`, `super-interface` or `event type`; a `count` is a decimal string. Recorded call kinds use `test`
and `call-site` as defined in R-REP-03 (D-228).

| Kind | Evidence keys |
| --- | --- |
| `FROZEN_NON_API_REFERENCE` | `from` (referencing class), `to` (referenced non-API class) |
| `PROHIBITED_TYPE` | `contract` or `event` (the subject), `type` (the prohibited type), `member` (where it is used) |
| `UNROUTABLE_CONTRACT` | Blocker: `contract`, `member` (the unroutable method). Cost (D-224), with the affected methods in `members` and no `member`: `contract`, `http-interface` (a D-49 HTTP interface extending it) for a contract that carries no `@HttpExchange`, or `contract` alone for a partly annotated contract |
| `SHARED_TABLE` | `table` (the moved module's entity table, `catalog.schema.name` with absent parts left out), `entity` (the moved module's), then `other-entity` (another module's) or `migration` (class-path-relative path of the outside script) |
| `SHARED_TABLE` (recorded) | `source` (`recorded`), `module` (attributed id), `data-source` (bean name), `table` (resolved name), `owner` (module id), `call-site` (SQL calling site), `count` (hits) |
| `REMOTE_CALL_SITE` | `caller` (class), `callee` (contract), `count` (call sites) |
| `TRANSACTIONAL_BOUNDARY` | `caller` (class), `member` (transactional method), `count` (remote calls) |
| `CALL_IN_LOOP` | `caller` (class), `callee` (contract), `member` (origin method) |
| `EVENT_BOUNDARY` | `event`, `direction` (`outbound` or `inbound`), `count` (peer modules) |
| `REQUIRED_PEER` | `peer` (module id) |
| `AUDIENCE_ROUTE` | `member` (handler method) |

- AC-REP-01 (M12.2): The incubating analysis API reads all specified host class-path inputs without starting Spring.
- AC-REP-02 (M12.2): Markdown and JSON writers produce equivalent report content, each with `report-version: 1`,
  evidence keys in insertion order and the class and member lists in analysis order.
- AC-REP-03 (M12.5): The unbound goal models the host with the selected module moved and writes both named files.
- AC-REP-04 (M12.5): Unknown and absent module implementations each fail the goal with TL0081.
- AC-REP-05 (M12.5): Default `none` succeeds with blockers; `blocker` fails with TL0082 if and only if blockers exist.

### R-REP-02 — Static findings

Each finding states its kind, severity, named evidence, involved classes and members, and a fix (D-212, D-223). The
fixture product seeds at least one instance of each kind and of each variant its ACs name. A finding can only describe
evidence available on the host class path.

- **Frozen non-API reference — blocker:** A bytecode reference crosses the module boundary in either
  direction and reaches a non-API type frozen in the baseline.
- **Prohibited contract or event type — blocker:** A contract the moved module provides, calls or requires, or an
  event it publishes, uses a prohibited type, including a type frozen in the baseline. So does an event it listens to
  that some descriptor on the host class path publishes; R-ARCH-02 checks no other listened event (D-208).
- **Unroutable contract — blocker or cost (D-224):** The moved module runs exposed. A contract its
  `@TopolithModule(provides)` lists, read from every `package-info` class of the module package, is a blocker only for
  an abstract method whose own declaration lacks an `@HttpExchange`-family annotation (TL0026): D-125 registers a route
  for every other method. An inferred contract method is a blocker when no module controller implements and maps it
  (TL0044; the concrete method or an interface declaration of it carries a `@RequestMapping`- or `@HttpExchange`-family
  annotation, so a method under only a type-level `@HttpExchange` is unmapped), or when neither the contract nor an
  interface extending it carries `@HttpExchange` on the type or a method (TL0026's client check); that fix names both
  ways out, annotating the contract or mapping an HTTP interface (D-49). An inferred contract that carries no
  `@HttpExchange` but has an extending HTTP interface that does is one cost per contract and interface, naming the
  `remote.http-interface` mapping. An inferred contract that carries `@HttpExchange` but has methods without their own
  annotation is one cost listing those a module controller maps itself; Topolith does not check at startup that such a
  method's contract declaration carries `@HttpExchange`. HTTP interfaces are found only in the host output, module
  packages and API packages.
- **Shared entity table — blocker or cost (D-224):** An entity of the moved module and one of another map the same
  table, or an outside migration creates or alters a table the module maps. Resolve names from `@Table` (with its
  `catalog` and `schema`), `@Entity`, and the class default; a migration names a table by Liquibase `catalogName`,
  `schemaName` and `tableName`, or by a dotted SQL name. Equal names with the same catalog and schema, or none on both
  sides, are a blocker; a catalog or schema named on one side only is a cost, since the default schema is not visible;
  different catalogs or schemas are no finding. A catalog or schema containing a `${...}` placeholder is unknown: a cost
  naming the placeholder, also when both sides name the same one.
- **Remote call site — cost:** A potential remote contract call crosses the boundary in either direction;
  count call sites per caller and contract.
- **Transactional boundary — cost:** The caller method or class is `@Transactional`. The caller cannot roll back
  the callee and needs compensation if it assumes it can.
- **Call in a loop — cost:** A potential remote call occurs in a loop under D-219, including lambda and
  method references attributed to the enclosing source method.
- **Event boundary — cost:** Event publication or consumption crosses the boundary in either direction;
  identify the transports and persistent registry needing review.
- **Required peer — info:** A required peer module is included for context.
- **Audience route — info:** Each audience route the module serves has a gateway target that changes.

A call site's origin is its enclosing source method: calls in lambda bodies are attributed transitively to the method
creating the lambda (D-219). A method reference targeting a contract method counts as one call site at the
`invokedynamic` in its enclosing method. A call is in a loop if it lies inside a backward branch of its origin method,
its lambda's creation or an enclosing lambda's creation, transitively, is inside a backward branch of that method, or
its lambda or method reference is passed directly to a method that is, overrides or inherits `Iterable.forEach`,
`Map.forEach` or `Iterator.forEachRemaining`, or to a `java.util.stream` operation. This is always a cost, never a
blocker. Both outputs name the bytecode visibility limits (D-222): Markdown's "Not visible to bytecode" section and
JSON's `not-visible` array list reflection, SpEL, Spring Data derived and native queries,
string-built SQL, physical naming strategies (a class default such as `OrderLine` never matches `order_line`), calls
through a dependency absent from the host class path, and higher-order calls outside those JDK
iteration methods.

- AC-REP-06 (M12.3): The fixture reports a frozen non-API reference crossing each boundary direction as a blocker.
- AC-REP-07 (M12.3): The fixture reports prohibited contract and event types, including frozen violations, as blockers;
  a listened event that no descriptor publishes is not checked.
- AC-REP-08 (M12.3): The fixture reports both unroutable method conditions as blockers.
- AC-REP-09 (M12.3): The fixture reports shared entity tables and outside migrations touching module tables as blockers
  when catalog and schema match, as costs when only one side names them, and not at all when they differ.
- AC-REP-10 (M12.4): The fixture reports and counts remote call sites in both boundary directions as costs.
- AC-REP-11 (M12.4): The fixture reports calls from transactional methods and classes as costs with compensation
  guidance.
- AC-REP-12 (M12.4): The fixture reports loop calls as costs for each D-219 branch, nested lambda, method-reference
  and listed JDK iteration case; ordinary non-loop calls are not flagged.
- AC-REP-13 (M12.4): The fixture reports crossing events in both directions and available transport and registry.
- AC-REP-14 (M12.4): The fixture reports required peers as info.
- AC-REP-15 (M12.4): The fixture reports moving audience routes as info.
- AC-REP-16 (M12.4): The report names every bytecode visibility limit listed above, including other higher-order calls.
- AC-REP-17 (M12.4): Findings name kind, severity, the R-REP-01 evidence keys of their kind, involved classes and
  members, and a fix; both outputs keep a frozen reference's `from` and `to`.
- AC-REP-18 (M12.5): The sample monolith's `payment` report has zero blockers under `fail-on=blocker`.

### R-REP-03 — Recorded findings

**Selection and provenance (D-231, D-234).** The report reads R-TEST-07 v2 from
`<topolith.test.record-calls.directory>/runs/<topolith.test.record-calls.run-id>/manifest.json` and exactly the class
files and SQL hit sidecars it lists, in filename order. In a Maven recording build, `prepare-recording` at
`initialize` generates the run id/claim and sets those project properties, sharing one normalized absolute root
with Surefire/Failsafe. The root
defaults to `${project.build.directory}/topolith/calls`. `finalize-recording` at `verify` seals it after successful
class/launcher verification and test-JVM exit. Fixed plugin/Surefire/Failsafe wiring is in RFC 0005 Amendment 1;
recording=true remains the only adopter setting. A test-only lifecycle explicitly finalizes before reporting.
A later standalone report or non-Maven consumer explicitly names the finalized id and root. It must never select
the latest directory or discover run ownership from disk. IDE runs without ids generate one per launcher session
and announce it; the subsequent report must name it.

The incubating analysis options accept explicit recorded root/run selection as well as explicit legacy-v1 selection;
the Maven goal is not the only reader and no reader starts Spring. A v2 run requires matching claim, manifest,
headers and audits, complete class/participant statuses, exact file membership and reconciled disjoint audit totals.
Maven manifests additionally require exact equality between `expected-classes` from the recording executions'
independent test-report inventory and verified v2 class files (R-TEST-07, D-234). Launcher-session manifests have no
independent inventory and cannot claim that reconciliation. The report preserves this distinction in both formats.
Missing requested run/files, foreign ids, extra class files, failed/open manifests or missing participants are TL0084,
never successful partial or empty evidence. Missing or extra expected-class inventory members in otherwise well-formed
evidence are TL0084 with the fix to rerun the recording, including alongside foreign/open class evidence or unresolved
audit gaps (D-240). Reject a valid v2 schema with unresolved gaps using TL0084 under both fail-on settings.
Malformed/unreadable structures, duplicate participant ids, competing class-file claims, class-owned attributed/late
starts in context audits and counters that cannot reconcile remain TL0083, including with an inventory mismatch.
Report ingestion does not replace test-time verification (D-233). Do not mix runs or fold legacy files into v2.

No requested run means no v2 evidence (`coverage: "not-requested"`), even if old files are present. When the Maven
recording build requested a run it cannot silently degrade to not-requested if prepare/wiring/finalize is missing:
that is TL0084. Legacy v1 flat `*.jsonl` input requires explicit legacy selection (Maven
`topolith.report.recorded-format=v1` plus the directory property); its default is v2, and unsupported values fail
configuration naming the property/value. No automatic legacy fallback. Empty v1 files are valid; their coverage is
`unknown`, never verified. Empty v2 class files are malformed because header/audit are mandatory.

`inputs.recorded-files` counts class files consulted, including zero-call classes and selected empty v1 files,
excluding claim/manifest/control files; `inputs.recorded-tests` counts distinct public `test` names in valid call
rows. Retain static findings. Recorded call findings in both outputs describe only tests run with enabled eligible
internal observations through the finalized recording window. Missing, unrequested or unrelated call evidence and
zero-call classes add no recorded call finding. Skipped modes, observations suppressed upstream and unexecuted code
remain unmeasured. Fixture, autonomous, late, unattributed and linkage-gap activity is visible in audit.

**Recorded data ownership (D-263, D-286 through D-288).** In a recording build the R-ARCH-08 listener writes
cross-owner hits to the R-TEST-07 SQL hit sidecars. From the selected finalized run, both outputs add a
`SHARED_TABLE` finding with `source: recorded` for each module, `DataSource` bean, resolved table, owner and SQL
calling site with hits across the extraction boundary. Include the bean name and calling site and sum the hit
counts across that run's sidecars.

For each hit, compare the recorded `DataSource` bean name and resolved table name with the attributed module's
R-ARCH-03 baseline entry. Use the same exact match for one or several beans, including the resolved catalog,
schema and table components encoded by R-ARCH-03 (D-294).
Reject baselines outside the descriptor root or an allowed resource directory, and reject duplicate copies
with TL0030 (D-63). A bean-less `table` line also fails TL0030 before any pair from that baseline can apply.
Only a matching `table` pair freezes the hit. A `table-frozen` marker alone supplies no pair. A finding is a
`BLOCKER` if any hit in it is unfrozen and a `COST` if all are frozen. Under `fail-on=blocker`, an unfrozen hit
fails the goal with TL0082. A frozen hit alone passes. Keep the static `SHARED_TABLE` findings and `report-version: 1`.
A malformed sidecar fails with TL0083.
A v2 run with no SQL hits remains valid and contributes no recorded `SHARED_TABLE` finding.

**Coverage output (D-231, D-232, D-239).** Both outputs always carry an additive top-level `recording` object, including
static reports without requested recording (JSON key order below; Markdown shows equivalent fields/tables), while
keeping `report-version: 1`. Without selection, `format-version`, `run-id` and `audit` are null, `coverage` is
`not-requested`, `coverage-scope`, `status` and `policy` are `unknown`, and `contexts` is empty. Markdown renders null
values as `unknown`:

| Key | Value |
| --- | --- |
| `format-version` | `2`, legacy `1`, or `null` when not requested. |
| `run-id` | Opaque v2 id, otherwise `null`; never an absolute local path. |
| `coverage` | `verified` for a completed v2 window, `unknown` for v1, `not-requested` without selection. |
| `coverage-scope` | V2 `maven-executions` or `launcher-session`; `unknown` otherwise. |
| `status` | `complete`, `open`, `failed`, or `unknown` without a v2 audit. |
| `policy` | `causal`, `exclusive-context`, `mixed`, or `unknown`; exclusive ownership is labelled non-causal. |
| `contexts` | Sorted context id/policy/capabilities entries; preserve unavailable integrations as false. |
| `audit` | Sum of disjoint class/context counters plus sorted reasons from R-TEST-07; `null` for unknown coverage. |

`verified` qualifies only that run's enabled eligible window, never completeness of the application/test suite.
`maven-executions` includes reconciliation against this build's recording Surefire/Failsafe class inventory;
`launcher-session` explicitly covers only that launcher's participating tests without an independent inventory.
Show that limitation in Markdown and JSON, including `not-visible`; a completed IDE run is never labelled as
Maven execution-inventory coverage.
Do not replace unknown counters with reassuring zeroes. Keep unassigned/late tuple counts and original public names
when known; never fabricate names, roots or ancestry. Attributed but unlinked starts are audit-only, as are all
unattributed/fixture/late starts; they cannot produce test-named measured volume, chatty or bounce-back findings.
Failures retain available diagnostics and scope in the outputs without a successful partial result. Missing evidence
proves no absence of a call cost. All these limits also appear in `not-visible` (R-REP-04).
For TL0085 or TL0088 during target selection, both outputs include the path-free diagnostic in
`recording.audit.diagnostic`. The diagnostic may include a target value that starts with an ASCII letter or digit
and contains only ASCII letters, digits, underscores or hyphens. Other target values are omitted.
Only a version 2 recording manifest with the requested run ID can supply `coverage-scope` and `status`.
Without such a manifest these fields are `unknown`. Recording coverage remains `unknown` when recording was
requested, and both reports have empty findings (D-250).

For recorded calls, keep rows whose caller or callee is the selected module and nested chains containing an edge
into or out of it. Ignore unrelated valid evidence. The three call finding kinds are:

- **Chatty call — cost (`CHATTY_CALL`):** One root call makes more than `topolith.report.chatty-threshold` calls to
  the same callee, contract and method, summing callers as R-TEST-07 specifies. The property defaults to `10` and is
  a non-negative integer; an invalid value fails the goal naming the property and value. Equality is not chatty.
  First select boundary-crossing tuples, then sum their `roots` counts by root ordinal, callee, contract and method
  and take the maximum. `largest-per-root` is the single-tuple case, never a test total or a sum of independent root
  maxima. Emit one finding per test, callee, contract and method. A high count on an unrelated caller's edge or root
  cannot make the selected module's edge chatty.
- **Bounce-back chain — cost (`BOUNCE_BACK`):** A recorded `nested` chain crosses the extraction boundary and
  returns to an ancestor's caller as R-TEST-07 defines it. Emit one finding per test, chain, contract and method,
  with its recorded occurrence count. Name the complete chain and explain the additional remote round trips and
  a fix such as batching work or removing the callback. Do not reconstruct a chain from row ordering or totals.
- **Measured call volume — info (`MEASURED_CALL_VOLUME`):** For each boundary-crossing test and tuple, show
  `count` and `in-transaction`, and rank its matching static call-site group by descending `count` within that test.
  Break ties lexicographically by `(caller, callee, contract, method)`. Retain the static costs; measured volume
  adds usage information and does not promote any finding to a blocker.

**Attribution and evidence (D-228).** Match a row to static call sites by caller module (`_host` for host code),
callee module, contract binary name and simple method name. Lambda and method-reference origins follow R-REP-02.
Overloads and multiple matching sites form one group: observations cannot distinguish their individual volume.
Do not multiply the observed count by the number of sites, assign that count to each site, or claim an individual
site executed. Rank the group and name all possible origins; an unmatched row still reports its measured volume,
explicitly labelled as having no visible static call site. For chatty findings use all contributing boundary-crossing
caller rows; for bounce-backs match the returning call and list the chain separately.

These evidence keys appear in this order; all values are strings, as in R-REP-01:

| Kind | Evidence keys |
| --- | --- |
| `CHATTY_CALL` | `test`, `callee`, `contract`, `method`, `count`, `threshold`, `call-site` |
| `BOUNCE_BACK` | `test`, `caller`, `callee`, `contract`, `method`, `chain`, `count`, `call-site` |
| `MEASURED_CALL_VOLUME` | `test`, `caller`, `callee`, `contract`, `method`, `count`, `in-transaction`, `call-site` |

`test` is the producing test's R-TEST-07 identity, never just a filename. `caller` and `callee` are module ids;
`contract` and `method` retain the recording's values. `count` is the root maximum for chatty calls, the chain's
occurrences for bounce-backs, and total starts for volume. `threshold` and `in-transaction` are decimal strings.
`chain` joins module ids with ` -> `. `call-site` joins sorted, unique origin members in R-REP-01's member notation
with `; `, or is `not visible to bytecode` when there is no match. `classes` and `members` list the matched classes
and origin members, sorted; unmatched evidence leaves these lists empty. Both outputs name the producing test,
explain group attribution, and give a fix appropriate to the kind. These additive kinds, input counts and evidence
keys keep `report-version: 1` (D-223).

**Invalid recorded inputs (D-229).** A file that cannot be opened or decoded as UTF-8, an incomplete or invalid JSON
line, a blank line, a non-object row, a missing required key, a wrong value type or a violated R-TEST-07 count or chain
constraint makes the input unreadable. For class files, so do a `test` class differing from the filename, a duplicate
test/tuple across class files, repeated root ordinals within a row, or root counts inconsistent with `count` or
`largest-per-root`. Unknown keys are ignored. Only an explicitly selected empty v1 class file is valid. A v2 class
file requires the ordered header/call/audit envelope, matching class identity, supported format version, typed
counters, valid reason entries and the R-TEST-07 reconciliation rules. SQL sidecars follow R-TEST-07's
`sql-header`/`sql-hit` envelope and SQL tuple rules. Wrong envelope/version or inconsistent counts are TL0083.
A well-formed foreign run id, incomplete status or unresolved coverage is TL0084. A missing listed file is incomplete;
an existing unreadable one is TL0083. List bad inputs using normalized names (`calls/<filename>` for v1,
`calls/runs/<id>/<filename>` or `manifest.json`/`claim.json` within that run for v2), never absolute local paths.
Fail the goal with TL0083 naming the file under both `fail-on=none` and `blocker`; do not silently discard bad rows and
present a successful partial analysis. D-225's bounded message convention still applies, and valid static blockers
under `blocker` also report TL0082. Class and migration input behavior under `none` remains D-225's WARN.

- AC-REP-23 (M13.3): The analysis API and goal read the specified JSONL inputs without starting Spring, count files
  and tests, filter to the selected boundary and retain static findings. Unrequested, zero-call and unrelated valid
  inputs add no recorded finding; both outputs state their recording scope. V2 selection follows AC-REP-32/33.
- AC-REP-24 (M13.3): A fixture root with eleven calls is chatty at the default ten and not at eleven; ten is not
  chatty at default, and a custom lower threshold is used. Boundary-crossing calls split across callers in one root
  count together once, independent roots never add together, and another caller's unrelated edge or root cannot
  cause a finding. Zero is allowed, and invalid thresholds fail naming the property and value.
- AC-REP-25 (M13.3): Direct and multi-hop bounce-back fixture chains produce costs naming their complete chain,
  count and test when they cross the selected boundary; ordinary nested calls, unrelated chains and separate roots
  do not. The fixture's loop and bounce-back costs both name the tests that recorded them.
- AC-REP-26 (M13.3): Measured volume ranks matching static groups by each test's actual counts, breaks ties as
  specified and shows in-transaction counts. Overloads, multiple sites, lambda and method-reference origins and an
  unmatched observation have the specified attribution; no group count becomes an individual site's count.
- AC-REP-27 (M13.3): Every invalid-input case above, including a truncated last line, fails the goal with TL0083
  under both fail-on settings naming the file; all bad files appear in `inputs.unreadable`. Explicit legacy empty
  files and unknown keys pass; simultaneous blockers under `blocker` retain TL0082, and D-225's class/migration WARN
  behavior under `none` is unchanged.
- AC-REP-28 (M13.3): Off, loopback, external and `none` runs supply no recorded call rows for those modes, so the
  report draws no chatty or bounce-back finding from them; tracing does not change this. The outputs describe the
  unmeasured scope rather than declaring that no call costs exist.
- AC-REP-29 (M13.3): Markdown and JSON carry equivalent recorded findings, every required evidence key and test,
  the specified ordering, fixes and attribution; costs remain costs and volume remains info under either fail-on
  setting. The same evidence with a directory or jar host gives identical `report-version: 1` content.
- AC-REP-30 (M13.3): The sample's mode-matrix run enables recording, its internal run writes calls and its loopback
  and external runs write no rows for those modules. The CI report step consumes the internal run's files after the
  tests, without a clean deleting them, and produces recorded evidence naming the sample tests. M13.9 updates it to
  the named, finalized v2 run; stale/off-run files cannot satisfy it.
- AC-REP-31 (M13.3): The report guide documents recorder opt-in, file location, internal-only coverage, the chatty
  threshold, all three recorded kinds, grouped attribution, test names and malformed-input failure. The CHANGELOG
  records the recorder and recorded report findings.

- AC-REP-32 (M13.9): The API and goal explicitly select v2 run/root, validate claim/manifest/file provenance and
  read the exact listed files without Spring; reconcile Maven expected-classes with verified v2 class files.
  Stale, flat, foreign, renamed/deleted/unselected-test files cannot become current evidence. A requested missing run
  never degrades to no evidence. Explicit v1 input (including empty files) has coverage unknown, is not mixed with v2
  and old strict readers visibly reject v2's header.
- AC-REP-33 (M13.9): Under both fail-on settings, valid unresolved, failed/open/unfinalized, missing-participant,
  missing/extra-file or foreign-run evidence fails with exact TL0084 and persisted diagnostics. Missing/extra Maven
  inventory members in otherwise well-formed evidence are TL0084 with a rerun-recording fix, including with
  foreign/open class evidence or unresolved audit gaps (D-240). Malformed/unreadable v2/v1, invalid envelope/version,
  duplicate participant ids, competing class-file claims, context attributed/late counts, impossible counter
  reconciliation and truncated lines remain TL0083, even with an inventory mismatch; existing TL0082 behavior remains.
- AC-REP-34 (M13.9): Markdown and JSON show equivalent coverage/status/policy and coverage-scope, context capabilities,
  and label non-Maven/IDE coverage launcher-session only, without an independent execution inventory. Show reconciled
  class/context counts and tuple/reason diagnostics, including zero-call runs and unknown v1 counters. Unattributed,
  late, fixture or unlinked activity never invents a test-named finding, root or bounce-back. Exclusive ownership is
  labelled non-causal; static findings persist, severities stay unchanged and report-version stays 1.
- AC-REP-35 (M13.9): The sample's inherited POST /user/orders test produces its exact user-to-payment tuple under
  that public test name in the finalized v2 run and the report; an unrelated nonempty file cannot satisfy it.
  Guide/CHANGELOG document automatic Maven run ownership, exact goal/property wiring, the sole recording opt-in,
  IDE/non-Maven id/path selection, configurable 5 s deadline, audits/capabilities, exclusions, legacy unknown coverage
  and TL0083/TL0084 failures. CI consumes the same named finalized run, without guessing from disk.
- AC-REP-36 (M18.3): A selected finalized run with repeated cross-owner hits at a SQL calling site on a test-served
  provider thread produces a `SHARED_TABLE` finding with `source: recorded`, the calling site and the exact hit
  count in Markdown and JSON. An unfrozen pair is a `BLOCKER` and fails with TL0082 under `fail-on=blocker`. The
  same hit with a frozen pair is a `COST` and passes under `fail-on=blocker` in the absence of other blockers.
  Unrelated hits and an existing v2 run without SQL hits add no recorded table finding. Static findings and
  `report-version: 1` are preserved.
- AC-REP-37 (M18.3): Accept a valid `sql-header`/`sql-hit` sidecar and aggregate the same SQL tuple from two
  participants. Reject a malformed listed sidecar, including a nonpositive count, with TL0083 under both
  `fail-on` settings. A well-formed sidecar from another run or outside the selected manifest fails TL0084.
  Both codes can name `manifest.json` or `sql/<file>.jsonl` under `calls/runs/<id>/`. TL0084 can also name
  the `sql` directory when it is unavailable.
  The diagnostic text is identical when the same invalid or incomplete run is read from different recording roots.
- AC-REP-38 (M18.3): Compare the baseline and recorded bean and resolved table names without Spring or a
  database. In single- and multi-`DataSource` contexts, a pair freezes only hits on its exact bean and table.
  Identical table names on different beans yield separate findings and counts. `archive..orders` and
  `archive.orders` match independently on the same bean. A bean-less baseline line fails TL0030 before any
  pair from that file applies. An unfrozen hit contributes a blocker when its baseline contains only
  `table-frozen` (D-294).

### R-REP-04 — Precision

A blocker must come only from a rule Topolith already enforces (R-ARCH-02, R-ARCH-03, TL0026 or TL0044) or an exact
table-name match, catalog and schema included. Recorded SQL uses the R-ARCH-08 identity and the R-REP-03 baseline
match. Inferred loops, transactions and crossing events are costs, never blockers (D-212).
Recorded chatty and bounce-back evidence is also a cost, never a blocker; measured volume is info. Unattributed,
late, fixture or unlinked starts cannot justify a test-named recorded finding, and missing evidence cannot establish
safety (R-REP-03, D-226, D-228, D-230 through D-235). Display their audit counts/reasons and capability limits in both
outputs and `not-visible`. Verified v2 coverage is only of enabled eligible starts through finalization; v1 coverage
is unknown. Never treat a failed/unfinalized requested run as no findings or use context ownership to infer causal
parents. TL0084 is an evidence-verification failure, not a promoted recorded blocker, under either fail-on setting.

- AC-REP-19 (M12.3): The fixture reports all seeded blockers and no additional blocker; each blocker has permitted
  evidence. The directory host and its packaged jar give identical reports.
- AC-REP-20 (M12.4): Inferred loop, transaction and crossing-event findings never become blockers.
- AC-REP-21 (M12 gate): A listed contract whose methods carry `@HttpExchange`, served by a non-handler bean, has no
  unroutable finding, and a listed method without its own annotation is a TL0026 blocker only. An inferred contract
  served through a D-49 HTTP interface is one cost per contract and interface, and its TL0026 blocker without that
  interface names both fixes. A partly annotated inferred contract is one cost listing its unannotated methods that a
  controller maps itself; an unannotated and unmapped method is a TL0044 blocker, and an exchange or mapping on an
  interface declaration serves a plain concrete method. A `package-info` split across jars is read as the union of its
  declarations. A catalog or schema holding a `${...}` placeholder is a cost naming it.
- AC-REP-22 (M12 gate): `inputs.unreadable` names each malformed XML, YAML or JSON migration (a valid one over 3 MB is
  read), each scanned class ASM cannot read, a truncated one included, and each dependency class the analysis looked up,
  and no unconsulted dependency class (D-225). Under `fail-on=blocker` the goal fails with TL0083 naming them, alone or
  with TL0082; under `none` it logs a WARN. The WARN, TL0083 and the TL0081 note name at most ten inputs, then "and N
  more", while the report lists all. The goal skips `pom` packaging and fails with a compile hint when the classes
  directory is missing.
