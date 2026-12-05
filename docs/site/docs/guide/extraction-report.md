# Extraction report

The `topolith:report` Maven goal analyzes a host's runtime class path without starting Spring. It models the selected
module as moved to another process while the host's other modules retain their placement. The goal is unbound: run it
explicitly in a compiled host project. The report and its tooling API are `@Incubating`.

Set `topolith.module` to the id of a module whose implementation is on the host runtime class path. Set
`topolith.report.fail-on` to `none` (the default) to produce a report even when blockers exist, or `blocker` to fail
when at least one blocker exists. An unknown or absent module fails with `TL0081`; blockers under `blocker` fail with
`TL0082` after the files are written.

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

Set `topolith.test.record-calls=true` in the test context to enable the test recorder. It writes UTF-8 JSONL files
to the host's `target/topolith/calls/` directory. Run the tests before the report without cleaning that directory.
Only eligible internal calls are recorded: loopback, external and none modes, disabled observations and code that
did not execute are unmeasured. Missing evidence does not prove that calls have no cost.

The report names the producing test for chatty calls, bounce-back chains and measured call volume. Chatty calls
exceed `topolith.report.chatty-threshold` per root (default 10); set it to a non-negative integer to change the limit.
Bounce-backs show the full chain and its count. Volume is ranked per test, with in-transaction counts. Observations
are attributed to a group of matching static sites, including overloads and lambda origins; no individual site is
claimed to have executed. A row with no visible site is labelled accordingly. These findings are costs or information,
never blockers. A malformed recorded file fails the goal with TL0083 under either fail-on setting.

Recorded inputs are counted as `recorded-files` and `recorded-tests`. The finding kinds are `CHATTY_CALL`,
`BOUNCE_BACK` and `MEASURED_CALL_VOLUME`. Their evidence names the `test`; volume evidence also names the
`call-site` or says `not visible to bytecode` when no static site matches.
