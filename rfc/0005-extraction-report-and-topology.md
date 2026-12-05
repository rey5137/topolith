# RFC 0005 — Extraction report and topology as configuration in 0.2.0

- **Status:** accepted
- **Affects:** R-ROAD-01, R-ROAD-02, R-BUILD-01, R-BUILD-02, R-MODE-01, R-VAL-* (the actuator's property origin);
  RFC 0001 §4.1, §9, §10; INV-2, INV-3, INV-4, INV-7, INV-9 (applied, not changed)
- **Decisions:** the release scope and order as D-210, R-1 to R-6 as D-211 to D-214, T-1 to T-6 as D-215 to D-217
  and K-1 to K-2 as D-218 (`docs/spec/reference/92-decisions-questions.md`)
- **Discussion:** none (owner decision)

## Summary

This RFC plans release 0.2.0. It takes RFC 0001 §10's "0.4" row, since the "0.2" and "0.3" rows shipped in 0.1.0
(RFC 0004, D-184), and renumbers the later rows: legacy adoption becomes 0.3.

- **Extraction report (R-1 to R-6).** `mvn topolith:report -Dtopolith.module=payment`, run in a host that has every
  module on its class path, writes a report of what would break or cost more if `payment` ran in another process:
  - **blockers:** code that compiles and passes in a monolith and fails once the module is split out (a frozen
    non-API reference, a prohibited contract type, an unroutable contract method, a shared table);
  - **costs:** code that keeps working, more slowly or with different failure modes (each call site that turns
    remote, calls inside loops and transactions, call chains that bounce back, events that start crossing a broker);
  - evidence from the bytecode, and, when the test suite ran with the new call recorder, from real calls.
- **Topology as configuration (T-1 to T-6).** One `topology.yml` at the product repo root lists every deployable and
  each module's mode in it. `topolith:generate`, run in each host's build, checks the file against that host's class
  path and against the other deployables, and writes the host's `topolith.modules.*` settings into its JAR.
- **Kubernetes output (K-1, K-2).** `topolith:generate` can also write a Kubernetes `Service` per serving deployable
  and a Helm values fragment. It writes no chart and no `Deployment`.

## Motivation

- **"Should we split payment?" has no evidence today.** 0.1.0 makes a split safe *after* the decision: loopback and the
  mode matrix prove parity, and startup fails loudly on a broken topology. Nothing helps *make* the decision. An
  adopter finds the blockers by trying the split: a frozen baseline entry that turns into a `NoClassDefFoundError`, a
  table two modules write, a contract call inside a loop that was free in-process. RFC 0001 §10 calls this report
  "the headline demo", and it is the one piece of the RFC's "five features that set Topolith apart" not yet built.
- **Each host repeats the topology, and nothing checks the hosts against each other.** In the sample, `hybrid` points
  `payment` at `http://localhost:8081` and `payment-service` serves it there; nothing links the two. A host can name a
  service id that no deployable serves, or turn a module external that no deployable exposes, and the error shows up
  only as `ModuleUnavailableException` at the first call. INV-4 promises loud failure; today it stops at the process
  boundary.
- **Deployment manifests drift from the topology.** A `Service` name, a discovery id and a `remote.service-id` are
  written by hand in three places.

## Design

### Part R — Extraction report

**R-1. The goal.** `topolith:report` runs in a host project (`mvn -pl apps/monolith topolith:report
-Dtopolith.module=payment`). It is not bound to a phase.

- It reads the host's runtime class path: module descriptors, API descriptors, compiled classes, packaged baselines
  and `db/modules/<id>` scripts. It never starts a Spring context.
- The model is "this host, with one module moved to another process": every other module keeps the place it has in
  the host. With T-1's file present, `-Dtopolith.target=<deployable>` reads the moved module's peers from that
  deployable instead (which modules it would call as external, which it would run internal).
- An unknown module id, or a module whose implementation is not on the host's class path, fails the goal with a new
  TL code.
- Output: `target/topolith/report/<id>.md` for people and `<id>.json` for tools (`report-version: 1`).
- `-Dtopolith.report.fail-on=blocker` fails the build when a blocker is found; the default is `none`. A CI job can
  so keep a module that is meant to stay extractable from growing blockers.

**R-2. Static findings.** Each finding names its kind, its severity, the classes and members involved and the fix.

| Kind | Severity | Found when |
|---|---|---|
| Frozen non-API reference | blocker | A baseline entry (R-ARCH-03) crosses the moved module's boundary in either direction. It passes startup today and has no class to load once the module is remote. |
| Prohibited contract type | blocker | A contract the module provides or calls, or an event it publishes or listens to, fails R-ARCH-02 (D-56, D-208). A frozen ArchUnit violation is reported here too. |
| Unroutable contract method | blocker | A provided contract method has no `@HttpExchange`-family annotation (TL0026's condition) or is implemented only by a non-handler bean (TL0044's condition, D-126). |
| Shared table | blocker | An entity of the moved module and one of another module map the same table (`@Table`, `@Entity` name, default naming), or a migration outside `db/modules/<id>` creates or alters a table the module maps. |
| Call becomes remote | cost | Each call site from another module to the moved module's contracts, and from it to theirs: caller method, contract method, count. |
| Call in a transaction | cost | The calling method or class is `@Transactional`. D-2 already suspends the transaction, so nothing changes in behaviour; the finding says the caller cannot roll the callee back and needs a compensation if it assumes it can. |
| Call in a loop | cost | Backward branch, lambda creation in one, or direct JDK iteration per D-219. |
| Event starts crossing | cost | A `@TopolithEvent` the module publishes has a listener elsewhere, or the reverse. The new host needs a transport and a persistent registry (R-EVT-04, R-EVT-05); the finding says which the host's class path already has. |
| Required peer | info | Each module the moved module `requires`: the new host must run it internal or external. |
| Audience route moves | info | Each audience route (R-AUD-02) the module serves, whose gateway target changes. |

The report states what bytecode cannot see: reflection, SpEL, Spring Data derived and native queries, string-built
SQL, calls through a dependency that is not on the host's class path and other higher-order calls (D-219).

**R-3. Recorded findings.** `topolith-spring-test` adds a call recorder: an `ObservationHandler` on the existing
`topolith.module.call` observation (R-EXT-11), on when `topolith.test.record-calls=true`. For each test it appends to
`target/topolith/calls/<test class>.jsonl`: caller module, callee module, contract method, call count, the largest
count within one root call, how many ran inside a caller transaction (the D-2 counter's condition), and nested calls
(a parent observation's module calling back into its caller).

The report reads those files when present and adds, each naming the test that produced it:

| Kind | Severity | Found when |
|---|---|---|
| Chatty call | cost | One root call makes more than `topolith.report.chatty-threshold` (default 10) calls to the same contract method. |
| Call chain bounces back | cost | During a call into the moved module, the module calls back into its caller: one round trip becomes three. |
| Measured call volume | info | Calls per test for each contract method, so the static call sites are ranked by real use. |

The recorder is test-only, writes nothing when off, and records only modules that run (INV-2). Recording runs in
internal mode, so it measures the monolith the adopter has today.

**R-4. The library under the goal.** The analysis lives in a plain Java module, `topolith-tooling` (JDK, ASM,
SnakeYAML), behind a small `@Incubating` API (`ExtractionReport.analyze(classPath, moduleId, options)`). The Maven goal
is a thin front end. A Gradle task, or a JUnit test calling the API, can follow without another design.

**R-5. Precision over recall.** A blocker must be real: each blocker kind comes from a rule Topolith already enforces
somewhere (R-ARCH-02, R-ARCH-03, TL0026, TL0044) or from an exact table-name match. Anything inferred (loops,
transactions, crossing events) is a cost, never a blocker.

**R-6. Exit criterion (RFC 0001 §10).** A fixture product seeds one case of every finding kind, and the report lists
each of them, with no other blocker. The sample's `payment`, which `hybrid` and `payment-service` already run split,
reports zero blockers.

### Part T — Topology as configuration

**T-1. The file.** `topology.yml`, by default at the Maven multi-module root (`topolith.topology.file` overrides it).
The module map mirrors `topolith.modules.<id>.*`, so the keys and the docs are the ones adopters already use (it
replaces RFC 0001 §9's `internal: [...]` lists, which cannot carry `expose` or a per-module `remote`).

```yaml
version: 1
deployables:
  monolith:
    modules:
      user: { mode: internal, expose: true }
      payment: internal
  payment-service:
    service-id: payment-service          # discovery name; default: the deployable name
    modules:
      payment: { mode: internal, expose: true }
      user: none
  hybrid:
    modules:
      user: { mode: internal, expose: true }
      payment: { mode: external, service: payment-service }
  legacy-host:
    modules:
      billing: { mode: external, remote: { url: "${BILLING_URL}" } }
```

- `service: <deployable>` points an external module at another deployable of the file. It becomes
  `remote.service-id` from that deployable's `service-id`, or `remote.url` when the deployable declares
  `url:` (placeholders pass through to runtime).
- `remote:` stays for a module served outside the file, such as a legacy service.
- Timeouts, retry, circuit breakers and audiences stay in each host's own configuration. The file holds only the
  topology: modes, exposure and where each external module is served.

**T-2. The goal.** `topolith:generate`, bound to `generate-resources` in each host project. The host's deployable name
is `topolith.deployable`, by default the artifact id. It writes the deployable's settings as
`META-INF/topolith/topology.properties` into the generated resources, with the deployable name and a hash of the
file. Because the file is in the JAR before AOT processing, N-1's build-time record (D-170) covers it unchanged
(INV-9).

**T-3. Build-time checks.** Each fails the goal with a new build-time TL code naming the deployable, the module and the
fix:

- a module known on the host's class path (a module or API descriptor, D-31) that the deployable does not list
  (INV-3, moved from first startup to the build);
- a listed module with no descriptor on the class path (TL0016 and TL0002's conditions);
- `service: X` where X is not a deployable, or does not run the module `internal` with `expose: true`;
- an internal module whose `requires` is `none` in the same deployable;
- an unknown key, an unsupported `version`, or a deployable named twice.

Checks across deployables read only the file; checks against modules read only this host's class path. No goal needs
another host's build, so each host builds alone as today.

**T-4. Runtime.** When `META-INF/topolith/topology.properties` is present, an `EnvironmentPostProcessor` in
`topolith-spring-boot` adds it as the lowest-precedence property source. Two cases:

- **A packaged config file disagrees** (an `application*.yml` or `.properties` on the class path sets one of the
  generated keys to another value): startup fails with a new TL code naming both values and both origins (INV-4).
  Setting the same value is allowed, so a host can move to the file one module at a time.
- **An outside source overrides** (command line, system property, environment variable, a test's property source):
  it wins, as Boot's ordering already says, and the `topolith` actuator endpoint shows the origin of each module's
  mode. The mode matrix and container tests keep working.

**T-5. Hosts without the file are unchanged.** No resource, no property source, no check. Without the goal in its
build, a host behaves exactly as in 0.1.0.

**T-6. The sample moves to the file.** The sample's hosts (`monolith`, `hybrid`, `payment-host`, `gateway`) and
`payment-service` get their topology from one `samples/topology.yml`. Their `application.yml` keep timeouts and the
other settings.

### Part K — Kubernetes output

**K-1. Opt-in manifests.** With `<kubernetes>true</kubernetes>`, `topolith:generate` also writes, for a deployable that
exposes a module:

- `target/topolith/kubernetes/<deployable>-service.yaml`: a `Service` named by its `service-id`, port from the
  deployable's `port:` (default 8080), selector `app.kubernetes.io/name: <deployable>`;
- `target/topolith/helm/<deployable>-values.yaml`: a values fragment with the deployable's `topolith.modules` map, for
  an adopter's own chart to merge.

**K-2. What it does not write.** No chart and no `Deployment`, `Ingress` or probes: image, resources and rollout
belong to the adopter's chart, and tools such as Eclipse JKube already generate them. Topolith writes only what the
topology decides, so the names cannot drift from `remote.service-id`.

### Layering (INV-7)

| Piece | Module | Guard |
|---|---|---|
| Topology file model and checks, report analysis | new `topolith-tooling` (JDK, ASM, SnakeYAML) | build time only; an ArchUnit rule keeps it off every runtime module's dependencies |
| `topolith:report`, `topolith:generate` | `topolith-maven-plugin` | — |
| Generated property source and conflict check | `topolith-spring-boot` | present only with the generated resource |
| Call recorder | `topolith-spring-test` | test only, off by default |

`topolith-core` stays JDK-only; the runtime reads only the generated `.properties`, never YAML.

### Milestones (release 0.2.0)

- **M12, report from bytecode:** R-1, R-2, R-4, R-5, R-6, with `topolith-tooling` and the fixture product.
- **M13, recorded evidence:** R-3, and the report merging it.
- **M14, topology file:** T-1 to T-6. Its "Model:" line is `opus` / `high` with an architect review (activation,
  INV-3, INV-4, AOT).
- **M15, Kubernetes output and release:** K-1, K-2, the docs (a report page, a topology page, the roadmap) and
  the 0.2.0 release.

The report goes first: it needs nothing from the topology file, and it is the part adopters cannot build themselves.

### New ids (numbered at acceptance)

- **Rules:** R-REP-01 to R-REP-04 (goal and output, static findings, recorded findings, precision) in a new
  `api/17-report.md`; R-TOPO-01 to R-TOPO-04 (file, generation, build checks, runtime source) and R-TOPO-05
  (Kubernetes output) in a new `api/18-topology.md`; amendments to R-BUILD-01 and R-BUILD-02 (`topolith-tooling`),
  R-ROAD-01 (0.2.0 scope) and R-TEST (the recorder).
- **TL codes** (TL0081 onward): report on an unknown or absent module; report blocker under `fail-on=blocker`;
  invalid topology file; known module missing from a deployable; listed module without a descriptor; `service:`
  naming no serving deployable; required module `none` in the deployable; packaged config disagreeing with the
  generated topology.
- **ACs:** one fixture per finding kind; the sample `payment` report with zero blockers; recorder files from a mode
  matrix run; each build check; the conflict and override cases of T-4; an AOT host built from the file passing the
  drift check; INV-2: a `none` module gets no recorder entry and no generated key beyond its `mode`.

## Compatibility

Nothing released breaks.

- `topolith:report`, `topolith:generate`, `topolith-tooling`'s API, `topology.yml`'s schema, the report JSON and the
  recorder are new and `@Incubating`.
- A host without the generated resource is unchanged (T-5).
- A host that adopts the file and still sets the same values in `application.yml` starts; only a disagreeing value
  fails (T-4).

This amends:

- RFC 0001 §4.1 (`topolith-tooling` joins the module list);
- RFC 0001 §9 (the file's shape, T-1);
- RFC 0001 §10, `delivery/62-roadmap.md` and `docs/site/docs/roadmap.md` (0.4's scope is 0.2.0; legacy adoption
  becomes 0.3; the "Later" row is unchanged).

## Alternatives

- **Report as an actuator endpoint or a startup log.** It would see real beans, but needs a running context with the
  module's infrastructure, and a decision tool should not need a database. A JUnit call to R-4's API covers the
  "inside a test" use.
- **Runtime-only evidence (recorder, no bytecode analysis).** Precise for what tests reach, silent for what they do
  not, and blockers such as a frozen reference never show up as a call.
- **Shared tables from SQL at runtime.** A Hibernate `StatementInspector` sees native and derived queries, which
  bytecode cannot. It is the 0.3 data-ownership check (RFC 0001 §8); the report reads its output once it exists.
- **`spring.config.import` of `topology.yml` at runtime.** No build step, but a file path at runtime, no checks
  across deployables, and nothing baked into the JAR for AOT.
- **Generated config wins over `application.yml`.** Simpler, but a stale `application.yml` would be ignored silently
  (INV-4).
- **A full Helm chart.** It would own image, probes and resources, which every adopter sets differently. Plenty of
  tools generate those; none know the topology.
- **0.1.1 hardening first** (Gradle, unverified broker failure paths). The owner chose 0.2.0.
- **Do nothing.** Topolith keeps proving a split is safe after it is made, and never helps decide it.

## Unresolved questions

Owner decisions, all accepted as recommended on 2026-12-05: the report first (D-210); the recorder in 0.2.0 (D-213);
packaged config that disagrees fails and outside sources win (D-217); a `Service` and a values fragment only (D-218);
the module name `topolith-tooling` (D-214).

Spikes, each run at the start of the milestone that needs it, before its first slice:

1. **M12:** ASM finds a call inside `for`, `while` and enhanced-`for` loops compiled by javac 21, and misses no call
   site that ArchUnit's method-call view sees.
2. **M13:** a parent `topolith.module.call` observation is visible to the recorder in internal and loopback mode, so a
   bounce-back chain is detectable.
3. **M14:** the generated property source is visible to the AOT processor and to the actuator's origin lookup, and
   Boot's `PropertySourceOrigin` tells a packaged config file from an outside source.

A spike that fails reopens its decision before the milestone is planned.

### Spike results

**M12, spike 1.** ASM found the fixture's `for`, `while`, `do-while`, array and `Iterable` enhanced-`for`, nested,
and `continue`/`break` loop calls using backward branches, including a call in a loop condition. A comparison with
ArchUnit's method and constructor calls passed for the fixture and all 32 compiled `topolith-core` and
`topolith-maven-plugin` main classes: no call sites differed in either direction, so every class had zero differences.

ArchUnit attributes calls in lambda bodies to the enclosing method; ASM sees a synthetic `lambda$` method. The spike
matched the views by following LambdaMetafactory bootstrap handles transitively to the enclosing method and retained
the synthetic origin separately. The fixture's lambda-body calls are outside a backward branch in their synthetic
methods, while the `invokedynamic` creating the outer lambda is inside a loop. D-219 defines how M12.4 reports them.

The scan recorded invokedynamic separately: three instructions in the fixture (including a method reference) and
141 in the main-class corpus. These are not `MethodInsnNode` calls; method references are not included in ArchUnit's
method-call view. Their presence therefore does not constitute a call-site parity difference.

**M13, spike 2.** A throwaway two-module fixture called from alpha into beta, whose provider called back into
alpha's contract. Both internal and loopback modes ran with and without a caller transaction, without Micrometer
Tracing. An `ObservationHandler` captured each `ModuleCallContext` at `onStart`, its complete parent chain and the
registry's current observation. The two mode cases passed their assertions about the observed behavior on 2026-12-05.

In internal mode, beta's outer call had no parent, and alpha's inner call had that same outer observation as its
direct parent and as the registry's current observation. Both ran on the calling thread. Walking the module-call
ancestors identified the outermost `topolith.module.call` as the root of both calls.

In loopback mode, beta's provider ran on an HTTP server thread. Its current observation, also the inner alpha
call's parent, was `http.server.requests` with no parent. Neither that observation nor any ancestor of the inner
call referred to the outer beta call. The outer call had no parent, so walking module-call ancestors treated both
calls as separate roots and could not identify their shared root call.

In both modes the handler saw `module.id`, `module.mode`, `caller.module`, `contract`, `method` and `exception`,
with no high-cardinality keys or transaction field in the context. At `onStart`,
`TransactionSynchronizationManager.isActualTransactionActive()` read the D-2 counter's condition before the internal
boundary suspended the caller's transaction: true for the outer call made inside a transaction, false for the outer
call made outside one, and false for both inner calls. The providers ran outside the caller's transaction.

A configured R-EXT-12 MDC key reached the loopback provider and the inner call unchanged. The captured HTTP headers
had no `traceparent` or `b3`. `ObservationHandoff` retained the observation as a client request attribute and reopened
its scope around the client exchange; it did not carry the observation to the server. R-EXT-12 carries configured
MDC and tenant values, not an automatically generated root-call identity; R-EXT-11 assigns W3C trace propagation to
Micrometer Tracing. Existing propagation therefore supplied no automatic parent link to this handler without tracing.

The internal parent-link spike passed; the loopback parent-link spike failed without tracing. No main code changed,
and the throwaway test was removed. M13 spec work stops for the owner decision required by the spike gate.

D-226 (M13.1, 2026-12-05; owner) resolves the gate: record internal calls only and skip loopback/external calls.
