# Extraction report

The `topolith:report` Maven goal analyzes a host's runtime class path without starting Spring. It models the selected
module as moved to another process while the host's other modules retain their placement. The goal is unbound: run it
explicitly in a compiled host project. The report and its tooling API are `@Incubating`.

Set `topolith.module` to the id of a module whose implementation is on the host runtime class path. Set
`topolith.report.fail-on` to `none` (the default) to produce a report even when blockers exist, or `blocker` to fail
when at least one blocker exists. An unknown or absent module fails with `TL0081`; blockers under `blocker` fail with
`TL0082` after the files are written.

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
and kinds it does not know. The report names no local paths, so it does not depend on where the host was built.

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
