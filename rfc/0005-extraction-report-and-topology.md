# RFC 0005 — Extraction report and topology as configuration in 0.2.0

- **Status:** accepted; Amendment 1 accepted (2026-12-06, owner)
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

### Amendment 1 — Recording every eligible call (M13)

**Status: accepted (2026-12-06, owner).** This amends R-3, D-226 and D-227; the rest of RFC 0005 remains accepted.
M13.4 specifies D-230 through D-235; M13.5–M13.9 implement and test the amendment. This section supersedes R-3
where its file location, capture or lifecycle rules differ.

**Motivation.** The current recorder drops eligible roots when a server or worker thread lacks the listener's
thread-local test identity. In the sample, the inherited `POST /user/orders` test exercises a user-to-payment call
but records no row for it; other recorded tests can make a nonempty-file check pass. Stale files from earlier runs
also look current, and the test JVM's working directory can differ from Maven's build directory. The result must
identify what was recorded, what was not attributable and which run owns it.

**Capture and ownership.** An enabled context recorder observes every enabled eligible internal module-call start,
including starts on threads without a test scope. It counts starts even when a call later throws. Each test invocation
gets an opaque unique identity, including repeated invocations of the same public class and method name. A call's
owner comes only from an explicit invocation token, an explicitly captured recorder ancestor, or a declared
exclusive-context session. Never infer an owner from the number of active tests. Resolve and preserve invocation
identity and immutable recorder ancestry independently; an identity does not establish a parent. Preserve a
captured root across a thread hop without reopening a stopped production observation. Continue aggregating public
rows by test and tuple with distinct root ordinals, transaction counts and proven bounce-back chains.

Install only when recording is enabled. A private Micrometer context registry and snapshot factory carry recorder
state alone; never capture the global registry or propagate transaction, security, tenant, MDC or other host state.
Use `io.micrometer:context-propagation` as a direct dependency of `topolith-spring-test` if these adapters need it.
Optional servlet, reactive, Boot client and broker integrations each have a class-presence guard. A missing optional
integration is safe and appears in capability metadata. A missing or no-op observation registry, explicitly disabled
module observations, or missing required recording infrastructure fails setup with TL0084. Host observation
predicates remain authoritative: coverage is of enabled eligible observations, not calls suppressed upstream. Without
`spring-tx`, transaction counts are zero. Do not instantiate dormant module beans or create scheduler or listener
infrastructure: `none` and `external` implementations remain inactive (INV-2, INV-7).

**Execution boundaries.** Capture identity and recorder ancestry at submission, not executor construction; compose
existing task decorators and cover the executor selected for `@Async`. Supply explicit task/function wrappers or an
explicit executor for `CompletableFuture`; an unwrapped common-pool call is retained and audited. Propagate supported
in-process async and after-commit listeners at submission without changing delivery, rollback or listener transaction
semantics. Broker delivery requires a test correlation adapter or explicit consumer scope. Autonomous scheduled ticks
are not assigned to the test active at registration. Test-controlled scheduled work can use an explicit scope.
WebFlux uses Reactor Context across subscription and scheduler hops, restores recorder state only around execution,
and clears it on completion, cancellation and error. Do not enable global automatic context propagation. Results,
exceptions, transaction suspension and production observation parentage must match recording off (INV-6).

For managed `TestRestTemplate`, `WebTestClient` and `MockMvc`, install test-only adapters that capture the token per
request, never when constructing a cached client. HTTP uses `X-Topolith-Test-Recording`; MockMvc may use a request
attribute. A test-server filter validates the token against its context, consumes the header before application
handling, restores recorder scope across asynchronous servlet dispatch and clears it on completion and error.
The adapter sends it only to the test host. Topolith's own outbound clients strip it and never forward it. Tokens are
opaque, short-lived and context-bound; invalid or conflicting tokens are audited, never accepted as an identity.
Unmanaged clients require the explicit adapter. The header carries no credentials, payload, trace id or parent link.

An opt-in **exclusive-context session** binds one fresh context permanently to one invocation, rejects a second owner
or reuse, and labels its attribution `exclusive-context`, not causal. It can assign otherwise opaque context activity
to that owner; it does not invent an ancestor or prove causality. Late calls retain the original owner. External inputs
must be isolated by the test. The ordinary shared-context policy is `causal`.

**Audit and failure boundary.** Partition every eligible start exactly once into attributed, unattributed, late or
positively identified startup/class-fixture activity; separately count linkage gaps and outstanding tracked work.
Keep tuple counts and reason codes for unassigned and late starts, plus an original public test name when known.
Zero active tests alone does not establish fixture work or autonomous scheduling. Only positively identified
startup/class-fixture work and autonomous scheduler ticks or broker deliveries without a test correlation are counted
without failing. A late start whose token identifies a finished invocation is counted as late against that invocation
and does not by itself fail; it is excluded from per-test findings. These categories remain visible in the audit.

TL0084 fails recording verification for an unknown or invalid token, conflicting owners, an unattributed start not
positively identified as autonomous or fixture activity, a missing parent for a call claimed as linked, or tracked
work still outstanding at the verification deadline. Known late work is reported but fails when it exposes an
outstanding tracked task or conflicting/invalid ownership. Persist diagnostics before reporting failure; never throw
into the observed business call. In particular, an unwrapped common-pool call is not assumed autonomous merely
because its source is unknown. Malformed or unreadable evidence remains TL0083; valid but incomplete evidence is
TL0084 under either report `fail-on` setting.

The Spring test listener opens and closes each invocation around per-method setup, execution and teardown, publishes
diagnostics even for a failed test, and verifies the class in `afterTestClass`. It waits at most five seconds for
tracked work by default (`topolith.test.record-calls.verification-timeout-ms=5000`, a positive integer), then records
outstanding counts and fails the test lifecycle with TL0084. Invalid timeout configuration fails setup with TL0084;
increasing the bound never permits unfinished work to be marked complete. The recording session's
JUnit Platform launcher-session integration starts before test execution and finalizes after all participating test
classes finish and publishes its participant completion; a build-level session coordinator supplies the shared run
id and verifies all registered test-JVM participants. Maven's `finalize-recording` goal seals registration and
uses an independent expected inventory: the classes actually run by this build's recording Surefire/Failsafe
executions, read from their own `TEST-*.xml` files in their configured reports directories. Self-registration alone
is insufficient. Use current-execution reports only, never stale files; unavailable reports directories,
unreadable reports/results or unprovable current-build ownership fail TL0084. Publish `complete` only after test-JVM
exit when every inventory class has this run's v2 file with a verified audit, all registered participants completed
and execution results show no fork crash or timeout, including ignored failures. Missing/extra class files,
incomplete participants and fork crashes/timeouts leave the manifest `failed` (TL0084). Fork B never registering
is detected by B's independent class inventory even when fork A registers and completes.

A non-Maven/IDE launcher coordinator seals at launcher-session close without an independent execution inventory.
The manifest records `coverage-scope: "maven-executions"` with sorted `expected-classes` for Maven, or
`coverage-scope: "launcher-session"` with `expected-classes: null` otherwise. Both report outputs show this scope;
verified IDE/non-Maven coverage covers only that launcher session's participating tests, without Maven's inventory
guarantee. Each participant registers before its first test; missing launcher integration or completion prevents
successful sealing. A second goal execution within that Maven session returns the same result without double counts.
Crashes, missing participants, unfinished work, failed verification and interrupted publication leave an unfinalized
or failed manifest;
report ingestion rejects it with TL0084. A report never substitutes for test-time verification. The boundary promises
coverage only through finalization, not arbitrary future work; tests must join work they require within that window.

**Format, run ownership and location.** Format v2 is UTF-8 JSONL. A class file retains its concrete binary class
filename and contains a mandatory first object `{"type":"header","format-version":2,"run-id":"...",
"test-class":"..."}`, followed by sorted `type: "call"` objects with the v1 `test`, `caller`, `callee`,
`contract`, `method`, `count`, `largest-per-root`, `in-transaction`, `roots` and `nested` fields, followed by exactly
one `type: "audit"` object. Call rows require an attributed start and a proven root; owned starts with missing
claimed ancestry are audit-only. The audit contains `run-id`, `status` (`open`, `complete` or `failed`), `policy`,
`capabilities`, `eligible-starts`, `attributed`, `unattributed`, `late`, `fixture`, `autonomous`, `linkage-gaps`,
`outstanding`, `unlinked-attributed` and `reasons`; `autonomous` is a subset of `unattributed`, and
attributed + unattributed + late +
fixture equals eligible-starts. Attributed equals call-row count sum plus audit-only `unlinked-attributed`.
Reasons carry category, reason code, count, tuple when known and original test when
known. The audit exists even when there are no calls. V1 row ordering, count and privacy rules still apply. Tokens,
payloads, authentication values, trace ids and timestamps never appear in evidence.

`topolith.test.record-calls.directory` names the output root. In Maven, the Topolith plugin's per-project
`prepare-recording` goal is bound to `initialize`: when recording is enabled it generates a fresh opaque run id,
creates a create-new claim under `runs/<run-id>/`, and sets the project's `topolith.test.record-calls.run-id` and
`topolith.test.record-calls.directory` properties. The latter is the normalized absolute
`${project.build.directory}/topolith/calls`, or an explicitly configured absolute directory. A relative Maven
directory override fails TL0084, avoiding Surefire/Failsafe user-property precedence reintroducing a relative path.
Maven adopters never supply a run id; a supplied Maven run-id override fails setup rather than replacing
the generated identity. Project properties, rather than session-wide user properties, isolate reactor projects.
Surefire and Failsafe must reference these properties explicitly in `systemPropertyVariables`; the guide will show
this fixed configuration (using the host's Topolith version as `topolith.version` and a project property
`<topolith.test.record-calls>false</topolith.test.record-calls>` as the disabled default):

```xml
<plugin>
  <groupId>io.github.rey5137</groupId>
  <artifactId>topolith-maven-plugin</artifactId>
  <version>${topolith.version}</version>
  <executions>
    <execution>
      <id>prepare-recording</id>
      <phase>initialize</phase>
      <goals><goal>prepare-recording</goal></goals>
    </execution>
    <execution>
      <id>finalize-recording</id>
      <phase>verify</phase>
      <goals><goal>finalize-recording</goal></goals>
    </execution>
  </executions>
</plugin>
```

Add this configuration to both the `maven-surefire-plugin` and, when used, `maven-failsafe-plugin` declarations:

```xml
<configuration>
  <systemPropertyVariables>
    <topolith.test.record-calls>${topolith.test.record-calls}</topolith.test.record-calls>
    <topolith.test.record-calls.run-id>${topolith.test.record-calls.run-id}</topolith.test.record-calls.run-id>
    <topolith.test.record-calls.directory>${topolith.test.record-calls.directory}</topolith.test.record-calls.directory>
  </systemPropertyVariables>
</configuration>
```

With that wiring, `-Dtopolith.test.record-calls=true` is the only adopter setting. Run
`mvn verify topolith:report -Dtopolith.test.record-calls=true -Dtopolith.module=payment`; the unbound report reads the
same project properties and the already finalized run. A `test`-only lifecycle must explicitly execute
`topolith:finalize-recording` after the tests and before the report. Preparing twice in the same project/session
reuses its claim; a new Maven session always creates a new id. A failed or crashed process, even with test failures
ignored, cannot be sealed as successful evidence. No launcher participants is a missing-infrastructure failure,
not proof of a zero-call run. Off, both goals and the launcher integrations touch no recording state or files.

For non-Maven and IDE execution the explicit run-id and directory properties remain available. Without an id the
launcher coordinator generates one per launcher session and announces its id and directory; without a directory the
root defaults to `target/topolith/calls` relative to that launcher's JVM working directory. It creates the claim
before any participant starts. Multiple JVMs sharing a non-Maven run must obtain the same id and absolute directory
from one coordinator. A later report invocation must name that run id and directory explicitly; a standalone Maven
report may use the properties to read a non-Maven or earlier finalized run without executing `prepare-recording`.
Never choose an id from files on disk or silently use the most recent run.

The coordinator alone registers participants and creates the immutable `claim.json`; a reused id from another
session fails TL0084. `manifest.json` records `format-version`, `run-id`, `status`, the exact class-file names,
registered participant completion states and context audits for starts lacking a known owning class. Class audits
hold starts with a known class, including late starts; context audits hold all other starts exactly once, never
charged to an arbitrary active class. Capabilities and policy are retained per context; a class or run combining
policies says `mixed` and retains the constituent policies. Class files and the manifest are atomically replaced
under coordinator ownership; duplicate class writers coordinate or fail, never overwrite. Clean temporary files on
success/failure and scavenge abandoned temporary writes only after establishing that their owner has stopped;
an interrupted run stays incomplete. Completed older runs are left intact until the caller cleans the output root.
The report reads only the requested run's finalized manifest and its listed files, validates all run ids and
completion states, and rejects missing, extra or foreign class files. Old runs, old flat files and unselected tests
cannot look current. A requested missing run fails TL0084; no requested run implies no v2 evidence. These rules
resolve both stale evidence and the writer/reader working-directory mismatch without disk-based discovery.

**Compatibility and scope.** V2's mandatory header is deliberately not a v1 row, so an old strict reader fails
visibly instead of silently ignoring audit data. A new reader may explicitly ingest legacy v1 files, but must label
their coverage `unknown` and never merge them as a verified v2 run. Explicit legacy selection uses
`topolith.report.recorded-format=v1` plus the directory property; the default is v2, with no automatic fallback.
R-TEST-07 gives the exact envelope/manifest schema, counters and bounded reason vocabulary.
Both report outputs add equivalent audit counts,
policy and capability information while keeping `report-version: 1` and static findings. Unattributed, late and
unlinked activity never supplies invented test-specific chatty or bounce-back findings. As before, skipped modes,
disabled observations and unexecuted code are unmeasured. D-226's loopback and external exclusions remain: a test
invocation header does not recover the missing module-call parent. Tracing presence must not change the result.

**Rejected alternatives.** A singleton-active-test fallback silently assigns unrelated or late work to a test;
tracing-dependent linkage changes coverage with the classpath; HTTP adapters alone miss other execution boundaries;
documentation alone leaves real route calls unmeasured; exclusive context ownership alone is costly and cannot prove
parent links. Explicit propagation plus audit and an optional exclusive session addresses these limits.

**Owner decisions (2026-12-06).** All four recommendations accepted, with automatic Maven run ownership:

1. Accept the capture and TL0084 partition above: identified autonomous, fixture and late activity is counted without
   failing unless it also meets an explicit failure condition.
2. Accept shared absolute output and the launcher/coordinator boundary. Maven generates the id and claim through
   `prepare-recording`, supplies both properties to tests and the report, and seals through `finalize-recording`;
   no adopter-generated id is required. Non-Maven/IDE launchers generate a session id when omitted; reports name it.
3. Accept the five-second deadline, configurable through `topolith.test.record-calls.verification-timeout-ms`;
   incomplete work never becomes complete merely because the deadline expires.
4. Retain D-226's loopback exclusion for M13. Reopening it needs a separate parity and recorder-parent validation;
   the invocation header alone does not recover parent links. There are no remaining owner questions here.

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

**T-2. The goal.** `topolith:generate`, bound to `process-classes` in each host project (D-245), after compilation
has produced the host's own module descriptors. The host's deployable name
is `topolith.deployable`, by default the artifact id. It writes the deployable's settings as
`META-INF/topolith/topology.properties` directly into the build output directory, with the deployable name and a hash
of the file. Because the file is in build output before AOT processing, N-1's build-time record (D-170) covers it
unchanged (INV-9).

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

**M14, spike 3.** Six throwaway tests ran against Spring Boot 4.2.0 with a real `SpringApplication` and an
`EnvironmentPostProcessor` registered in a fixture's `META-INF/spring.factories`. The processor loaded class-path
`META-INF/topolith/topology.properties` with `PropertiesPropertySourceLoader` and inserted it with `addLast`.

Claim 1 failed its lowest-precedence requirement, although AOT visibility passed. `ApplicationContextAotGenerator`
ran Topolith's `TopologyAotProcessor`; the compiled generated initializer registered `RecordedTopology` with the
file's `sample=none` mode. `AotTopologySettings.check` accepted the unchanged file and raised exactly TL0063 after
the file's mode changed to `internal`. The source was last when the processor inserted it, but `SpringApplication`
subsequently moved `applicationInfo` and `defaultProperties` to the end. In a separate precedence test,
`SpringApplication.setDefaultProperties` supplied `topolith.modules.sample.mode=internal`; the generated `none`
won instead, and `defaultProperties` was last. An EPP's `addLast` alone therefore did not preserve lowest precedence.

Claim 2 passed. `OriginLookup.getOrigin` returned a `TextResourceOrigin` for the generated mode key, including the
class-path resource and line/column. `PropertySourceOrigin.get` and `ConfigurationPropertySources` returned
`PropertySourceOrigin` wrappers identifying that same source; unwrapping `getOrigin()` reached the same text origin.
The actuator could therefore report the generated property's origin through Boot's real lookup APIs.

Claim 3 passed. The tested discriminator first excluded the generated source itself, retained the underlying
property source from `PropertySourceOrigin`, and unwrapped its `getOrigin()` chain to `TextResourceOrigin`. For an
`OriginTrackedMapPropertySource`, it then unwrapped `OriginTrackedResource.getResource()` around the text origin's
resource: `ClassPathResource` meant packaged configuration; a filesystem resource meant outside configuration.
ConfigData's class-path `application.yml`, profile-specific `application-blue.yml`, and an imported class-path
`.properties` file were packaged. A filesystem file supplied through either `spring.config.location` or
`spring.config.import` was outside (`FileUrlResource`). These checks did not infer packaging from `isFile()` or
parse a resource's display name. Command-line arguments, a real JVM system property, an environment-variable
property source processed by Boot, and `TestPropertySourceUtils` inlined test properties were outside; each won
over the generated value and retained an identifying origin. The variable's origin named
`TOPOLITH_MODULES_SAMPLE_MODE`.

The test-compile command passed. The final targeted test run reported six tests, one failure, no errors and no
skips: only the lowest-precedence test failed. No main code changed, and the throwaway test was removed. M14 spec
work stopped for the owner decision required by the failed-spike gate: how to preserve the generated source's
lowest precedence after `SpringApplication` reordered its sources.

D-241 (M14.1, 2026-12-07; owner) resolves the gate: insert the generated source directly above `defaultProperties`,
whose disagreeing values count as packaged conflicts, while `applicationInfo` carries no `topolith.*` keys.
