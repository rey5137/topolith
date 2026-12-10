# RFC 0006 — Legacy adoption in 0.3.0

- **Status:** accepted (2026-12-08, owner)
- **Affects:** R-ROAD-01 (0.3.0 scope), R-MODE-02, R-MODE-04, R-ARCH-03, R-REP-02, R-REP-03, R-BUILD-01; RFC 0001
  §4.3, §8, §10 (the "0.5" row, renumbered 0.3 by D-210); INV-2, INV-4, P-4 (applied, not changed)
- **Decisions:** the release scope as D-255, C-1 to C-3 as D-256 and D-257, A-1 to A-4 as D-258 and D-259, O-1 to O-4
  as D-260 to D-263 and P-1 as D-264 (`docs/spec/reference/92-decisions-questions.md`)
- **Discussion:** none (owner decision)

## Summary

This RFC plans release 0.3.0: RFC 0001 §10's legacy-adoption row, for requirement R2 (legacy microservices, one per
repo, adopt Topolith and migrate over time).

- **Module configuration files (C-1 to C-3).** A module ships its defaults in `config/modules/<id>.yml`. Topolith
  loads the file only while the module is `internal` or `loopback`, below every host source, and fails startup when
  it sets a key outside the module's own prefix or when a module JAR carries a root `application.*`.
- **Adoption goal (A-1 to A-4).** `mvn topolith:adopt -Dtopolith.module=<id>`, run in a legacy service's own repo,
  checks the seven checklist steps (RFC 0001 §4.3) and writes a report with one section per step: done, to do (with
  each finding and its fix), or not applicable. With `-Dtopolith.adopt.apply=true` it makes the two mechanical
  changes itself: the descriptor and the migration move, plus the SQL that keeps an existing database's history.
- **Data-ownership checks (O-1 to O-4).** Each module owns the tables its entities map and its `db/modules/<id>`
  migrations create. In tests, a statement listener on the `DataSource` fails a statement that one module runs
  against another module's table, with a frozen baseline (D-4). The recorder writes the same hits, so
  `topolith:report` lists shared tables from real SQL, not only from mappings.
- **Pilot (P-1).** A legacy-shaped service under `samples/` is adopted with the goal, then runs both standalone and
  bundled in the monolith, passing the same tests.

## Motivation

- **The checklist is manual and unchecked.** The legacy-adoption guide lists seven steps. Each step's "how to check"
  is a startup failure that appears only once the service is bundled into a host, one `TLnnnn` at a time. A team
  can't see how far a service is from bundling without trying, and the checklist says nothing about two costs that
  surprise adopters: every URL gains the `/<id>` prefix (step 6), and moving `db/migration` to `db/modules/<id>`
  (step 5) gives the module a new tracking table, so an existing database would run every migration again.
- **Step 3 has no supported target.** It tells a module to move its defaults "into `config/<id>.yml` imported by the
  module", but nothing imports that file: `@PropertySource` doesn't read YAML, and a `spring.config.import` in the
  module would be loaded whatever the module's mode (INV-2). Meanwhile a root `application.yml` in a module JAR still
  shadows the host's or another module's copy silently, which INV-4 forbids.
- **Data ownership is promised and not built.** RFC 0001 lists it among "the five features that set Topolith apart";
  D-4 makes it `fail` with a frozen baseline. Today only the mapping side exists: TL0021 for an entity two modules
  manage, and the report's `SHARED_TABLE` from `@Table` names and migrations. A `JdbcTemplate` query, a native query
  or a derived query joining another module's table passes every check and breaks at the first split. RFC 0005
  deferred the runtime side to 0.3 explicitly.

## Design

### Part C — Module configuration files

**C-1, the file.** A module's defaults live in `config/modules/<id>.yml` (or `.properties`), at the class-path root
that holds its descriptor, with profile variants `config/modules/<id>-<profile>.yml`. The path mirrors
`db/modules/<id>`. Boot itself never reads it: Boot's default locations load only `config/application*`.

**C-2, loading.** The topology's environment post-processor (R-TOPO-04) already knows every module's mode. For each
`internal` or `loopback` module it adds the module's file as a property source:

- below every Boot config-data source and the generated topology, above `SpringApplication` default properties, so
  a host's `application.yml` or an environment variable always overrides a module default;
- in the host's module order (requires first, then id), so the order is stable; two modules can't collide (C-3);
- named `topolith module config '<id>' [<resource>]`, so the actuator's origin lookup names the file;
- never for a `none` or `external` module (INV-2); AOT records the set at build time (INV-9, R-AOT).

**C-3, checks (startup failures):**

- the file sets a key outside `<id>.` (for example `spring.datasource.url` or `server.port`): the key would change the
  whole host, so it belongs in the runner's or host's config. Names the file, the key and where to move it.
- a module's descriptor root holds a root `application.*` or `config/application*` resource: in a bundle one copy
  shadows the others. Names the resource and the target file. Checked for every module with a descriptor, whatever
  its mode, since the shadowing happens in Boot's own loading.

### Part A — The `adopt` goal

**A-1, goal and input.** `topolith:adopt` runs in the legacy service's own build (one Boot application, or a reactor
already partly split). `-Dtopolith.module=<id>` names the module to be; `-Dtopolith.adopt.api=<package>` names its
contract package when the goal can't infer it (a single `api` subpackage of the application's package). The goal reads
the compiled classes, resources and the effective POM of the reactor; it needs no database and starts no context.

**A-2, checks.** One section per checklist step, each `DONE`, `TODO` (with findings) or `NOT_APPLICABLE`:

| Step | Finding when |
|---|---|
| 1 Library and runner | The reactor has no `<id>-module` library (no Boot repackage) beside a `<id>-service` runner; the finding gives the target layout and which classes go where (contracts to `<id>-api`, the `main` class to `<id>-service`) |
| 2 Descriptor | No `@TopolithModule` in the root package, or the processor lacks `-Atopolith.apiVersion` |
| 3 Configuration | A root `application.*` in the library; lists each key with its target: `<id>.*` keys to `config/modules/<id>.yml`, the rest to the runner's `config/<id>-service/` |
| 4 Persistence | A `@Bean` returning a `DataSource`, `EntityManagerFactory`, transaction manager, Flyway or Liquibase bean without `defaultCandidate = false`, or an entity or repository outside the module's packages (what TL0019, TL0021 and TL0024 would report once bundled) |
| 5 Migrations | Scripts under `db/migration` (or a Liquibase changelog at the default path); the finding names the history the existing database needs (A-3) |
| 6 Path prefix | Every handler mapping, with its path today and after adoption (`/<id>` + relative path); a class-level mapping already starting with `/<id>` (it would become `/<id>/<id>`); a mapping on a controller that implements no contract |
| 7 Boot version | The Boot major differs from `topolith-bom`'s, or a managed dependency resolves to a version the BOM overrides; lists each |

Output: `target/topolith/adopt/<id>.json` and `.md`, with the report's conventions (key order, an input table,
`@Incubating` JSON shape). `-Dtopolith.adopt.fail-on=todo` fails the build while any step is `TODO`, so CI can hold a
service at "adopted".

**A-3, apply.** `-Dtopolith.adopt.apply=true` makes only the changes that need no judgment, and refuses (naming the
file) when a target already exists:

- step 2: writes `package-info.java` with `@TopolithModule(id, api)` in the root package;
- step 5: moves the scripts from `db/migration` to `db/modules/<id>` and writes
  `target/topolith/adopt/<id>-history.sql`, which copies the existing Flyway history into the module's tracking table
  (Liquibase: its changelog table, with the new file paths). The report says to run it once per existing database
  before the first deploy that carries the move.

The goal never edits POMs, moves classes or rewrites configuration: those steps carry decisions (which classes are
contracts, which keys belong to the runner) and the report lists them instead.

**A-4, scope.** The goal reads one service. It doesn't check the host it will join: the host's own startup and
`topolith:generate` already do.

### Part O — Data-ownership checks

**O-1, ownership.** A module claims the tables its managed entities map (R-REP-02) and the tables its
`db/modules/<id>` migrations create. A table's identity is the `DataSource` bean name and resolved `schema.table`.
Use the connection's default schema when absent and its `DatabaseMetaData` case folding for unquoted names.
Quoted names stay literal. Include a catalog only when SQL or the mapping names it explicitly (D-288). Two
modules claiming the same identity on one bean fail TL0102 naming both claims and sources, including claims from
idempotent DDL. Claims and hits on separate beans are independent. A module claim takes precedence over host DDL
for that identity. The host owns tables no module claims (D-283).

**O-2, the check (tests only).** `topolith-spring-test` wraps each `DataSource` bean in a statement listener while a
test context runs with `topolith.test.data-ownership` (`fail` by default, `warn`, `off`). For each statement it:

1. finds the tables (a SQL parser; `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `MERGE` and `WITH` blocks);
2. finds the module running it (D-282, D-284). Use the current `topolith.module.call` observation (M13), then the
   matched Topolith-exposed contract provider on a test-served route, then the current Spring transaction's opener
   from the class named by the `@Transactional` transaction, then the innermost module frame. With no match,
   treat the statement as the host's, skip the ownership check, and count and name it as unattributed in the summary;
3. fails when the module touches a table another module owns, unless the pair is in the baseline. The failure names
   the module, the table, its owner, the SQL and the calling frame.

A statement the parser can't read is counted, and named in the test summary; under `fail` it fails only with
`topolith.test.data-ownership.unparsed=fail` (D-261). Production contexts never get the wrapper: no
runtime cost, no new runtime dependency. After context and servlet path stripping, a host handler under a
module's prefix still supplies no route attribution. In external mode the remote provider's statements are
checked only in its own test context.

**O-3, baseline.** The R-ARCH-03 baseline adds a `table <module> -> <schema>.<table>` line for one `DataSource`,
or `table <module> -> <bean>:<schema>.<table>` for several. The writer always uses the resolved name, keeping
any explicit catalog before the schema. Only a `warn` run with `topolith.test.data-ownership.freeze=true` adds
pairs. The first freeze adds `table-frozen` to the module's baseline. The parser and both writers accept that
marker, and another freeze on a baseline with the marker fails TL0030. Normal runs retain frozen pairs and
report unseen pairs as stale. Remove stale pairs by hand or with `topolith.test.data-ownership.prune=true`
under `warn`. Pruning the last pair keeps the marker, so a removed pair can't come back (P-4, D-285, D-287).
The class-reference and table writers preserve one another's lines and retain a marker-only baseline.

**O-4, report evidence.** In a recording build (R-REP-03) the listener also writes each cross-owner hit to the run's
SQL hit sidecars listed in the finalized manifest. Each hit carries the bean name and the resolved table name,
including the default schema when the SQL omits it. `topolith:report` adds a `SHARED_TABLE` finding with
`source: recorded`, the SQL's calling site and the count, beside the static ones. It matches hits to frozen
pairs by the baseline text for the recorded context's line form. A finding with any unfrozen hit is a `BLOCKER`.
A finding with only frozen hits is a `COST` (D-286 through D-288). The recording format change is additive.

### Part P — Pilot

**P-1.** `samples/legacy/inventory-service` is a separate Boot application shaped like a typical legacy service: a root
`application.yml`, scripts in `db/migration`, controllers at `/items`, its own `DataSource` bean. CI runs
`topolith:adopt` on it and checks the report against a committed expected file. An adopted copy beside it
(`samples/legacy/inventory`, split into `-api`, `-module` and `-service`) runs standalone and in the monolith; the
same contract tests pass in both, and its history SQL brings a database built by the legacy copy up to date without
running a migration twice.

The owner may also pilot on a real legacy repo outside this project; nothing from it enters a tracked file.

### Layering (INV-7)

The goal's analysis lives in `topolith-tooling` (build time); the Mojo in `topolith-maven-plugin`. C-1 to C-3 are in
`topolith-spring-boot`. The statement listener and the SQL parser are in `topolith-spring-test`, test scope only; the
parser is a new test-time dependency there, and never on a runtime module's class path.

### Milestones (release 0.3.0)

- **M16, module configuration files:** C-1 to C-3. Model line `opus` / `high` with an architect review (activation,
  INV-2, INV-4, AOT). Smallest, and A-2's step 3 targets its file.
- **M17, adoption goal:** A-1 to A-4.
- **M18, data-ownership checks:** O-1 to O-4. Model line `opus` / `high` (attribution in every mode, parity of the
  check in internal and loopback).
- **M19, pilot and release:** P-1, the docs (the legacy-adoption guide rewritten around the goal, a data-ownership
  page, the roadmap) and the 0.3.0 release.

### New ids (numbered at acceptance)

- **Rules:** R-CONF-01 (module configuration files) in `api/11-modes-activation.md`; R-ADOPT-01 to R-ADOPT-03 (goal,
  checks, apply) in a new `api/19-adopt.md`; R-ARCH-08 (data ownership) and an R-ARCH-03 amendment in
  `test/20-boundaries.md`; amendments to R-REP-03 and R-TEST-07 (recorded tables), R-BUILD-01 and R-ROAD-01.
- **TL codes** (TL0093 onward): module config key outside its prefix; root `application.*` in a module JAR; adopt on
  an absent or ambiguous module or contract package; adopt `apply` target exists; adopt step `TODO` under
  `fail-on=todo`; cross-owner statement; unparsed statement under `unparsed=fail`; conflicting module table claims
  on one `DataSource` (TL0102); and TL0030 extended to a malformed `table` line or a repeated table freeze
  (D-262, D-287).
- **ACs:** module file loaded for `internal` and `loopback`, absent for `none` and `external` (INV-2); host value wins;
  each C-3 failure; one adopt fixture per step in each state; apply idempotence and refusal; the history SQL against a
  database built by the old layout; a cross-owner `JdbcTemplate` query, native query and flush at commit; a one-time
  baseline freeze and shrink-only pruning; per-bean claims, hits and recorded `SHARED_TABLE` findings; the pilot's
  standalone and bundled runs.

## Compatibility

- **C-3's root-config failure** breaks a released host whose module JAR carries a root `application.*`. That host
  already has a silent shadowing bug (INV-4), and the guide has told modules to drop the file since 0.1.0. The message
  names the file and its target.
- **O-2's `fail` default** breaks a test suite that crosses table ownership today. The fix-it names the baseline
  command, as for the class baseline (D-4).
- `topolith:adopt`, its JSON and the `table` baseline line are new and `@Incubating`. The recording format change is
  additive; report version 1 readers ignore the new `source`.
- The guide's `config/<id>.yml` becomes `config/modules/<id>.yml`. A host that still imports `config/<id>.yml`
  can keep importing it. R-CONF-01's TL0093 key-prefix check starts once the file moves to `config/modules/`.
  TL0094 already applies to an old path in the module's descriptor root that matches its filename rule, such as
  `config/application-tools.yml`.

## Alternatives

- **An OpenRewrite recipe instead of a goal.** It could do the whole refactor, POMs and class moves included, but steps
  1, 3 and 6 carry decisions a recipe would make silently, and recipes are a second build tool to learn. The goal's
  report could feed a recipe later.
- **Apply everything.** Moving classes between artifacts and splitting configuration need choices only the team can
  make; a wrong guess compiles and changes behaviour.
- **Hibernate `StatementInspector` only (RFC 0001 §8).** It misses `JdbcTemplate`, Spring Data JDBC and jOOQ; a
  `DataSource` listener sees all of them.
- **The ownership check at runtime in production.** Real coverage, but a parser on every statement and a new runtime
  dependency, and a failure in production is the wrong place to learn it.
- **Regex table extraction.** No dependency, but misses joins, subqueries and CTEs, and a check that misses silently
  is worse than none (INV-4).
- **Module config through `spring.config.import` in the module.** Loaded whatever the mode, so a `none` module still
  contributes properties (INV-2).
- **Do nothing.** Adoption stays a manual checklist that fails one startup error at a time, and data ownership stays a
  promise.

## Unresolved questions

Owner decisions, all accepted as recommended on 2026-12-08 (D-255 to D-264):

1. **Scope order.** Recommended: M16 config, M17 goal, M18 data ownership, M19 pilot and release. Alternative: data
   ownership first, since it also serves mono-repo adopters (R1), not only legacy ones.
2. **C-3 key scope.** Recommended: only `<id>.*`. Alternative: also allow `topolith.modules.<id>.*` keys that aren't
   topology (timeouts, retry), so a module ships its own client defaults.
3. **C-3 root `application.*`: failure or warning in 0.3.0?** Recommended: failure (INV-4).
4. **Apply scope.** Recommended: steps 2 and 5 only (A-3). Alternative: report only, no apply.
5. **Unparsed SQL under `fail`.** Recommended: counted and named, failing only with `unparsed=fail`, because vendor
   SQL the parser can't read would otherwise block adoption of the whole check.
6. **The baseline's `table` line: in the same file or a separate `<id>-tables.txt`?** Recommended: the same file,
   one format and one TL0030 for malformed lines.
7. **Gradle.** Out of scope here, as in 0.2.0: the goal is Maven-only; the analysis in `topolith-tooling` stays
   build-tool neutral.

Spikes, each run at the start of the milestone that needs it, before its first slice:

1. **M16:** a property source the topology post-processor adds after config-data loading is ordered below
   `application.yml`, is visible to AOT and to the actuator's origin lookup, and Boot's profile handling finds
   `<id>-<profile>.yml` when the post-processor asks for it.
2. **M18:** the SQL parser (JSqlParser is the candidate) reads every statement Hibernate 7 and Spring Data JDBC emit for
   the samples on H2 and PostgreSQL; the `topolith.module.call` observation is current on the thread that flushes at
   commit, in internal and loopback mode.
3. **M17:** copying Flyway's history into the module's tracking table lets Flyway validate and skip every moved script
   on a database built by the old layout (checksums unchanged, locations changed).

**M16, spike 1.** Four throwaway tests ran against Spring Boot 4.2.0 with a real `SpringApplication` and an
`EnvironmentPostProcessor` registered in the fixture's `META-INF/spring.factories`. The processor loaded the
class-path `config/modules/sample*.yml` resources with `YamlPropertySourceLoader` after ConfigData and after the
existing topology processor in the fixture.

Claim 1 passed. The fixture inserted each module source with `addBefore(DefaultPropertiesPropertySource.NAME, …)`.
After `SpringApplication` finished preparing the environment, `application.yml`, `application-a.yml`,
`application-b.yml`, the system environment and system properties sources, and `topolithGeneratedTopology` all
preceded the module sources. The host values, an environment-style `SAMPLE_ENV` value supplied through
`SystemEnvironmentPropertySource`, and a JVM system property won the module keys they also set. The module value
won over the corresponding `SpringApplication.setDefaultProperties` value, and `defaultProperties` was still last.

Claim 2 passed. `OriginLookup.getOrigin` returned a `TextResourceOrigin` for `sample.origin` naming the class-path
`config/modules/sample.yml` at line 2. `PropertySourceOrigin.get` returned a wrapper identifying the same source
and carrying that same text origin, so Boot's actuator origin lookup can name the file and line.

Claim 3 passed. Boot's `SpringApplicationAotProcessor` drove `ApplicationContextAotGenerator`. A
`BeanFactoryInitializationAotProcessor` saw the base and both profile sources by name and read the winning profile
value during AOT generation. The sources are available to record under R-AOT-01 and INV-9.

Claim 4 passed. After ConfigData read `spring.profiles.active: a,b` from the host's `application.yml`, the fixture
processor got `a,b` in that order from `environment.getActiveProfiles()`. Both variants contributed values and the
shared key resolved in `sample-b.yml`, ahead of `sample-a.yml` and the base file, matching Boot's own profile
ordering. The raw YAML loader also returned a document with `spring.config.activate.on-profile: absent`, including
its values, even though that profile was inactive. D-257 requires rejecting that key under TL0093 because it is
outside `sample.`. Module profile selection comes from the filename variants.

The targeted run reported four tests, zero failures, zero errors and zero skips. The throwaway test was removed.

**M18, spike 2.** Two throwaway test classes ran with Spring Boot 4.2.0, Hibernate ORM 7.4.15.Final, Spring Data JDBC
4.2.0, Micrometer 1.18.0 and JSqlParser 5.4. The SQL fixture used the samples' `user_order`, `payment_charge` and
`user_payment_receipt` migrations on H2 2.5.252 and PostgreSQL 16.16 (the local `postgres:16` image, Testcontainers
2.0.5 and PostgreSQL JDBC 42.7.14).

Claim 1 passed. A JDBC listener captured executed statements, counting each entry of a JDBC batch. The fixture ran
inserts, selects by id, find-by queries, updates, deletes, batches and paging, including Hibernate inserts and dirty
updates deferred to commit. It also ran the samples' five `JdbcTemplate` statements, including the order/receipt
join. Extra `JdbcTemplate` cases ran a CTE and `MERGE` against a schema-qualified table with quoted identifiers on
both databases, and `INSERT … ON CONFLICT DO UPDATE` on PostgreSQL. The parser's table sets matched the expected
physical tables in each case, including both tables of the `MERGE` and excluding the CTE name. Counts are parsed /
unparsed statements.

| Database | Hibernate | Spring Data JDBC | Sample JDBC | Extra JDBC |
|---|---|---|---|---|
| H2 2.5.252 | 28 / 0 | 23 / 0 | 5 / 0 | 2 / 0 |
| PostgreSQL 16.16 | 28 / 0 | 23 / 0 | 5 / 0 | 3 / 0 |

Claim 2 failed in loopback. The `shop` module called the `wallet` contract in a running servlet host. A
`@Transactional` wallet provider persisted an entity with an assigned id, returned before the insert executed, and
committed it. The same H2 fixture checked `ObservationRegistry.getCurrentObservation()` on the thread executing the
insert and verified the committed row.

- **Internal.** The insert ran on the calling thread with `topolith.module.call` current, naming `wallet`, the
  transaction-opening module. The call's caller was `shop`.
- **Loopback.** The insert ran on the HTTP server thread with `http.server.requests` current. The caller-side
  `topolith.module.call` named `wallet` with caller `shop`. The server thread had no current `ModuleCallContext`
  during the commit.

The SQL run reported two passing tests. The observation run reported one pass and one failure, with the loopback
assertion expecting `topolith.module.call` and receiving `http.server.requests`. The throwaway fixtures and
dependencies were removed. The observation result initially stopped M18.1 before the spec and diagnostic-code changes.

The failed loopback half reopened D-260's attribution order. On 2026-12-10 the owner chose the test-served contract
route as the fallback before module frames (D-282), so the server thread can name the provider at commit.

**M17, spike 3.** One throwaway test ran against the Flyway version the reactor manages, on H2 2.5 with scripts on a
temporary class-path root. The old layout was `classpath:db/migration` with `V1__init.sql`, `V2__email.sql` and
`R__names.sql`, migrated into the default `flyway_schema_history` (three migrations applied; Flyway also wrote its
`<< Flyway Schema Creation >>` row, so the table held four rows). The new layout held the same three files, byte for
byte, under `db/modules/acct`. The test configured Flyway as the module runner does
(`FlywayModulesAutoConfiguration`): `locations=classpath:db/modules/acct`, `table=flyway_schema_history_acct`,
`baselineOnMigrate=true`, `baselineVersion=0`.

Claim 1 passed. After the history was copied, `validate()` succeeded on the three moved scripts: checksums unchanged,
locations changed.

Claim 2 passed. `migrate()` with the runner's configuration applied zero migrations and added no baseline row
(`baselineOnMigrate` does nothing when the table already has rows).

Claim 3 passed. A `V3__audit.sql` added afterwards applied alone, and the new table held the four copied rows plus V3.

The history copy worked in two shapes, both tried. (a) `CREATE TABLE "flyway_schema_history_<id>" AS SELECT * FROM
"flyway_schema_history"` copies columns, types and rows but not the primary key or the `success` index; Flyway did not
mind. (b) Let Flyway create the table with its own DDL, by running `baseline()` against the module configuration, then
`DELETE FROM` it and `INSERT INTO "flyway_schema_history_<id>" SELECT * FROM "flyway_schema_history"`.
Names are quoted lowercase, as Flyway creates them; an unquoted name would fold to upper case on H2.

Liquibase is not part of this spike. Its history (rewriting `DATABASECHANGELOG.FILENAME` to the moved changelog's path)
is covered by M17.3's test against a database built by the old layout.

The targeted run reported one test (looping both shapes), zero failures, zero errors and zero skips. The throwaway
test was removed.

A spike that fails reopens its decision before the milestone is planned.
