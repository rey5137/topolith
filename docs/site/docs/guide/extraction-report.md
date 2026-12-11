# Extraction report

The `topolith:report` Maven goal analyzes a host's runtime class path without starting Spring. It models the selected
module as moved to another process while the host's other modules retain their placement. The goal is unbound: run it
explicitly in a compiled host project. The report and its tooling API are `@Incubating`.

Set `topolith.module` to the id of a module whose implementation is on the host runtime class path. Set
`topolith.report.fail-on` to `none` (the default) to produce a report even when blockers exist, or `blocker` to fail
when at least one blocker exists. An unknown or absent module fails with `TL0081`; blockers under `blocker` fail with
`TL0082` after the files are written.

Set `topolith.target` to use a deployable from the [topology file](../topology.md#report-on-a-target-deployable)
for the moved module's peer placement. The target must list the moved module as internal (`TL0088`).

Run the goal on the host project only: from a multi-module checkout pass `-pl <host>` (with `-am` if its modules are not
installed) or `-f <host>/pom.xml`. The goal skips `pom` packaging with an info message. It reads the host's compiled
classes, so run `compile` first (`./mvnw compile topolith:report ...`); a missing `target/classes` fails with a hint to
compile, but a stale one is read as it is.

An input the report cannot read, such as a class file newer than the analyzer supports or a Liquibase XML, YAML or JSON
changelog that does not parse, may hide a blocker. Such inputs are listed in `inputs.unreadable` and logged as a
warning.
Under `blocker` they fail the goal with `TL0083`, with or without blockers, after the files are written. The goal reads
every migration, and each class in the host output and the module packages, plus any other class an analysis step looks
up; a dependency class nothing looks up is not listed. Messages name at most ten inputs, and the report has the full
list.

The goal writes `target/topolith/report/<id>.md` and `target/topolith/report/<id>.json` under the host build directory.
Both use report version 1. The report groups findings as **blockers** (issues to resolve before extraction), **cost**
(consequences to plan for), and **info** (context for the new host). Its **not visible** section lists the limits of
bytecode analysis, such as reflection, dynamic SQL, physical naming strategies and higher-order calls. A blocker
comes only from a rule Topolith enforces at startup or an exact table match. A near miss of the same kind is a cost:
a contract served through a separate HTTP interface, a partly annotated contract, or a table name that only the
default schema would make shared. Filter on `severity`, not `kind`.

Each JSON finding has a `kind`, a `severity`, an `evidence` object naming each role (for example a frozen reference's
`from` and `to`, or a remote call's `caller`, `callee` and `count`), the involved `classes` and `members`, a `message`
and a `fix`. Report version 1 changes only by adding kinds, keys and input counts, so a CI script should ignore keys
and kinds it does not know. `inputs.unreadable` is a list of strings: dotted class names and migration paths. The report
names no local paths, so it does not depend on where the host was built.

## CI example

After checking out the full history and setting up Java, install the reactor into the CI runner's Maven repository,
then run the goal on the sample host. Upload `samples/hosts/monolith/target/topolith/report/` even on failure so the
findings remain available.

```text
./mvnw -B -q install -DskipTests
version="$(./mvnw -q help:evaluate -Dexpression=project.version -DforceStdout)"
./mvnw -B -f samples/hosts/monolith/pom.xml \
  "io.github.rey5137:topolith-maven-plugin:${version}:report" \
  -Dtopolith.module=payment -Dtopolith.report.fail-on=blocker
```

## Recorded call evidence

See [Recording calls](../testing.md#recording-calls) for opt-in, Maven wiring, run selection, adapters and audit
semantics. Select a finalized v2 run explicitly for a standalone report; legacy v1 coverage is unknown.

JSON and Markdown always include recording coverage, even for static reports without recording selection. That
representation has `coverage: "not-requested"`, null `format-version`, `run-id` and `audit`, unknown `coverage-scope`,
`status` and `policy`, and empty `contexts`. Markdown renders null values as `unknown`; `report-version` remains 1.

The report names the producing test for chatty calls, bounce-back chains and measured call volume. Chatty calls
exceed `topolith.report.chatty-threshold` per root (default 10); set it to a non-negative integer to change the limit.
Bounce-backs show the full chain and its count. Volume is ranked per test, with in-transaction counts. Observations
are attributed to a group of matching static sites, including overloads and lambda origins; no individual site is
claimed to have executed. A row with no visible site is labelled accordingly. These findings are costs or information,
never blockers. Malformed input fails with TL0083, including duplicate participant ids, competing class-file claims,
class-owned attributed/late starts in context audits and counters that cannot reconcile. Incomplete or unresolved
coverage fails with TL0084 under either fail-on setting. Missing or extra expected-class inventory members in otherwise
well-formed evidence also fail with TL0084 and the fix to rerun the recording, including alongside foreign/open class
evidence or unresolved audit gaps. An inventory mismatch does not hide malformed input.

Recorded inputs are counted as `recorded-files` and `recorded-tests`. The finding kinds are `CHATTY_CALL`,
`BOUNCE_BACK` and `MEASURED_CALL_VOLUME`. Their evidence names the `test`; volume evidence also names the
`call-site` or says `not visible to bytecode` when no static site matches.

[Data ownership](../data-ownership.md) adds recorded `SHARED_TABLE` findings from the same finalized run.
Each finding gives the data source, resolved table, owner, calling site and count. A hit across the
extraction boundary is a blocker unless its exact table pair is frozen. Findings with only frozen hits
are costs. SQL sidecars leave the class and call totals unchanged.

For malformed or incomplete SQL evidence, TL0083 and TL0084 name the affected manifest or sidecar under
`calls/runs/<id>/`. TL0084 can also name the SQL directory. The text stays the same when you move the recording root.
