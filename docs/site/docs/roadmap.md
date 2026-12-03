# Roadmap

## What 0.1 ships

- Modules: core, Spring Boot, optional Spring Cloud, the annotation processor, Spring test support and the BOM.
- Modes `internal`, `external`, `loopback` and `none` with inclusion-based activation and persistence isolation.
- External mode with a fixed `url` or a `service-id`, mandatory timeouts, ProblemDetail errors and live endpoint
  refresh.
- Startup validation with `TLnnnn` diagnostics, module handshake readiness warnings and the `topolith` actuator endpoint.
- Descriptor-driven ArchUnit rules, a frozen baseline and the startup ownership check.
- Parity through loopback HTTP, a by-value test proxy, latency and fault injection, and a mode matrix.
- Call observations, MDC and tenant propagation, outgoing authentication and token relay.
- Declared idempotency and per-group retry and circuit breakers.
- Hardening for contract routes, persistence registration, migrations, HTTP errors and packaged applications.
- The transaction boundary for internal contract calls.
- [AOT and native build support](native.md), recorded topology, generated listed sets and runtime hints.
- Mode-aware events: `@TopolithEvent`, publication/listener descriptors, transport placement validation,
  Spring Modulith with Kafka/AMQP and a persistent registry, Cloud Stream, and the payment-to-user sample.
- The `topolith:verify` Maven goal for checking descriptors against compiled declarations and bytecode.
- A reference adopter in `samples/` whose monolith, hybrid and `none` hosts pass the same payment tests.

## What comes after

| Release | Scope |
|---|---|
| 0.4 | Topology as configuration (`topology.yml`) and an extraction report that shows what would break if a module were split out, and Helm and Kubernetes generation. |
| 0.5 | Legacy adoption tooling: an adopt goal for the checklist, per-module configuration files and data-ownership checks. |
| Later | A Spring Modulith bridge, graph docs coloured by mode, an API compatibility gate, a local-development profile for hybrid setups and a Backstage catalog export and a Consul registrar SPI. |

## Native exceptions and restrictions

- AOT pre-generates class-based `ContractTransactionBoundary` and `ByValue` proxies, including possible frozen
  CGLIB wrappers, and registers JDK proxy hints. Concrete inner contract providers, including constructor arguments
  with inferred module ownership, are supported. Boundary providers from interface-returning factories remain a native
  limit; declare the concrete provider type (generated factory ownership can fail `TL0044`). `ByValue` uses declared
  interfaces at AOT runtime; a plain JVM can use a class proxy with the same contract behavior. Final handler providers
  still fail with `TL0029`. Rebuild after changing declared types or proxy chains.
- AOT and native hosts require `spring.cloud.refresh.enabled=false`; Spring Cloud settings cannot refresh.
- LoadBalancer service ids are fixed at build time through eager-load clients. Rebuild to change them.
- `topolith:verify` has no Gradle equivalent yet. Hand-written descriptors must match the compiled declaration.

The monolith JVM AOT payment suite passes with the generated test context. Native execution is validated in CI;
see the [build guide](native.md) for the commands and restrictions.

## Tested environments

Tests start the packaged monolith JAR and its extracted layout, and exercise split Gradle-style class and resource
directories and a restart-style child class loader. A real Gradle build, WAR packaging, a DevTools restart loader and
AspectJ load-time weaving are deferred. JVM AOT and native payment contract jobs are configured separately. Native
execution is validated in CI. With a hand-written Gradle descriptor in resources,
startup scans no module classes; ArchUnit still checks the build. Deferred integration fixtures also include MyBatis
registration failures, real persistence types in contract checks, resilience adapter failures and refresh without
Spring Cloud Commons, bulkhead validation, conflicting relaxed module IDs, client customizer ordering and nested tests.

## Not planned

- Changing the topology at runtime without a redeploy.
- In-JVM isolation of unmodified legacy services.
- A built-in saga engine.
