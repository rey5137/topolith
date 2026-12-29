# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

## [Unreleased]

- **Upgrade:** Topolith-managed Flyway module scripts at version 0 or lower now fail startup with `TL0020`.
  Rename each to an unused positive version in migration order, for example `V0__init.sql` to `V0.1__init.sql`.
  Keep its contents unchanged. Stop writers and back up each database before updating the module's history table
  (normally `flyway_schema_history_<id>`). Leave the `BASELINE` row intact.
  - If the script ran, update its successful SQL row's `version` and `script` to `0.1` and `V0.1__init.sql`.
  - If baselining skipped it and later migrations ran, check compatibility with the current schema and apply its
    SQL manually once. After success, insert a successful SQL history row at the next installed rank with the new
    version, filename, Flyway description and checksum, installer, installation time and execution time.
    Obtain the checksum from Flyway's resolved migration information for the renamed script.
  - On a fresh database, let Flyway run normally. Validate each repaired history before restarting.

- Fixed: Cloud Stream waits for Spring Integration to start before dispatching events that Modulith republishes
  during restart.
- Fixed: The native Kafka adapter commits the starting position on assignment, so a listener that stops before
  its first delivery can still receive events published during downtime.
- Changed: A new native Kafka consumer group now reads the retained backlog unless the host sets
  `spring.kafka.consumer.auto-offset-reset`. Set it to `latest` to skip existing records on first assignment.

- Fixed: The AMQP event transport now activates when Spring Boot 4.2 creates the host's `RabbitTemplate`.
- Fixed: Internal gateway targets now serve the host's error page under custom error and servlet paths and preserve
  the original status when the page cannot answer.
- Fixed: MongoDB module repositories now respect `spring.data.mongodb.repositories.type`. Both `none` and `reactive`
  disable imperative scanning. An internal repository left unregistered still fails startup with `TL0024`.
- Changed: Replace `spring.data.mongodb.repositories.enabled=false` with `spring.data.mongodb.repositories.type=none`.
  Topolith no longer reads the old switch or `spring.data.jdbc.repositories.bootstrap-mode`,
  `spring.data.r2dbc.repositories.bootstrap-mode` and `spring.data.mongodb.repositories.bootstrap-mode`.
  Remove those three settings. These stores use Spring Data's default bootstrap mode.

## [0.3.1] - 2026-12-12

- Fixed: `topolith-bom` now manages Spring Modulith versions. The published 0.3.0 BOM left them out, so a host
  adding `spring-modulith-starter-jdbc` for `topolith-events` needed an explicit version (D-301).

## [0.3.0] - 2026-12-11

- Added a legacy adoption pilot in `samples/legacy/inventory-service` and `samples/legacy/inventory`. CI checks the
  original service's adoption report against committed expectations. The adopted copy passes the same contract
  tests standalone and in the monolith, and upgrades a database built by the original without rerunning migrations.

- Spring tests check table ownership in internal and loopback mode, using entity mappings and module migrations
  for claims and attributing SQL to the executing module. TL0100 reports cross-owner SQL, TL0101 reports unparsed
  SQL when enabled, and TL0102 identifies competing module claims.
- A one-time `warn` freeze captures table baseline pairs. Pruning can only shrink the baseline after it is
  frozen. Both writes use one JUnit Platform launcher session in a single test JVM (D-292).
- Each frozen pair names an exact DataSource bean and table, as in `table payment -> ordersDb:public.orders`.
  A catalog with no schema uses `table payment -> ordersDb:archive..orders`. Both readers reject bean-less
  table pairs with TL0030 (D-294).
- Recording runs now retain cross-owner SQL in manifest-listed sidecars. Extraction reports show recorded
  `SHARED_TABLE` findings as blockers for unfrozen hits and costs for findings with only frozen hits.

- Added `topolith:adopt` to report the seven adoption steps in JSON and Markdown. Its optional apply mode writes the
  missing descriptor and moves eligible migrations. It generates history SQL for existing Flyway and Liquibase
  databases when it can determine the dialect and locate the moved migrations. TL0097 reports a missing or ambiguous
  module or contract package, TL0098 reports an existing apply target, and TL0099 gates CI on unfinished steps.

- Added per-module defaults and profile variants under `config/modules/` (R-CONF-01). Internal and loopback modules
  load these defaults below host configuration. TL0093 reports disallowed keys, TL0094 reports Boot application
  configuration in module descriptor roots, and TL0095 reports a mode change after module file selection or a
  missing selection for an active module that ships configuration. The Topolith test helpers prepare module
  configuration in runner contexts (D-272).
- Recognize `.yaml` module configuration and use Boot's default profiles when no profile is active (D-271).
- TL0096 reports module configuration found only outside its owned root in any mode. For an executable Boot JAR
  or WAR, the owned root can be the classes directory inside the archive (D-270).
- TL0006 rejects module ids that become equal after removing dashes, such as `ab` and `a-b` (D-273).
- On upgrade from 0.2, hosts without generated topology discover modules during environment preparation. A module
  JAR shipping `application.yml` in its descriptor root now fails startup with TL0094 (D-257).
- The public `@Incubating` `RecordedTopology` record gains a `moduleConfig` component and a nested public
  `ModuleConfig` record. The seven-argument `RecordedTopology` constructor remains available.

### Known limitations

- Adopt apply ignores Maven resource include/exclude filters. After apply, refresh the report with a clean compile
  followed by the adopt goal, repeating the module option and any dialect override. Configuration values can show
  absolute paths in reports. A Liquibase payload already in `db/modules/<id>` leaves step 5 as `TODO`. Filtered
  `includeAll`, other Liquibase payload types, report owner selection under parallel Maven (`-T`), and nested or
  defaulted placeholders remain unverified.
- Save the history SQL before moving legacy migration settings into the runner's configuration or running `clean`.
- Raw JDBC `unwrap` and `SET SCHEMA` inside a batch bypass data-ownership checks. Pools with a final
  `getConnection()` are left unwrapped. Hikari's `evictConnection` receives the wrapped connection.
- A data-ownership baseline freeze runs in one test JVM. Two JVM forks (D-292) and concurrent baseline generation
  during a freeze remain untested. Coverage is also pending for migration names ending at `;`, unreadable-name
  counts through live Flyway and Liquibase runners, and I/O errors reading SQL sidecars.
- Native images with split class and resource roots are unsupported (D-270). TL0094 matches only
  `application.*` configuration, so it misses a custom `spring.config.name` (Q-36).

## [0.2.0] - 2026-12-07

- Added opt-in Kubernetes Service and Helm values generation to `topolith:generate`. Serving deployables get
  a Service named by their resolved service id and a values fragment with their generated module settings.
  TL0092 reports invalid names or labels and mismatched ports for a shared service id.

- Added opt-in `topology.yml` configuration and `topolith:generate` for module placement and service addresses.
  Packaged conflicts fail with TL0090, and foreign or ambiguous generated copies fail with TL0091. Outside settings
  can override generated values, and the actuator reports the running mode's origin after refresh.
  `topolith:report -Dtopolith.target` uses a deployable's peer placement. The sample hosts and `payment-service`
  share a topology file.

- Added opt-in test call recording with explicit attribution, v2 run files and audits, Maven prepare/finalize goals,
  HTTP, async and reactive adapters, and coverage output in extraction reports, including `not-requested` for static
  reports in JSON and Markdown. TL0084 reports incomplete inventory or unresolved recording coverage; malformed
  ownership and impossible counters remain TL0083. Reports include chatty-call, bounce-back and measured-volume
  evidence.

- Added `topolith-tooling` with the incubating extraction report API and Markdown and JSON writers, plus the
  `topolith:report` Maven goal. Reports identify extraction blockers, costs and informational findings; TL0081 and
  TL0082 diagnose an absent module and blocker-gated failure respectively; TL0083 fails `fail-on=blocker` when an input
  was unreadable.

## [0.1.0] - 2026-12-03

### Added

- **Mode-aware events (M11).** `@TopolithEvent` API declarations and descriptor `publishes`/`listens`, with
  after-commit async listeners, mode-aware activation and AOT/native hints. Internal modules deliver in process;
  external and loopback crossings use the `EventTransport` SPI, with an in-memory test transport. A host passes
  every inbound subscription to the transport in one batch `subscribe` call (D-202). `@TopolithEvent` marks only
  records and final classes, since events are routed by exact class (D-204).
- **Interoperating event adapters.** The native AMQP and Cloud Stream RabbitMQ adapters declare the same durable fanout
  exchange and the same `<destination>.<group>` queue; the native and Cloud Stream Kafka adapters share topic, codec and
  consumer group (D-205). A native `subscribe` that cannot declare its exchange or queue fails with TL0077. An exchange
  that an earlier Cloud Stream run declared as a topic exchange must be deleted. Topolith verifies each Cloud Stream
  binding after binding: a failed or mis-declared listener binding fails startup with TL0077 and a rejected publisher
  binding with TL0080; a publisher whose broker is unreachable starts and its sends fail until it is back (D-206).
- **Event adapters.** Optional `topolith-events` integrates Spring Modulith's persistent Event Publication Registry
  with Kafka and AMQP; `topolith-spring-cloud` supplies a Cloud Stream transport with inbound delivery.
  Startup diagnostics TL0068–TL0080 cover declarations, listener semantics, transports and publisher handshakes.
  Any host with a selected transport and an internal publisher or a subscription requires a persistent registry,
  checked for every transport, including Cloud Stream and custom ones (TL0074, D-203).
  `topolith-spring-test` adds `StubEventTransport` for tests where events are not under test (D-201, D-203).
- **Payment-to-user sample.** Payment publishes `PaymentCharged` in its transaction; user records receipts and
  exposes paid orders. A shared test covers monolith, loopback, Kafka hybrid and the native job.
- **Module handshake.** `GET /<id>/.topolith/handshake` reports API version and externalized event types,
  destinations and broker families for readiness validation.

- **AOT and native builds (M10, RFC 0004).** Recorded topology with fail-fast drift detection (TL0063), generated
  listed contract sets (TL0064), native runtime hints and a refresh-off guard (TL0065). The `topolith:verify` Maven
  goal checks descriptors against compiled declarations and bytecode (TL0066). A native contract provider from an
  interface-returning factory fails at startup with TL0067. Opt-in monolith AOT/native profiles
  and dedicated CI jobs run the payment contract suite, with AOT-compatible by-value test support and per-module
  Flyway/Liquibase migration runners. The docs site
  explains build commands, fixed service ids and native exceptions, including the open CGLIB transaction-boundary
  policy. The monolith payment suite passes under JVM AOT, including audience security matchers.

- **Gateway audiences (M9, RFC 0003; `@Incubating`).** `@Audience` handlers, descriptor audience names, host source
  paths and per-audience SCG Server MVC gateways with internal, loopback and external targets; ordered audience/module
  shortcut filters, bounded filter-buffered bodies, source-path bypass protection and client token pass-through.
  `AudienceRequestMatcher` supports host security chains; `TopolithPlacementTest` checks internal/loopback parity.
  The actuator publishes resolved audience paths, prefixes, targets and filter names. Includes TL0049–TL0062
  diagnostics, a two-audience gateway sample and a gateway audiences guide.

- **Module modes (`internal`, `external`, `none`).** Configure each module per host via `topolith.modules.<id>.mode`.
  Internal modules run in-process through a non-deferred import selector, external modules are consumed over HTTP
  service clients, and `none` modules leave no trace of beans, auto-configurations, entities, repositories, migrations,
  routes, listeners or scheduled tasks (INV-2).
- **Module and API descriptors (`@TopolithModule` and `topolith-processor`).** Annotation processor generating
  `META-INF/topolith/modules/<id>.properties` and `META-INF/topolith/apis/<id>.properties` from `@TopolithModule` on
  `package-info.java`, with compile-time validation of API packages, dependencies and API version options.
- **Startup validation and `TLnnnn` diagnostic codes.** Fail-fast topology validation covering descriptor consistency,
  explicit host modes, required module graphs, persistence and repository registration, host scan boundaries,
  auto-configuration back-off, contract interfaces, runtime non-API boundary checks and packaged freeze baselines.
- **HTTP exposure, remote clients and parity.** Explicit `topolith.modules.<id>.expose.enabled` serving internal module
  controllers under `/<id>`, `ExposedEndpoints` and `ExposedRequestMatcher` security hooks, `NOT_SUPPORTED` contract
  transaction boundary advisor with `topolith.contract.calls.in.transaction` counter, external HTTP service group
  clients (`remote.url`, `remote.service-id`, timeouts, separate HTTP interfaces, `ModuleClients.configure`), contract
  exception problem-details translation, transport `ModuleUnavailableException` mapping and API version readiness
  checks.
- **Spring Cloud discovery, refresh and actuator endpoint (`topolith-spring-cloud`).** Optional LoadBalancer `lb://`
  service-id resolution, `EnvironmentChangeEvent` refresh handling that swaps external endpoint settings live and flags
  mode or wiring changes as `restartPending`, and the `topolith` actuator endpoint reporting running modes and refresh
  status.
- **Testing and architecture rules (`topolith-spring-test`).** `@TopolithModuleMode` annotations, `TopolithTestModes`
  builder, context-owned `TopolithMockServer` with `@TopolithMock` injection and per-test reset, descriptor-driven
  `TopolithArchitecture` ArchUnit rules and `TopolithBaseline` frozen baseline generation. The contract-types rule
  also checks the fields of every event type a descriptor publishes (D-208).
- **Platform BOM (`topolith-bom`), reference samples and documentation.** Platform bill of materials, reference
  `user` and `payment` modules with monolith, hybrid, `payment-host` and gateway topologies, and user guides for
  getting started, legacy adoption and configuration.

- **Loopback and parity (`topolith.modules.<id>.mode=loopback`).** Exercise in-process implementations through HTTP,
  with by-value contract checks, configurable latency and fault injection, and an internal/loopback/external test
  matrix.
- **Call context and observability (`topolith.module.call`).** Observations and tags cover calls in every mode;
  `topolith.context.mdc-keys` propagates selected MDC values alongside tenant context. `ModuleClients.authenticate`
  supplies outgoing authentication, including token relay.
- **Resilience (`@Idempotent`).** Declare safe contract calls and configure per-group retry and circuit breakers for
  external and loopback clients.
- **Startup guards (TL0042 and TL0043).** Detect excluded module activation auto-configuration and host MyBatis mapper
  locations that include module XML, alongside checks for modules without contracts.
- **Consumer-implemented contracts (`@ConsumerImplemented` and `provides`).** Declare who supplies a contract and
  expose listed contracts through Topolith-registered routes.
- **Module persistence (`db/modules/<id>`).** Run Pattern A migrations against the module DataSource and register
  per-module R2DBC and MongoDB repositories and MyBatis mappers.
- **HTTP failure parity (`Topolith-Module`).** Declared checked exceptions cross HTTP; bare 4xx responses map to
  unavailability, with a response header marking Topolith module responses.
- **Default by-value tests (`topolith.test.parity`).** Internal contracts are checked by default; `warn` logs TL0045
  instead of failing on parity violations.
- **Session relay and context (`topolith.modules.<id>.auth.type`).** Session-token relay supports outgoing calls, with
  TL0046 and TL0047 diagnostics; `ContextCarrier` extends propagated context.
- **Listed-route clashes (`TL0048`).** A route Topolith registers for a listed contract that clashes with an existing
  mapping, also when only path-variable names differ, fails startup with TL0048.
- **Packaged application checks (`topolith.modules.<id>.mode`).** Tests cover packaged and extracted JARs, nested roots
  and restart-style class loaders.

### Notes for adopters

- **Breaking: module readiness endpoint.** `/<id>/.topolith/handshake` replaces `/<id>/api-version`.
  Update readiness probes and clients of the old endpoint; the JSON response now includes `apiVersion` and events.
  Avoid exposing `/*/.topolith/**` through edge gateways.

- **Every public type is `@Incubating` until 1.0.** Public types across all published modules carry `@Incubating` and
  their shape may change before `1.0.0`.
- **`topolith-bom` is the platform (D-68).** Besides the Topolith artifacts, `topolith-bom` imports
  `spring-boot-dependencies` (`4.2.0`) and `spring-cloud-dependencies` (`2026.0.0`), so importing `topolith-bom` alone
  manages Spring Boot, Spring Cloud and Topolith versions.
- **Architecture rule descriptions are stable keys (D-64).** `TopolithArchitecture` rules use fixed descriptions
  (`topolith: non-API access`, `topolith: undeclared dependency`, `topolith: requires cycle`,
  `topolith: descriptor consistency`, `topolith: Topolith dependency`, `topolith: contract types`). Regenerate any
  ArchUnit freeze stores recorded under earlier prose rule descriptions with `allowStoreCreation=true`.
- **`@TopolithMock` attribute name (D-62 amendment).** The module id attribute on `@TopolithMock` is `id` to match
  `@TopolithModuleMode`: `@TopolithMock("x")` became `@TopolithMock(id = "x")`.
- **Startup TL0012 matches ArchUnit's non-API dependency set (D-63).** The startup non-API boundary class scan checks
  only the class-path root holding the module descriptor, while the packaged baseline
  `META-INF/topolith/baseline/<id>.txt` is read from the module's descriptor root or a descriptor-less directory root
  (never a JAR, failing `TL0030` otherwise). The startup dependency set matches ArchUnit's for `NON_API_ACCESS`; casts,
  array creation, inlined constants, accessed field types and called-member signature types are no longer checked.

- **Internal topology (D-83).** `Topology.internal()` includes both internal and loopback modules.
- **Mode ordinals.** `Mode.LOOPBACK` shifts enum ordinals; migrate any persisted `Mode.ordinal()` values.
- **By-value proxy default (D-119).** Spring test contexts with internal contract providers need a JSON HTTP message
  converter. Set `topolith.test.parity=warn` to log parity violations instead of failing.
- **Migration paths (D-32).** Place module migrations under `db/modules/<id>`.
- **Deferred environment coverage (D-132).** See [Tested environments](docs/site/docs/roadmap.md#tested-environments)
  for integrations and environments still awaiting end-to-end coverage.

[Unreleased]: https://github.com/rey5137/topolith/compare/v0.3.1...HEAD
[0.3.1]: https://github.com/rey5137/topolith/releases/tag/v0.3.1
[0.3.0]: https://github.com/rey5137/topolith/releases/tag/v0.3.0
[0.2.0]: https://github.com/rey5137/topolith/releases/tag/v0.2.0
[0.1.0]: https://github.com/rey5137/topolith/releases/tag/v0.1.0
