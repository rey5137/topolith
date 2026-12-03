# AOT and native builds

Topolith records the host topology during Spring AOT processing and generates the metadata a native image needs.
The monolith sample has opt-in `aot` and `native` Maven profiles; the default JVM build is unchanged.

## Build and test the monolith

Use JDK 21 or later for JVM AOT processing. From the repository root, run:

```shell
./mvnw -B -ntp -pl samples/hosts/monolith -am -Paot clean verify \
  -Dtest=MonolithPaymentTest -Dsurefire.failIfNoSpecifiedTests=false -Dsurefire.timeout=300
```

The `aot` profile runs Spring Boot's `process-aot` and `process-test-aot`, then runs `MonolithPaymentTest` with
`spring.aot.enabled=true`. It compiles only that test class so AOT processing sees the same suite that executes.
`clean` removes test classes from previous builds, and `-am` builds dependencies from this checkout.

The suite inherits the internal payment contracts from the `payment-tests` artifact, including the by-value test
proxy. The other monolith tests are outside this AOT contract run: `MonolithMockPaymentTest` and
`MonolithMockBreakerTest` use mock overrides; `MonolithLoopbackPaymentTest`, `MonolithLoopbackRetryTest`,
`MonolithLoopbackFaultTest` and `MonolithBreakerPaymentTest` exercise other placements or resilience configurations;
`HostBuildAc09Test` tests packaged layouts. Their normal JVM coverage remains in the default build. Tests using
`@MockitoBean` or dynamic test properties are not added to this AOT suite.

For native builds, use GraalVM Community Edition JDK 25 with `native-image`, and at least 7 GB of runner memory:

```shell
./mvnw -B -ntp -pl samples/hosts/monolith -am -Paot,native clean verify \
  -Dtest=MonolithPaymentTest -Dsurefire.failIfNoSpecifiedTests=false -Dsurefire.timeout=300
```

The `native` profile pins the Native Build Tools plugin, builds the application with `compile-no-fork`, and runs
JUnit with the `test` goal in a native test image. This executes the payment contracts in a binary. The build caps
image-builder heap at `-J-Xmx4500m`. CI has separate `aot-jvm` (Temurin 21) and `native` (GraalVM CE 25) jobs, with
45-minute limits; the public Ubuntu runner provides 16 GB of RAM.

Per-module Flyway and Liquibase runners use generated static factories. The snapshot records module ids and
DataSource or host runner bean names; connection settings, migration resources and ownership checks (TL0020) are
resolved at runtime. A `none` module registers no runner. Migration ownership roots follow the runtime artifacts,
including when their locations differ from the build environment.

In a native image, each Topolith-managed module Flyway lists its migration resources through Spring's resource
resolver, since Flyway's classpath scanner cannot enumerate native `resource:` URLs. JVM runners keep Flyway's
default scanner. A host Flyway's custom resource provider stays on the host; module runners use their own fixed
locations and provider, following the module settings allow-list.
The runtime TL0020 Liquibase ownership check also uses Spring's accessor in a native image, so `includeAll`
enumerates the same resources as the module's SpringLiquibase runner. Module migration inventory already uses
Spring's resolver, both during AOT registration and in runtime validation and changelog selection.

The JVM AOT payment suite passes with the generated test context, including audience security matchers.
Native execution remains a CI-only check.

## Record the topology before building

An AOT build records each module's mode, exposure, listed audiences and external LoadBalancer service id. It also
records the settings that decide generated wiring: each audience's `path` (`topolith.audiences.<name>.path`), which
audiences set `gateway.enabled`, each served module's gateway client prefix (from `gateway.path` or
`gateway.modules.<id>.path`), and each external or loopback module's `remote.http-interface` mappings. Adding or
removing an audience counts as a change too. A `none` module records only its mode and contributes no beans or runtime
hints. At startup, Topolith compares these runtime settings with the snapshot; at JVM AOT startup it also compares the
content of each active module's descriptors on the classpath, such as `api-version`, so a swapped API JAR or a second,
differing copy of a descriptor is caught. Drift fails startup with `TL0063`; rebuild the host when changing the
recorded topology. Native startup uses only the generated descriptor snapshot. Both JVM AOT and
native startup check runtime mode settings individually, then restore modes from the recorded topology without
reflectively binding module mode objects. Runtime mode settings must still be present and match the recorded values.

Endpoint URLs, timeouts, retry and circuit-breaker settings can be selected at startup within the recorded wiring.
They cannot refresh in a running AOT or native host. Disable Spring Cloud refresh before processing:

<!-- snippet: samples/hosts/monolith/src/aot/resources/application.properties#aot-refresh-off -->
```properties
spring.cloud.refresh.enabled=false
```

Leaving refresh enabled fails the AOT build with `TL0065`. The sample's `aot` profile adds the file above to its
resources. LoadBalancer service ids must be fixed at build time: AOT processing configures eager-load clients for
the recorded ids. A different service id requires rebuilding the host, rather than runtime discovery of new clients.

## Generated sets and hints

AOT processing generates the listed `provides` sets from compiled module declarations. A native host consumes these
sets without reading `package-info.class` resources. A module that lacks the generated set fails with `TL0064`;
compile its declaration with `topolith-processor` and rebuild.

Runtime hints cover descriptor resources, JDK contract proxies, Spring HTTP service clients, Resilience4j reflected
fields, Jackson contract payloads, declared exceptions and ProblemDetail translation, and the Topolith actuator
endpoint. These hints follow the resolved topology: a `none` module contributes none. Static registrars also retain
the types used in class-presence checks, including SLF4J MDC, optional Spring integrations and the Spring test
helpers, when present on the build classpath. Those type-only hints keep native activation checks consistent with
JVM checks; they do not activate a module or register reflective access to its members.

## Verify descriptors

The Maven `topolith:verify` goal compares descriptors with compiled module declarations and bytecode.
Configure an execution of
`io.github.rey5137:topolith-maven-plugin` at the same version as the Topolith dependencies in the module build;
its `verify` goal defaults to Maven's `verify` phase. In that configured project, after compiling, invoke:

```shell
./mvnw -B -ntp compile topolith:verify
```

A mismatch fails with `TL0066` and names the descriptor field to rebuild. A `publishes` entry that is not a record or
final class fails with `TL0068`. This matters for hand-written descriptors
as well as generated ones. There is no Gradle verify goal yet.

## Native exceptions

Spring AOT pre-generates class-based `ContractTransactionBoundary` and `ByValue` proxies, including the outer
wrappers frozen CGLIB proxies may need, and registers JDK proxy interface hints. Non-final class-based contract
providers are supported without runtime CGLIB generation. An unfrozen existing proxy receives advisors directly;
an extra pre-generated wrapper is harmless.

Concrete inner contract providers, including constructor arguments with inferred module ownership, are supported.
AOT predicts their boundary proxy from Spring's supplied bean type without looking up an inner bean by name.

Boundary providers from interface-returning factories remain a native limit. Their concrete final/handler status
is unknown during AOT, and generated definitions can lose the factory's module ownership and fail with `TL0044`.
When such a provider would need the boundary's class proxy, the native image fails at startup with `TL0067` naming
the bean, rather than with Spring's CGLIB runtime-enhancement error. Declare the concrete provider type and rebuild.
A JVM AOT host is unaffected: it still creates the class proxy at runtime. The boundary's JVM registration, ordering
and runtime proxy policy are unchanged.

`ByValue` uses the declared interfaces at AOT runtime for an interface-returning factory without an existing Spring
proxy. A plain JVM may use a class proxy from the concrete factory result; callers use the contract interface and
get the same contract behavior (the parity rule: a contract behaves the same in every mode). Final handler providers still fail with `TL0029`; make them non-final.
Rebuild after changing declared types or proxy chains. A `none` module contributes no contract proxy or hint.
A misconfiguration such as an external module with `expose`, or a loopback module with `expose=false`, is reported
as `TL0063` by an AOT or native host and as `TL0003` by a JVM host.

Persistence: JPA with Flyway or Liquibase is native-tested through the payment contract suite. Topolith registers no
hints for MyBatis mapper proxies or for Mongo and R2DBC repositories; they are unverified on native.

See the [roadmap](roadmap.md) for other native restrictions and [diagnostics](diagnostics.md) for AOT diagnostics.

The exposed module handshake, `GET /<id>/.topolith/handshake`, reports `apiVersion` and externalized events
with the broker family per destination. It discloses event types, destinations and broker families; edge gateways
should not route `/*/.topolith/**`. An events-only listener also checks its publisher through `remote.*`.
