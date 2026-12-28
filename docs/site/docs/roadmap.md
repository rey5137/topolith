# Roadmap

## Released: 0.3.0

0.3.1 (2026-12-12) is a fix release: the BOM now manages Spring Modulith versions.

- [Module configuration files](guide/configuration.md) supply defaults and profile variants with each module.
- The [`topolith:adopt` goal](guide/legacy-adoption.md) reports the seven adoption steps, applies mechanical changes
  and generates migration history SQL for existing databases.
- [Data-ownership checks](data-ownership.md) attribute SQL to a module and detect cross-owner table access in tests.
- The [Legacy pilot](samples.md#legacy-adoption-pilot) shows the original service and how its adopted counterpart
  runs standalone and in the monolith and upgrades the original database while preserving migration history.

Known limitations in 0.3.0:

- `topolith:adopt` apply ignores Maven resource include and exclude filters, so rerun the report after apply with a
  clean compile. Reports can show absolute paths in configuration values. A Liquibase payload already under
  `db/modules/<id>` leaves step 5 as `TODO`, and parallel Maven builds (`-T`) are unverified for the report.
- Save the generated history SQL before moving legacy migration settings or running `clean`.
- Data-ownership checks miss raw JDBC `unwrap` and `SET SCHEMA` inside a batch, and leave pools with a final
  `getConnection()` unwrapped. A baseline freeze must run in one test JVM.
- `TL0094` matches only `application.*` files, so it misses a module file under a custom `spring.config.name`.

## Released: 0.2.0

- The [extraction report](guide/extraction-report.md) uses bytecode to identify extraction blockers and costs.
- [Recorded call evidence](testing.md#recording-calls) adds test-attributed call costs and coverage to the report.
- [Topology as configuration](topology.md) generates host settings from `topology.yml`.
- [Kubernetes output](topology.md#kubernetes-service-and-helm-values) generates a Service and Helm values.

## Released: 0.1.0

Version 0.1.0 is on Maven Central. It ships:

- **Four modes** (`internal`, `external`, `loopback`, `none`) chosen per host, with modules that are not `internal`
  contributing nothing, including their data.
- **Calls between modules** over HTTP with a fixed URL or service id, mandatory timeouts, declared exceptions that
  cross the wire, retry and circuit breaker, and live endpoint refresh.
- **Fail-fast startup** with `TLnnnn` diagnostics, plus readiness warnings and the `topolith` actuator endpoint.
- **Boundary checks:** ArchUnit rules from the descriptors, a frozen baseline for legacy code and a startup check.
- **Parity tools:** a loopback mode, a by-value test proxy, latency and fault injection, and a mode matrix.
- **Call context:** MDC and tenant propagation, outgoing authentication and token relay.
- **Events:** `@TopolithEvent` with Kafka or AMQP transports and a persistent registry, Cloud Stream and an
  in-memory test transport (see [Events](events.md)).
- **Gateway audiences** on a servlet Spring Cloud Gateway host (see [Gateway audiences](audiences.md)).
- **AOT and native builds** ([guide](native.md)) and the `topolith:verify` Maven goal.
- **Samples:** a reference app whose monolith, hybrid and `none` hosts pass the same payment tests.

## What comes after

Plans are ordered, not dated.

| Release | Scope |
|---|---|
| 0.4.0 | Hardening: no new features. Stricter startup checks, event delivery around restarts, more packaging layouts, and `adopt` and table-ownership accuracy. |
| Later | A Spring Modulith bridge, graph docs coloured by mode, an API compatibility gate, a local-development profile for hybrid setups, a Backstage catalog export and a Consul registrar SPI. |

## Native exceptions and restrictions

- AOT pre-generates class-based `ContractTransactionBoundary` and `ByValue` proxies, including possible frozen
  CGLIB wrappers, and registers JDK proxy hints. Concrete inner contract providers, including constructor arguments
  with inferred module ownership, are supported. Boundary providers from interface-returning factories remain a native
  limit; declare the concrete provider type (generated factory ownership can fail `TL0044`). `ByValue` uses declared
  interfaces at AOT runtime; a plain JVM can use a class proxy with the same contract behavior. Final handler providers
  still fail with `TL0029`. Rebuild after changing declared types or proxy chains.
- AOT and native hosts require `spring.cloud.refresh.enabled=false`; Spring Cloud settings cannot refresh.
- LoadBalancer service ids are fixed at build time through eager-load clients. Rebuild to change them.
- Native images do not support module configuration split across separate class and resource roots.
- The Maven goals have no Gradle equivalent yet. Hand-written descriptors must match the compiled declaration.

The monolith JVM AOT payment suite passes with the generated test context. Native execution is validated in CI;
see the [build guide](native.md) for the commands and restrictions.

## Tested environments

Maven is the tested build, on a plain JVM and in the packaged monolith JAR. A real Gradle build, WAR packaging, a
DevTools restart loader and AspectJ load-time weaving are not tested yet. A hand-written descriptor in a Gradle
resources directory is not scanned at startup, although ArchUnit still checks the build.

## Not planned

- Changing the topology at runtime without a redeploy.
- In-JVM isolation of unmodified legacy services.
- A built-in saga engine.
