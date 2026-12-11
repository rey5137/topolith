# Data ownership

Topolith checks SQL against the owning module in Spring test contexts. A module claims tables mapped by its
managed entities and tables created by DDL in its `db/modules/<id>` migrations. A module claim takes
precedence over host DDL. Two modules claiming the same table on the same data source fail with TL0102,
which names both claim sources.

The check applies to internal and loopback modules, including SQL executed on a loopback provider thread.
External provider SQL is checked in that provider's own test context. A module in `none` contributes no
claims, attribution, baseline entries or SQL sidecars. Production data sources are unaffected.

## Settings

| Setting | Effect |
|---|---|
| `topolith.test.data-ownership` | `fail` (default) rejects cross-owner SQL with TL0100, naming the module, table, owner, SQL and calling frame. `warn` logs the violation and lets it run. `off` disables the wrapper and check. |
| `topolith.test.data-ownership.unparsed=fail` | Raises TL0101 for SQL the parser cannot read in `fail` mode. The summary always counts and names unparsed SQL. |
| `topolith.test.data-ownership.freeze=true` | Adds the observed cross-owner pairs on the first explicit `warn` freeze. |
| `topolith.test.data-ownership.prune=true` | Removes unexercised pairs during a `warn` run. |

## Attribution and table identity

The check uses the first available module in this order (D-282).

1. The current `topolith.module.call` observation.
2. The provider serving the matched Topolith contract route on the test server thread.
3. The opener of the current Spring transaction.
4. The innermost application frame that belongs to a module.

The same order applies to a flush at commit. SQL with no module attribution counts as host SQL in the
test summary. The summary also counts SQL intercepted before ownership claims are ready, and names
migration tables with unresolved placeholders and runners whose configuration could not be read.

A migration can claim an unquoted table such as `café`. If discovery cannot read the whole table name,
it skips that claim and counts the unreadable name in the summary with its data source and migration.

A table's identity combines the `DataSource` bean name and the resolved catalog, schema and table. The listener uses
the connection's default schema for unqualified SQL and keeps an explicitly named catalog. Database
metadata determines the case of unquoted identifiers. Quoted identifiers keep their spelling.

## Freeze and prune a baseline

Use the module's writable classpath baseline at `META-INF/topolith/baseline/<id>.txt`. Every pair includes
the bean name, as in `table payment -> ordersDb:public.orders`. The same entry applies to `ordersDb` whether
it is the only data source or one of several. The resolved components determine how to write the table name.

| Resolved components | Baseline line |
| --- | --- |
| Schema and table | `table payment -> ordersDb:public.orders` |
| Catalog, schema and table | `table payment -> ordersDb:cat.sch.orders` |
| Catalog and table | `table payment -> ordersDb:archive..orders` |
| Table only | `table payment -> ordersDb:orders` |

Quote a table or schema identifier containing a literal dot, as in `ordersDb:public."Order.Item"` or
`ordersDb:".schema".orders`. Double-quote a bean name containing `:`, `.`, `"`, whitespace or `->`,
as in `table payment -> "read:replica":public.orders`. Escape a quote inside a quoted name with `""`.
Spring and the offline report reject a baseline containing a bean-less table line with TL0030.
Keep `table-frozen` when correcting the line by hand.

1. Run the tests once in `warn` mode with `freeze=true`. For Maven, use
   `./mvnw test -DforkCount=1 -Dtopolith.test.data-ownership=warn -Dtopolith.test.data-ownership.freeze=true`
   for the test module. The run writes the observed pairs and a standalone `table-frozen` marker.
   Review the changes in the classpath resource. If the build copied it to `target`, put the reviewed
   changes in the corresponding source resource so later runs package them.
2. Run tests in the default `fail` mode. An exact baseline pair passes. New pairs fail, and the summary
   lists unexercised pairs as stale while preserving them.
3. Remove stale pairs by hand or use `warn` with `prune=true` and `-DforkCount=1` after running the tests
   that exercise the accesses you intend to keep. Keep the marker even after removing the last pair.
   Later runs cannot restore a removed pair. Class-reference baseline entries and table entries share
   the file and survive updates to the other kind.

Freeze and prune write once at JUnit Platform launcher-session close, using the pairs exercised by all
Spring contexts in that test JVM (D-292). Each flag can update only baselines loaded by a `warn` context
with that flag. Use a single test JVM. With Maven, set `-DforkCount=1`. A second
fork attempting to freeze the same baseline fails TL0030 on the marker and leaves the file unchanged.
Without a launcher session, freeze and prune log a warning and write nothing. TL0030 also identifies
malformed table lines.

## Recorded extraction evidence

With [call recording enabled](testing.md#recording-calls), cross-owner hits, including frozen pairs,
go to manifest-listed SQL sidecars. The [extraction report](guide/extraction-report.md#recorded-call-evidence)
shows the recorded `SHARED_TABLE` finding with the calling frame, data source and hit count across the
extraction boundary. An unfrozen hit is a blocker. Findings whose hits are all frozen are costs.

## Known limits

- Pools exposing a final `getConnection()` can bypass the wrapper. Hikari's pool-specific
  `evictConnection` API has a wrapping limitation.
- Raw-driver unwrapping can bypass the listener. `SET SCHEMA` inside a batch can escape schema tracking.
- Data source discovery at singleton initialization can instantiate a lazy data source.
- Effective migration settings rely on the internal `MigrationOwnership.fields` inspection seam.
