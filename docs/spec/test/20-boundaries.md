# 20 — Architecture and ownership checks

This file specifies descriptor-driven boundary checks, their frozen baseline and startup ownership checks.
It routes work on `TopolithArchitecture.verify()` and non-internal module ownership.

## Rules

### R-ARCH-01 — Contract-only access

`TopolithArchitecture.verify()` derives rules from descriptors: a module accesses another only through its API and
declared `requires` or `optional`, and required dependencies cannot form cycles. Checks fail by default. Implements
INV-4, INV-5, P-4 and D-4; owner resolution and the API shape are D-56.

- AC-ARCH-01 (M3.1): Cross-module access to a non-API type fails, and access to a declared API passes.
- AC-ARCH-02 (M3.1): Access without a declared required or optional dependency fails.
- AC-ARCH-03 (M3.1): A required-dependency cycle fails the architecture check.
- AC-ARCH-04 (M3.1): Access to the API of a declared optional dependency passes.

### R-ARCH-02 — Contract types

Contract signatures cannot expose `Page`, `Stream`, entities, `InputStream` or lazy proxies (the exact name-based list
is D-56). The descriptor's API packages identify the contract types to check. The same rule checks every non-static
field (record components, inherited fields included) of each event type a module or API descriptor `publishes`
(D-208). Implements INV-5 and INV-6.

- AC-ARCH-05 (M3.1): A fixture for each prohibited contract type fails the architecture check.
- AC-ARCH-06 (M3.1): A contract using value types passes the contract-type check.
- AC-ARCH-38 (D-208): A published event type with a prohibited type in a component, a type argument or an inherited
  field fails the contract-type check; a value event, and a record no descriptor publishes, pass.

### R-ARCH-03 — Frozen baseline

An adopted repo can freeze existing architecture violations; new violations fail and the baseline only shrinks.
Baseline tooling generates `META-INF/topolith/baseline/<id>.txt` from the frozen ArchUnit store, into an output
directory that holds the referencing module's descriptor, or, given module ids, for the named modules into any
directory such as `src/main/resources` (D-63). Each class reference occupies one line in the format
`<referencing class FQN> -> <referenced class FQN>`. Blank lines and lines starting with `#` are ignored.
Implements P-4, D-4 and D-25.

A frozen cross-owner pair (R-ARCH-08) occupies a `table <module> -> <bean>:<resolved table name>` line in the
attributed module's resource. Always write the `DataSource` bean name. A hit matches only a pair naming its
exact bean and resolved catalog, schema and table, regardless of the number of beans in the context (D-294).
Write the resolved table name as `schema.table`, `catalog.schema.table`, `catalog..table` when a catalog is
present and the schema is absent, or `table` when both are absent. Include a catalog only when explicitly
named. Quote schema and table identifiers containing a literal dot, such as `public."Order.Item"` or `".schema".orders`.
Double-quote bean names containing `:`, `.`, `"`, whitespace or `->`, as in
`table orders -> "read:replica":public.orders`. Escape a quote inside a quoted name with `""` (D-288, D-293).

Only a `warn` run with `topolith.test.data-ownership.freeze=true` adds table pairs. The first freeze writes the
pairs and a standalone `table-frozen` marker to the module's baseline. A freeze run against a baseline with that
marker fails TL0030 naming the resource and marker, leaving the file unchanged. Normal `warn` and `fail` runs
retain existing pairs and list unseen pairs as stale in the test summary. A frozen pair passes the ownership check.
Remove stale pairs by hand or in a `warn` run with `topolith.test.data-ownership.prune=true`. The marker survives
even after the last pair is removed. A removed pair cannot return (P-4, D-262, D-285, D-287).

Freeze and prune write at JUnit Platform launcher-session close, using the cross-owner pairs from every Spring
context in that JVM. Each write flag applies only to baselines loaded by a `warn` context with that flag. Use a
single test JVM (`-DforkCount=1` with Maven). A second fork attempting to freeze the same baseline fails TL0030 on
the marker and leaves the file unchanged. Without a launcher session, freeze and prune write nothing and log a
warning (D-292).

The TL0030 parser and both baseline writers accept the marker. `TopolithBaseline.generate` preserves table pairs
and the marker while updating class references. The data-ownership writer preserves class references and retains
the marker on prune. Keep files that contain only table pairs or the marker. A malformed `table` line, including
one without a bean, causes both Spring and the offline report reader to reject the entire baseline with TL0030
naming the resource and bad line. Keep the marker when correcting table lines by hand. Regenerate class
references with `TopolithBaseline.generate` (D-58, D-262, D-294).

- AC-ARCH-07 (M3.2): Existing frozen violations pass, while a new violation fails.
- AC-ARCH-08 (M3.2): Removing a violation shrinks the frozen baseline; it cannot grow to accept a new violation.
- AC-ARCH-14 (M3.2): Baseline tooling generates the module's classpath resource from its frozen ArchUnit store with
  one frozen violation per line in the specified format. Given module ids it writes only the named modules into any
  directory, deletes only their stale files, and throws on an unknown id.
- AC-ARCH-15 (M3.3): Startup reads a baseline file generated by `TopolithBaseline.generate` from the root that holds
  the module's descriptor, or from a directory root that holds no module descriptor, and passes its frozen violations,
  ignoring blank lines and `#` comments. A copy in a JAR that is not the descriptor root, in another module's
  descriptor root, or a second accepted copy fails TL0030 naming both (D-63). A baseline frozen by `verifyFrozen` and written by `generate` for a fixture with every
  covered reference kind lets startup pass, and a new unfrozen reference fails TL0012 naming only that pair.
- AC-ARCH-16 (M3.3): A malformed packaged baseline fails startup with TL0030 naming its resource and bad line.
- AC-ARCH-51 (M18.3): The first `warn` run with `topolith.test.data-ownership.freeze=true` writes the observed
  cross-owner pairs and `table-frozen` in the module's existing baseline. Normal `warn` runs and `fail` runs
  add no pairs, including with `freeze=true` under `fail`. Under `fail`, a frozen pair passes and a different,
  unfrozen module or table pair fails.
- AC-ARCH-52 (M18.3): Stale pairs are removed by a `warn` run with `topolith.test.data-ownership.prune=true` or
  by hand. A `fail` run with the property set leaves the baseline unchanged. Pruning the last pair keeps
  `table-frozen`. Restoring the access fails under `fail` and a later normal `warn` run cannot restore the pair.
- AC-ARCH-53 (M18.3): The parser accepts a standalone `table-frozen` marker. A malformed `table` line fails
  TL0030 naming its resource and bad line. A bean-less line invalidates the entire baseline even if other
  pairs are valid. A hand correction that keeps the marker still prevents another freeze (D-294).
- AC-ARCH-57 (M18.3): A partial run lists the unexercised frozen `table` pair as stale and preserves it on disk.
- AC-ARCH-60 (M18.3): `TopolithBaseline.generate` preserves `table` lines and `table-frozen` while updating class
  references, including a baseline containing only the marker. The data-ownership writer preserves class references.
- AC-ARCH-61 (M18.3): A second `warn` freeze fails TL0030 naming the baseline and its marker, leaves the file
  unchanged, and still fails after pruning all pairs.

### R-ARCH-04 — Startup ownership

The startup check applies R-VAL-02 to declaring classes and resources. The only startup reference check is R-ARCH-05;
the remaining dependency rules stay in ArchUnit. A non-internal module also contributes nothing through the host's
servlet-component and configuration-properties scans or through the management auto-configuration imports and the
ignored `spring.factories` auto-configuration key (D-61). Implements INV-2, D-7 and D-61.

- AC-ARCH-09 (M3.3): A non-internal module's declared bean or auto-configuration fails with TL0007 naming its source.
- AC-ARCH-10 (M3.3): A bean not declared by a non-internal module does not fail solely because of its type.
- AC-ARCH-21 (M3.3): A host servlet-component scan covering a non-internal module fails TL0007.
- AC-ARCH-22 (M3.3): A host configuration-properties scan covering a non-internal module fails TL0007.
- AC-ARCH-27 (M3.3): A non-internal module class listed in management imports fails TL0007 naming the resource when management auto-configuration is present, even without main-context registration.
- AC-ARCH-34 (M3.3): A non-internal module entry in the ignored spring.factories auto-configuration key leaves no module bean.

### R-ARCH-05 — Startup cross-module access

At startup, a class of one internal module referencing a non-API class of another module fails with TL0012 naming
both classes unless the violation is in the D-4 frozen baseline. Descriptors identify module and API packages.
The check reads the referencing module's packaged `META-INF/topolith/baseline/<id>.txt` classpath resource generated
under R-ARCH-03 to identify frozen violations. It scans only the class-path root that holds the module's
descriptor (D-63). It reads the baseline from that root or from a directory root with no module descriptor (a resource
directory, development runs only; a packaged JAR or fat JAR accepts only the descriptor root); a second accepted copy
fails TL0030 and copies are never merged. Other JARs are neither scanned nor read for baselines, and a module spanning several
main roots has only its descriptor root scanned at startup (ArchUnit covers the rest). Implements INV-4, INV-5, P-4, D-17 and D-25.
The startup check records the same dependency kinds as the ArchUnit non-API rule (R-ARCH-02): field, parameter, return
and `throws` types, generic type arguments, annotations and their values, super types, the owner of each field access
and method call, `instanceof`, class literals, method-reference and lambda targets, and catch types. Neither side checks
the signature types of a called member, the type of an accessed field, casts, array creation or inlined constants.
`BoundaryParityTest` compiles one class per kind and keeps the two sets equal.

- AC-ARCH-11 (M3.3): An unfrozen internal-to-non-API class reference fails with TL0012 naming both classes.
- AC-ARCH-12 (M3.3): A cross-module access frozen in a baseline resource inside a packaged JAR passes startup.
- AC-ARCH-13 (M3.3): An internal class referencing another module's API does not fail this startup check.
- AC-ARCH-17 (M3.3): An annotation-only reference to another module's non-API type fails with TL0012.
- AC-ARCH-18 (M3.3): A registered bean declared in a non-internal module's resource fails TL0007 naming it.
- AC-ARCH-33 (M3.3): An annotation class value referencing another module's internals fails TL0012.

- AC-ARCH-36 (M8.9): Nested JAR baseline URLs belong only to their descriptor root and are not directories.
- AC-ARCH-37 (M8.9): Split Gradle class and resource roots discover descriptors, baselines and module resources.

### R-ARCH-06 — Topolith dependencies in module code

Module code may depend on Topolith only through its annotation and contract packages; any other Topolith dependency
fails the ArchUnit check, so business code cannot branch on topology. Implements INV-1 and D-59.

- AC-ARCH-19 (M3.3): A module dependency on Topolith outside annotation and contract packages fails ArchUnit.
- AC-ARCH-20 (M3.3): A module dependency on the Topolith contract package passes this rule.

### R-ARCH-07 — Host scans and auto-configuration back-off

A host scan that covers an internal module's classes fails TL0018, and an internal module bean that makes an
auto-configuration back off (a missing-bean or default-candidate condition) fails TL0031, except persistence beans,
which fail TL0019 alone. A `none` module and a non-default candidate never trigger either. Implements INV-4 and D-60.

- AC-ARCH-23 (M3.3): A host component scan covering an internal module fails TL0018.
- AC-ARCH-24 (M3.3): A host servlet-component scan covering an internal module fails TL0018.
- AC-ARCH-25 (M3.3): A host configuration-properties scan covering an internal module fails TL0018.
- AC-ARCH-28 (M3.3): An internal module default candidate that causes an auto-configuration to back off fails TL0031.
- AC-ARCH-29 (M3.3): A non-default candidate does not trigger TL0031.
- AC-ARCH-30 (M3.3): A none module does not make an auto-configuration back off.
- AC-ARCH-31 (M3.3): A module bean of a type not conditioned on by auto-configuration passes.
- AC-ARCH-32 (M3.3): Persistence beans that make auto-configuration back off fail TL0019 without TL0031.
- AC-ARCH-35 (M3.3): A module bean making a class-level missing-bean condition back off fails TL0031.

### R-ARCH-08 — Data ownership

A module claims the tables its managed entities map, using R-REP-02 to find the names, and the tables created by
DDL in its `db/modules/<id>` migrations. Two different modules claiming the same table identity fail TL0102,
naming the table, both modules and each claim's source entity or migration. A module claim takes precedence over
host DDL for the same identity. The host owns only tables no module claims (D-260, D-283).

Discover migration tables using the selected runner's effective settings. For an included Liquibase changeset,
use its originating resource to identify its module. Discovery never creates a runner. Count and name migration
tables with unresolved placeholders, and runners it cannot read, in the summary (D-291).

For entity mappings, migration DDL and parsed SQL, a table's identity is the `DataSource` bean name and
resolved catalog, schema and table. Include a catalog only when explicitly named in the SQL or mapping (D-288).
Claims and hits on different `DataSource` beans are independent. Resolve a missing schema against the connection's
default schema, including when the listener records a hit. Fold unquoted identifiers according to the connection's
`DatabaseMetaData.storesUpperCaseIdentifiers()` and `storesLowerCaseIdentifiers()` values. Keep unquoted
identifiers as written if neither flag is set, and always keep quoted identifiers literal. Use the R-ARCH-03
encoding of the resolved table name for baseline lines and R-TEST-07 recording (D-294).

Only internal and loopback modules contribute ownership or participate in attribution (INV-2). In external mode,
statements on the remote provider are checked only in the provider's own test context.

In test contexts `topolith-spring-test` wraps each `DataSource` bean with a statement listener. The mode is
`topolith.test.data-ownership`, with `fail` by default, `warn` to log and pass, or `off` to install no wrapper
or listener. Production contexts get no wrapper or new runtime dependency (INV-2).

Resolve every referenced table in `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `MERGE`, upserts and statements with
`WITH` blocks, including schema-qualified and quoted names. A `WITH` alias does not itself name a table. Count
statements the parser cannot read and name them in the test summary. In `fail` mode an unparsed statement raises
TL0101 only with `topolith.test.data-ownership.unparsed=fail` (D-261).
Count and name statements intercepted before the claims are ready in the test summary as pre-activation SQL (D-290).

Attribute a statement to the first available module in this order (D-282, D-284):

1. The module named by the current `topolith.module.call` observation.
2. On the server thread of a test-served contract request, the module of the matched Topolith-exposed contract
   provider. Strip context and servlet paths when resolving the route. A matching prefix alone supplies no module.
3. The current Spring transaction's opener. Map the declaring or target class in the transaction name Spring
   sets for the `@Transactional` method to its module by package.
4. The module whose package contains the innermost application frame.

A flush at commit uses the same order. Statements with no attributable module belong to the host. Skip their
ownership check and count and name them as unattributed in the test summary. The same check applies in internal
and loopback mode (INV-6). A statement touching another module's table raises TL0100 in `fail` mode unless the
pair is frozen (R-ARCH-03). The diagnostic names the module, table, owner, SQL and calling frame.
The R-ARCH-03 baseline grows only on the first explicit `warn` freeze and can shrink on an explicit `warn` prune.

- AC-ARCH-39 (M18.2): A cross-owner `JdbcTemplate` query fails with TL0100 naming the module, table, owner, SQL
  and calling frame in internal and loopback mode.
- AC-ARCH-40 (M18.2): A cross-owner native query fails with TL0100 naming the module, table, owner, SQL and
  calling frame in internal and loopback mode.
- AC-ARCH-41 (M18.2): When module A calls module B and B opens a transaction that flushes at commit, assert TL0100
  in the provider's test context or log with B, the table, its owner, the SQL and the calling frame. In both
  internal and loopback mode, assert that the call fails and the rejected write is rolled back.
- AC-ARCH-42 (M18.2): On the loopback server thread at commit, with `http.server.requests` current and no module
  frame supplying the provider id, attribute the flush to the matched Topolith-exposed contract provider. Exercise
  the route with a context path and servlet mapping.
- AC-ARCH-43 (M18.2): Run the same allowed own-table operation and rejected cross-owner operation as a pair in
  internal and loopback mode. Both modes agree on the outcomes and on the reported module, table and owner.
- AC-ARCH-44 (M18.2): Under `warn`, a cross-owner statement logs the violation and the operation passes.
- AC-ARCH-45 (M18.2): Under `off`, no data-ownership wrapper or listener is installed.
- AC-ARCH-46 (M18.2): An unparsed statement is counted and named in the test summary. Under `fail`, it passes
  without `unparsed=fail` and fails with TL0101 when that setting is present.
- AC-ARCH-47 (M18.2): A production context has no data-ownership wrapper.
- AC-ARCH-48 (M18.2): A module in `none` contributes no owned tables or module attribution.
- AC-ARCH-49 (M18.2): Resolve both entity and migration tables, including qualified and quoted identifiers.
  Extract the physical tables from `WITH`, `MERGE` and upsert statements. An unowned table resolves to the host.
  With `public` the default schema, `orders` and `public.orders` have the same identity across mappings, DDL and
  parsed SQL. On a lower-folding database, quoted `"Orders"` stays literal and distinct. Changing the connection's
  default catalog leaves these identities unchanged. An explicitly named catalog remains in the identity.
- AC-ARCH-50 (M18.2): With competing candidates, use the module call observation first, then the matched provider,
  then the current transaction's opener, then the innermost module frame. Exercise each candidate's precedence.
- AC-ARCH-54 (M18.2): Entity/entity, entity/migration and migration/migration claims by two modules for the same
  table on the same `DataSource` fail TL0102 naming both modules and sources. Include two module migrations with
  `CREATE TABLE IF NOT EXISTS`. Equal table names on different `DataSource` beans allow both claims and each hit
  resolves only against its own bean. When host DDL and one module claim the same identity, the module owns it.
- AC-ARCH-55 (M18.2): A host executor invokes a module's `@Transactional` method through a JDK proxy. When the
  write flushes at commit with no module observation, served route or module frame, TL0100 names the transaction
  opener's module and the rejected write rolls back.
- AC-ARCH-56 (M18.2): With no observation, served provider, module transaction opener or module frame, statements
  execute as host statements without an ownership failure. Count and name them as unattributed in the summary.
- AC-ARCH-58 (M18.3): With `public` as the default schema, freezing hits from `orders` and `public.orders` writes
  only one pair for a given module and bean. The writer emits `ordersDataSource:public.orders` whether the
  context has one bean or several. Each pair round-trips the resolved catalog and schema, including absent components,
  and the literal spelling of identifiers containing dots. A frozen pair for `ordersDb` carries between single-
  and multi-DataSource contexts. In `fail` mode the same table hit on `billingDb` fails with TL0100 (D-294).
- AC-ARCH-59 (M18.2): A host handler under a module's `/<id>/…` prefix receives no route attribution. A matched
  Topolith-exposed contract provider under that prefix receives attribution to its module.

AC-ARCH-26 is retired: it was never defined, and the id is not reused because tests carry the ids.
