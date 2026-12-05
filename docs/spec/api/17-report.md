# 17 — Extraction report

This file specifies the build-time extraction report's goal, static findings, precision and output.
The reactor and dependency boundaries are in `delivery/61-build-release.md`; diagnostics are in
`reference/90-catalog.md`. Recorded findings are specified in M13.1.

## Rules

### R-REP-01 — Goal and output

`topolith:report` is an unbound Maven goal run in a host project with `-Dtopolith.module=<id>` (D-211). It reads the
host runtime class path: module and API descriptors, compiled classes, packaged baselines and every migration script.
It treats `db/modules/<id>` scripts as the selected module's own. It does not start a Spring context. The report models
this host with the selected module moved to
another process; other modules retain their host placement. M14.5 adds `-Dtopolith.target=<deployable>` to obtain the
moved module's peers from the topology file instead.

The `@Incubating` `ExtractionReport.analyze(classPath, moduleId, options)` API lives in build-time
`topolith-tooling` (D-214). It writes, through its report writers, Markdown at `target/topolith/report/<id>.md` and
JSON at `target/topolith/report/<id>.json`; both carry `report-version: 1`. An unknown module or a module whose
implementation is absent from the host class path fails with TL0081. `topolith.report.fail-on` defaults to `none`;
`blocker` fails with TL0082 when the report contains any blocker and with TL0083 when an input was unreadable (D-225).

**Versioning (D-223).** `report-version` stays 1 for additive changes: new kinds, new optional keys (including new
evidence keys) and new `inputs` counts. Consumers must ignore unknown keys and kinds. Removing or renaming a key or
constant, or changing a key's meaning, bumps the version. `ExtractionReport.Options` grows only through
`Options.defaults().withX(…)`. Until 0.2.0 is tagged, M13 may add record components without a version bump. No report
value names a local path: a directory host and the same host packaged as a jar give identical reports.

**JSON vocabulary.** Keys appear in the order listed. Markdown carries the same content: an input table, one table per
finding with `severity`, one `evidence.<key>` row per role, one `class` and one `member` row per list entry, `message`
and `fix`, and a "Not visible to bytecode" list.

| Location | Keys or constants |
| --- | --- |
| Top level | `report-version`, `module-id`, `inputs`, `findings`, `not-visible` |
| `inputs` | `modules`, `apis`, `baselines`, `migrations`, `classes`, `skipped-classes` (integers), `unreadable` (string array: dotted class names ASM cannot read and migration paths that do not parse, sorted; D-225) |
| `findings[]` | `kind`, `severity`, `evidence` (object of strings, keys in the order below), `classes`, `members` (string arrays in analysis order), `message`, `fix` |
| `severity` | `BLOCKER`, `COST`, `INFO` |
| `kind` | `FROZEN_NON_API_REFERENCE`, `PROHIBITED_TYPE`, `UNROUTABLE_CONTRACT`, `SHARED_TABLE`, `REMOTE_CALL_SITE`, `TRANSACTIONAL_BOUNDARY`, `CALL_IN_LOOP`, `EVENT_BOUNDARY`, `REQUIRED_PEER`, `AUDIENCE_ROUTE` |

Evidence keys per kind. Class values are binary names; a `member` is `Owner#name` plus a method descriptor, a field
`Owner#name`, `super-interface` or `event type`; a `count` is a decimal string. `test` and `call-site` are reserved for
M13.

| Kind | Evidence keys |
| --- | --- |
| `FROZEN_NON_API_REFERENCE` | `from` (referencing class), `to` (referenced non-API class) |
| `PROHIBITED_TYPE` | `contract` or `event` (the subject), `type` (the prohibited type), `member` (where it is used) |
| `UNROUTABLE_CONTRACT` | Blocker: `contract`, `member` (the unroutable method). Cost (D-224), with the affected methods in `members` and no `member`: `contract`, `http-interface` (a D-49 HTTP interface extending it) for a contract that carries no `@HttpExchange`, or `contract` alone for a partly annotated contract |
| `SHARED_TABLE` | `table` (the moved module's entity table, `catalog.schema.name` with absent parts left out), `entity` (the moved module's), then `other-entity` (another module's) or `migration` (class-path-relative path of the outside script) |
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

### R-REP-04 — Precision

A blocker must come only from a rule Topolith already enforces (R-ARCH-02, R-ARCH-03, TL0026 or TL0044) or an exact
table-name match, catalog and schema included. Inferred loops, transactions and crossing events are costs, never
blockers (D-212).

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
