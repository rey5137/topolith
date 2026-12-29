# 19 — Adoption goal

This file specifies the build-time `topolith:adopt` goal: its inputs and output, the seven checklist steps and the
changes `apply` makes. Diagnostics are in `reference/90-catalog.md`; the output conventions of the extraction report
(`17-report.md`, R-REP-01) apply here unchanged. Why the goal exists: RFC 0006 Part A (D-258, D-259).

## Rules

### R-ADOPT-01 — Goal and output

`topolith:adopt` is an unbound Maven goal run in the legacy service's own build: one Boot application, or a reactor
already partly split. It takes four properties:

| Property | Meaning |
| --- | --- |
| `-Dtopolith.module=<id>` | The module the service becomes. Required. |
| `-Dtopolith.adopt.api=<package>` | The contract package. Optional when the application's package has exactly one `api` subpackage. |
| `-Dtopolith.adopt.fail-on` | `none` (default) or `todo`. |
| `-Dtopolith.adopt.apply` | `false` (default) or `true` (R-ADOPT-03). |
| `-Dtopolith.adopt.dialect=<name>` | The history script's SQL dialect (R-ADOPT-02, D-274): `h2`, `postgresql`, `mysql`, `mariadb`, `sqlserver` or `oracle`. Optional; defaults to the one JDBC driver in the effective POM. |

The goal reads the compiled classes, the resources and the reactor's effective POM model. It reads no database,
starts no Spring context and needs no running service. The goal skips `pom` packaging and fails with a compile hint
when the classes directory is missing, as `topolith:report` does. The last selected non-POM project in reactor order
owns the analysis, apply and report writes for that goal invocation. Other selected non-POM projects validate
`topolith.module`, `topolith.adopt.fail-on` and their classes directory, then log a skip naming the owner (D-281).

The `@Incubating` `AdoptionReport.analyze(classPath, effectivePom, moduleId, options)` API lives in build-time
`topolith-tooling` (INV-7, D-214); the Mojo is in `topolith-maven-plugin`. The goal writes
`target/topolith/adopt/<id>.json` and `target/topolith/adopt/<id>.md` under the owning project, both with
`adopt-version: 1`. In the same directory it writes `<id>-history.sql` when it can generate history SQL and either
finds scripts under `db/modules/<id>` or moves scripts there during apply (R-ADOPT-02, D-275, D-280). Output follows
R-REP-01: keys appear in the order below, Markdown carries the same content, no value names an absolute local path,
and `adopt-version` stays 1 for additive changes (new optional keys, new `inputs` counts). Consumers ignore unknown
keys.

When the module or the contract package is absent or ambiguous (no class of the application's root package, or more
than one candidate), the goal fails with TL0097 naming the candidates, and still writes both files with the
diagnostic in `diagnostics` and an empty `steps` list.

| Location | Keys or constants |
| --- | --- |
| Top level | `adopt-version`, `module-id`, `api-package`, `inputs`, `diagnostics`, `steps` |
| `diagnostics[]` | `code` (a `TLnnnn`), `message`; the list is empty when the goal found nothing to fail on |
| `inputs` | `classes`, `resources`, `migrations`, `unreadable` (string array, sorted) |
| `steps[]` | `step` (1 to 7), `name`, `status`, `findings` |
| `status` | `DONE`, `TODO`, `NOT_APPLICABLE` |
| `findings[]` | `kind`, `evidence` (object of strings, keys in the order of R-ADOPT-02), `message`, `fix` |

`-Dtopolith.adopt.fail-on=todo` fails the goal with TL0099 while any step is `TODO`, after writing both files (the TL0099 diagnostic is in `diagnostics`), so CI
can hold a service at "adopted" (R-ADOPT-02). It never fails on `NOT_APPLICABLE`.

- AC-ADOPT-01 (M17.2): The incubating analysis API reads classes, resources and an effective POM model without
  starting Spring or opening a database connection. A single non-POM project constructed without an output path
  can resolve its configured Boot main class from its sole classpath directory.
- AC-ADOPT-02 (M17.2): Markdown and JSON writers produce equivalent content, each with `adopt-version: 1`, keys in
  the specified order and findings in analysis order; no value names an absolute local path.
  Declaring the same project output as a directory or a JAR gives identical reports for identical contents.
- AC-ADOPT-03 (M17.3): The unbound goal with `-Dtopolith.module` writes both files under `target/topolith/adopt/`
  of the reactor owner. Other selected non-POM projects log a skip naming the owner and write no files. With
  `apply=false` the tree outside `target/` is unchanged. AC-ADOPT-20 covers history output.
- AC-ADOPT-04 (M17.3): An absent module, an application package with no or two `api` subpackages and no
  `-Dtopolith.adopt.api`, and an `-Dtopolith.adopt.api` package that holds no class each fail with TL0097 naming the
  candidates or the package; both files carry the diagnostic (`diagnostics` holds its `code` and `message`).
  Boot root discovery uses the selected project outputs. A second Boot application in a runtime dependency JAR
  leaves the reactor application's root unambiguous.
- AC-ADOPT-05 (M17.3): `fail-on=none` succeeds with `TODO` steps; `fail-on=todo` fails with TL0099 naming each `TODO`
  step if and only if one exists, after both files are written.

### R-ADOPT-02 — Checks

One section per step, in this order, each `DONE`, `TODO` (with findings) or `NOT_APPLICABLE`. A step with no finding
is `DONE`; a step that has nothing to inspect is `NOT_APPLICABLE`, as the table's third column says.

| Step | `TODO` when | `NOT_APPLICABLE` when | Evidence keys, in order |
| --- | --- | --- | --- |
| 1 Library and runner | The reactor has no `<id>-module` library (a module without Boot repackage) beside a `<id>-service` runner. The finding gives the target layout and which classes go where: contracts to `<id>-api`, the `main` class to `<id>-service`. | The reactor has no Boot repackage anywhere (nothing to split) | `module` (the library artifact), `runner`, `api`, `class` |
| 2 Descriptor | No `@TopolithModule` in the root package, or the annotation processor lacks `-Atopolith.apiVersion`. | never | `package`, `processor-option` |
| 3 Configuration | A root `application.*` or `config/application*` file in the library. Each key is listed with its target: `<id>.*` keys to `config/modules/<id>.yml`, the rest to the runner's `config/<id>-service/`. The step also names the files of a configured `spring.config.name` (Q-36), read from the effective POM's `maven-resources` and the root `application` files' `spring.config.name` key; it does not read the runner's environment. | the library has no `application.*` or `config/application*` file | `file`, `key`, `target` |
| 4 Persistence | A `@Bean` returning a `DataSource`, `EntityManagerFactory`, transaction manager, Flyway or Liquibase without `defaultCandidate = false`; or an entity or repository outside the module's packages (what TL0019, TL0021 and TL0024 report once bundled). | the library has no `@Bean` of those types, no entity and no repository | `bean`, `type`, `class` |
| 5 Migrations | Scripts exist under the Flyway location, or a Liquibase changelog at its change-log path. The location is `db/migration` unless the application's own `application.*` files set `spring.flyway.locations`; the history table is `flyway_schema_history` unless they set `spring.flyway.table`; the changelog is `db/changelog/db.changelog-master.*` unless they set `spring.liquibase.change-log`, and the Liquibase table names are `databasechangelog` and `databasechangeloglock` unless they set `spring.liquibase.database-change-log-table` and `spring.liquibase.database-change-log-lock-table`. The finding names the scripts under each configured location and the history the existing database needs. Also `TODO` when the history dialect is not determined (D-274), with a finding naming `-Dtopolith.adopt.dialect`. `DONE` when the scripts sit under `db/modules/<id>`. | there are no scripts or changelog at the default or configured location and none under `db/modules/<id>` | `tool` (`flyway` or `liquibase`), `path`, `history-table` |
| 6 Path prefix | Every handler mapping, with its path today and after adoption (`/<id>` plus the relative path); a class-level mapping that already starts with `/<id>` (it would become `/<id>/<id>`); a mapping on a controller that implements no contract. | the application has no handler mapping | `class`, `member`, `path`, `adopted-path` |
| 7 Boot version | The Spring Boot major differs from `topolith-bom`'s, or a managed dependency resolves to a version the BOM overrides. Each is listed. | the reactor has no Boot parent and imports no Boot BOM | `boot`, `bom-boot`, `artifact`, `resolved`, `managed` |

**Step 4 bean names.** When a persistence bean finding names `dataSource`, `entityManagerFactory`,
`transactionManager`, `flyway`, `liquibase`, `jdbcTemplate`, `namedParameterJdbcTemplate` or `jdbcClient`,
the fix advises setting `defaultCandidate = false`, renaming the bean to the module id followed by the capitalised
name, and injecting it by that qualifier (D-296). The evidence retains the current bean name.

**Step 5 location placeholders.** A value of `spring.flyway.locations` or `spring.liquibase.change-log` containing
a placeholder is unresolved as a whole, even with a placeholder default or a comma-separated literal location.
Step 5 is `TODO` even when there are no scripts. A `migration-location` finding names the tool, property and
configured value. Apply skips step 5 and can still write the descriptor. `fail-on=todo` names step 5 in TL0099
(D-280).

**Step 5 history SQL.** The history the existing database needs is the one RFC 0006's spike 3 proved. When the
module has scripts under `db/modules/<id>` and the goal can generate history SQL, it writes
`target/topolith/adopt/<id>-history.sql`. When it writes the reports without a history script to publish, it deletes
any previous copy. Both rules include runs that report TL0097 (D-275, D-280).
If Flyway scripts are already under `db/modules/<id>` and apply skips the Liquibase move, the script contains
only Flyway history SQL (D-280).
The dialect comes from the one JDBC driver in the effective POM (H2, PostgreSQL, MySQL or MariaDB, SQL Server, Oracle) or
from `-Dtopolith.adopt.dialect`; with no driver, an unknown one or several, step 5 is `TODO` and names the override
(D-274). For Flyway the script creates the module's table, `flyway_schema_history_<id>` (hyphens in the id become
underscores, D-27), with Flyway's own column shape for the dialect, written in the dialect's identifier form, then runs
`INSERT INTO <module table> SELECT * FROM <old table>`. The old table is the configured `spring.flyway.table`. Flyway
then validates the moved scripts (same bytes, new location) and applies none of them. For Liquibase the script creates
`databasechangelog_<id>` and `databasechangeloglock_<id>` the same way, copies the configured old tables into them, and
rewrites `FILENAME` in the copy from `classpath:db/changelog/<file>` and from the bare `db/changelog/<file>` form that
Liquibase 4.x stores to the path of the moved changelog. The script assumes the module's table does not exist: a rerun
fails on it, and the report says so. The tables holding the module's data are not touched; only history is copied. The
report says to run the script once per existing database before the first deploy that carries the move.

The script qualifies the old and module history tables with the configured runner schema. For Flyway,
`spring.flyway.default-schema` takes precedence over the first `spring.flyway.schemas` entry. For Liquibase,
`spring.liquibase.liquibase-schema` takes precedence over `spring.liquibase.default-schema` and qualifies both
the changelog and lock tables, including the `FILENAME` update. For Flyway, the effective schema is resolved for
the base configuration alone and for the base configuration with each profile file applied. History SQL uses
the shared schema when they agree. A profile that changes the effective schema makes it ambiguous. An ambiguous
effective schema leaves step 5 `TODO` with a `migration-history-schema` finding identifying the property. An
unresolved location or ambiguous schema prevents history SQL generation (D-280).

- AC-ADOPT-06 (M17.2): Step 1 reports `TODO` with the target layout for a single-artifact Boot application and
  `DONE` for a reactor with `<id>-module` and `<id>-service`; it is `NOT_APPLICABLE` when the reactor has no Boot
  repackage anywhere.
- AC-ADOPT-07 (M17.2): Step 2 reports `TODO` without `@TopolithModule` in the root package or without
  `-Atopolith.apiVersion`, and `DONE` with both; it is `NOT_APPLICABLE` never.
- AC-ADOPT-08 (M17.2): Step 3 lists each key of a root `application.*` with its target, includes a file named by a
  configured `spring.config.name` (Q-36), is `DONE` once the keys sit under `config/modules/<id>.yml`, and is
  `NOT_APPLICABLE` when the library has no application configuration.
- AC-ADOPT-09 (M17.2): Step 4 reports each unmarked persistence bean and each entity or repository outside the
  module's packages as `TODO`, is `DONE` when every bean has `defaultCandidate = false` and every entity is inside,
  and `NOT_APPLICABLE` when the library has no persistence type.
- AC-ADOPT-25 (M19.1): A step 4 persistence bean finding preserves the current bean name in its evidence. When the
  name matches a Boot auto-configuration name listed above, the fix advises renaming the bean to the module id
  followed by the capitalised name and using that qualifier. Other names receive no rename advice.
- AC-ADOPT-10 (M17.2): Step 5 names the Flyway or Liquibase history for scripts at the default path, is `DONE` once
  they sit under `db/modules/<id>`, and is `NOT_APPLICABLE` with no migrations and no unresolved locations.
  Flyway history findings include negative versions (`V-1__init.sql`) and scripts without a description
  (`V0__.sql`, `V1__.sql`, `V1.sql`, `U1__.sql`, `R__.sql`, `R.sql`).
  An unresolved location leaves step 5 `TODO` and is named in a finding (D-280).
- AC-ADOPT-18 (M17.2): Step 5 reads `spring.flyway.locations`, `spring.flyway.table`, `spring.liquibase.change-log` and
  the Liquibase table-name properties from the application's own `application.*` files; scripts under a custom location
  and a custom history table are named in the finding. It qualifies history tables with the configured schema
  in PostgreSQL and H2 SQL. An ambiguous schema leaves step 5 `TODO` with a finding and no history SQL (D-280).
- AC-ADOPT-19 (M17.2): The dialect is detected from the one JDBC driver in the effective POM and overridden by
  `-Dtopolith.adopt.dialect`; no driver, an unknown driver or several leave step 5 `TODO` with a finding naming the
  override.
- AC-ADOPT-11 (M17.2): Step 6 lists every handler mapping with its path today and after adoption, flags a class-level
  `/<id>` prefix and a mapping on a controller that implements no contract, is `DONE` when none, and
  `NOT_APPLICABLE` when the application has no handler.
  A path supplied through two composed annotation aliases appears in both paths. When two attributes alias the
  same path through an intermediate annotation, an explicit path takes precedence over their shared default.
  A cyclic alias falls back to the underlying mapping.
- AC-ADOPT-12 (M17.2): Step 7 lists each Boot major mismatch and each BOM-overridden managed dependency, and is `DONE`
  when none; it is `NOT_APPLICABLE` when the reactor does not use a Boot parent or BOM.

### R-ADOPT-03 — Apply

`-Dtopolith.adopt.apply=true` makes only the changes that need no judgment, and only for steps that are `TODO` (D-276):

- **Step 2:** writes `package-info.java` with `@TopolithModule(id = "<id>", api = ...)` in the root package, when the
  descriptor finding is `TODO`.
- **Step 5:** moves scripts from each configured Flyway location or the configured Liquibase changelog and its
  referenced migration files to `db/modules/<id>`, when the migration finding is `TODO`. Relative Liquibase
  `sqlFile` payloads move with their changelog when their references still resolve. Unrelated resources stay in
  place, including when the changelog is at the classpath root (D-279).

When a change needs judgment, `apply` skips that change, leaves its step `TODO` with a finding naming the reason,
and still makes the other steps' changes and writes the reports (D-278).
Step 5 skips the move when a Liquibase `sqlFile` would need a reference edit. A placeholder in a relative
`sqlFile` path causes the same skip and is named in the finding. If a Maven resource output prefix excludes the
destination, apply uses a single alternative resource root that can supply the target classpath path. With zero or
multiple alternatives it skips step 5 and names the destination. When two alternative roots qualify, an existing
target in one of them still leaves step 5 skipped with the finding (D-279).

`apply` checks targets only for the steps it acts on and refuses with TL0098, naming the file, when such a target
already exists (the `package-info.java` or a file under `db/modules/<id>`), making no change. A `DONE` step is skipped,
so a second `apply` is a no-op. The history script is a report output under `target/` (R-ADOPT-02, D-275, D-280).
The goal never edits a POM, moves a class or rewrites configuration, and adds nothing
else to the source tree; those steps carry decisions (which classes are contracts, which keys belong to the runner) and
stay in the report. In particular step 2 stays `TODO` until the processor option `-Atopolith.apiVersion` is set in the
POM, which `apply` does not do. The goal reads one service; it does not check the host that service will join, which
the host's own startup and `topolith:generate` already do (RFC 0006 A-4).

- AC-ADOPT-13 (M17.3): `apply=true` writes `package-info.java` and moves the scripts and leaves every POM, class and
  configuration file byte-identical. After a recompile the report's descriptor finding for the missing annotation and
  the step 5 move finding are gone; only the processor-option finding of step 2 remains when the POM lacks it.
  Moving a classpath-root Liquibase changelog leaves `application.properties` and unrelated static files in place.
  In a partly split reactor with an explicit API package and a runner in a separate package, apply writes the
  descriptor in the root established by the selected library output.
- AC-ADOPT-14 (M17.3): After a clean compile of the applied tree, a second `apply=true` run makes no source changes.
  An existing `package-info.java` with step 2 `TODO`, and an existing file under `db/modules/<id>` with step 5
  `TODO`, each refuse with TL0098 naming that file and leave the tree unchanged. A `DONE` step's targets are never
  checked.
- AC-ADOPT-20 (M17.3): Every run that can generate history SQL writes `target/topolith/adopt/<id>-history.sql` when
  `db/modules/<id>` has scripts, identical for identical inputs, in the detected or overridden dialect, with the
  module table created with Flyway's column shape and filled by `INSERT ... SELECT`; a rerun of the script fails on
  the existing table. A report-writing run with no script to publish deletes the previous copy, including TL0097
  (D-280). With placed Flyway scripts and a skipped Liquibase move, the script contains Flyway history only.
- AC-ADOPT-15 (M17.3): The Flyway history script, applied to a database built by the old layout, makes Flyway
  validate the moved scripts and apply none of them, and a later script applies alone.
- AC-ADOPT-16 (M17.3): The Liquibase history script, applied to a database built by the old layout, makes Liquibase
  with the moved changelog run no changeset again, and a later changeset applies alone; it rewrites both the
  `classpath:db/changelog/...` and the bare `db/changelog/...` `FILENAME` forms.
- AC-ADOPT-17 (M17.3): Each of TL0097, TL0098 and TL0099 has a goal test asserting its exact code and a message that
  names the input, the file or the `TODO` steps.
- AC-ADOPT-21 (M17.3): With `fail-on=none`, apply succeeds and writes both reports when it skips a Liquibase move
  that would require editing an `include`, `includeAll` or `sqlFile`, a move from a prefixed resource root without
  a unique alternative destination root, or a descriptor write when no selected project's compile source roots
  contain the root package. It leaves the skipped step `TODO` with a finding naming the reason, applies the other
  step's change and leaves the rest of the source tree unchanged (D-278, D-279).
  This includes a relative `sqlFile` path with a placeholder and a prefixed source with two destination roots
  when one already holds the target. Both cases write the descriptor and both reports.
  Descriptor apply also skips a selected library whose output has competing roots. A library available only as a
  dependency JAR is skipped even when the selected runner has classes and sources in the same package.
  An unresolved migration location skips the move and leaves descriptor apply eligible, including when
  `fail-on=todo` subsequently reports TL0099 (D-280).

### R-ADOPT-04 — Pilot

The pilot uses the standalone Boot service in `samples/legacy/inventory-service` to check the adoption report in CI.
Its adopted copy runs standalone and in the monolith and upgrades the database built by the legacy service (RFC 0006
P-1, D-264, D-295).

- AC-ADOPT-22 (M19.1): Running `topolith:adopt -Dtopolith.module=inventory` on `samples/legacy/inventory-service`
  with the default fail-on setting writes JSON and Markdown reports equal to the committed expected files after
  any normalization specified by D-295. CI fails if either report is missing or differs.
- AC-ADOPT-23 (M19.2): The adopted `samples/legacy/inventory` passes the same contract tests standalone and in the
  monolith (`InventoryServiceContractTest` and `MonolithInventoryContractTest`).
- AC-ADOPT-24 (M19.2): The adopted inventory's history SQL, applied to a database built by `inventory-service`,
  brings it up to date and Flyway runs no migration twice (`InventoryHistoryUpgradeTest`). CI runs the goal in
  apply mode on a temporary copy of `inventory-service` and fails if the generated SQL is missing or differs
  from the committed script.
