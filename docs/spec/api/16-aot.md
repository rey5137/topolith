# 16 — Native images and AOT

This file specifies recorded AOT topology, drift validation, generated descriptor data and native runtime hints.
The Maven verification goal is specified in `delivery/61-build-release.md`; native exceptions are listed in
`delivery/62-roadmap.md`, and diagnostic meanings are in `reference/90-catalog.md`.

## Rules

### R-AOT-01 — Recorded topology and drift

Topolith's `BeanFactoryInitializationAotProcessor` writes each module's resolved mode, `expose` set and listed
audiences into generated code. It also records each external module's `service-id`, and every other value it uses to
decide imports or write generated bean definitions (D-188): each configured audience's source path, which audiences
have `gateway.enabled`, the served `(module, client prefix)` gateway pairs, and each external or loopback module's
`remote.http-interface` mappings. With AOT enabled, startup resolves the same keys from the runtime environment and
compares them with the recorded values. On JVM AOT, module configuration selection validates live module ids,
then checks the current configuration roots of recorded modules and the active `requires` edges. A cycle fails
selection with TL0008. Both JVM AOT and native refresh validate recorded descriptor identity, including TL0017,
before comparing file-selection and activation modes. The startup order for module configuration is defined by
R-CONF-01. A difference from the recorded topology fails with TL0063, naming the module or audience and both
values. AOT startup reports TL0063 for an external module with `expose` or a loopback module with `expose=false`.
A plain JVM host reports TL0003 for these cases.
For a `none` module, `RecordedTopology` records its `none` mode, descriptor content, import owners (D-186), and
whether its configuration root contains a module configuration resource (R-AOT-02). The module contributes no
eager-load client, gateway pair, mapping, module bean or activation at build time or runtime (INV-2). An audience's
path is host-wide configuration, recorded even when only `none` modules declare the audience.
Implements INV-9, D-170 and D-188.

Endpoints (`url`), timeouts and resilience settings remain runtime settings, read at startup rather than fixed by the
AOT topology. Audience paths, gateway enablement and client prefixes, and `remote.http-interface` mappings are fixed at
build time. Generated code keeps the HTTP service group of each external or loopback module's client definition, so
TL0007 tells that client from a bean the module declares as it does on the JVM: a mapped interface inside the module's
own package starts, and any other bean the module declares there still fails. Spring Cloud imposes two AOT
restrictions:

- `spring.cloud.refresh.enabled=false` is required: `RefreshScope` cannot be generated ahead of time, including
  Resilience4J's refresh-scoped registry. If refresh is enabled, Topolith's AOT processor fails the build with TL0065,
  naming `spring.cloud.refresh.enabled`. An AOT host never refreshes these settings; the refresh behavior in
  `api/12-external.md` does not apply.
- The processor adds each external module's `service-id` to `spring.cloud.loadbalancer.eager-load.clients` at build
  time so Spring Cloud LoadBalancer can generate its child context. The ids are recorded with the topology, and the
  startup drift check covers them. Service ids cannot change at runtime under AOT.

- AC-AOT-01 (M10.2, M10 gate): AOT processing records every module's resolved mode and, for non-`none` modules, its
  `expose` set and listed audiences, plus each external module's `service-id`, each audience's source path, the
  gateway-enabled audiences with their served client prefixes, and each external or loopback module's
  `remote.http-interface` mappings; both JVM AOT and native startup compare the corresponding runtime values.
- AC-AOT-02 (M10.2, M10 gate): Changing a recorded mode, `expose` set, listed audience set, external `service-id`,
  audience path or audience set, `gateway.enabled`, served gateway client prefix or `remote.http-interface` mapping
  fails AOT startup with TL0063 naming the module or audience, the recorded value and the runtime value; on a JVM AOT
  host, so does a non-`none` module whose runtime module or API descriptor content (such as `api-version`) differs
  from the snapshot. A second live module descriptor with the same id, even if identical, fails with TL0006 naming
  both origins (AC-DESC-08). Duplicate recorded module descriptors fail with TL0006 even when the native startup
  mode also differs from the recorded mode. On any AOT host, a contract name that the boundary resolves for a
  provider bean and that does not load fails startup with TL0063 naming the bean and the contract. A plain JVM
  skips the check, and a bean class from the bootstrap class loader is excluded from drift detection. Unchanged
  topology starts, including a `remote.http-interface` mapping to an interface inside the external module's own
  package; a bean that module declares still fails AOT startup with TL0007.
  A mode mismatch between module configuration selection and activation fails first with TL0095 (AC-CONF-11).
  If a descriptor change creates a `requires` cycle among active modules on JVM AOT, selection fails with TL0008.
  A recorded module with configuration only in a foreign root fails selection with TL0096 (AC-CONF-01).
- AC-AOT-03 (M10.2): Runtime endpoint, timeout and resilience settings may differ from their build-time values without
  topology drift and take effect at startup; an AOT host does not refresh them afterward.
- AC-AOT-04 (M10.2): An AOT build with Spring Cloud refresh enabled fails with TL0065 naming
  `spring.cloud.refresh.enabled`; setting it to `false` permits AOT processing.
- AC-AOT-05 (M10.2): AOT processing adds every external module's `service-id` to
  `spring.cloud.loadbalancer.eager-load.clients`, retaining host-listed clients; those module ids are recorded and
  checked for drift, and the generated LoadBalancer child contexts can serve their calls.
- AC-AOT-06 (M10.2): A `none` module records its mode and descriptor metadata. It adds no eager-load client,
  recorded `expose` set or `service-id`, even with leftover module settings, and contributes no module bean or
  activation in the generated AOT host or at runtime.

### R-AOT-02 — Generated sets and runtime hints

Under AOT, D-128's listed `provides` set and each descriptor's content are written into generated code. A native host
never reads `package-info.class`. An AOT host with a hand-written descriptor and no generated listed set fails the
build with TL0064 naming the module, rather than dropping the listed-contract checks at runtime. Implements D-171.

Class-only audience declaration checks (including TL0050 and TL0060) run during AOT processing, independently of
active handler beans; generated hosts retain the handler and route checks at runtime without scanning module
classes. Contract-exception validation likewise runs against the fixed topology before recording it, without an API
class scan at AOT runtime. The optional JPA entity check records internal modules' entity names at build time and
uses those names to check the runtime entity-manager factories, retaining TL0007 and TL0021. Implements D-186.

On a JVM AOT host, the runtime content of each non-`none` module's module and API descriptors is compared with the
generated snapshot; any difference, such as a swapped API JAR with another `api-version`, `provides` or `idempotent`
set, fails startup with TL0063 rather than running on the recorded content. A native image has only the snapshot, so
descriptor content is fixed at build time there. Implements D-188.

A `RuntimeHintsRegistrar` registers the following for every module whose mode is not `none` (D-172):

- descriptor resources, retained for the actuator even though descriptor content is generated;
- module migration resources under `db/modules/<id>/**`, including Flyway scripts and Liquibase changelogs;
- JDK proxies for the by-value proxy; Spring's HTTP service registry already hints external client proxies because
  Topolith's registrar runs at build time;
- each contract type and each mapped `remote.http-interface` interface, with every interface it extends, for
  reflection and public-method invocation, since contracts are loaded by name and JDK proxies forward to their
  targets with `Method.invoke`;
- public-method invocation on `RestClient.Builder` when a module is external or loopback, for the client customizer
  guard's forwarding proxy;
- the members read reflectively by `Resilience4jAdapter` for TL0003: `AbstractCircuitBreakerFactory.getConfigurations`
  and `Resilience4JCircuitBreakerFactory.circuitBreakerCustomizers`; omitting them causes native startup to fail with
  TL0041;
- Jackson binding for contract and event types;
- declared exceptions and ProblemDetail mapping;
- actuator payload types.

A `none` module contributes no hint (INV-2), checked against the generated hint files. External modules need hints too.

`TopologyAotProcessor` records whether each module with a descriptor ships any `config/modules/<id>*` resource in
its configuration root, in every build-time mode. A base or profile variant in `.properties`, `.yml` or `.yaml` counts,
including variants for inactive profiles. AOT startup uses this record to decide whether to compare the mode at
file selection with the activation mode under R-CONF-01 (AC-CONF-07, AC-CONF-11).

For build-time `internal` and `loopback` modules, the processor records the full candidate inventory and registers
native resource hints for those candidates through `TopologyRuntimeHints`. This includes inactive profile variants,
so a newly selected variant can trigger drift at runtime (AC-CONF-08). The native inventory records a digest of each
candidate from the module's configuration root, including `.yaml` from an executable JAR's classes root (D-271).
The processor writes the inventory manifest to
`META-INF/native-image/io.github.rey5137/topolith/aot-module-configuration`. The environment post-processor reads
it before context refresh on JVM AOT and native startup. Spring Boot's Maven test AOT goal copies only generated
resources under `META-INF/native-image/**` onto the test classpath, so the manifest lives there for Spring AOT tests
as well (D-268).

A contract provider bean from a factory declared to return an interface gets no pre-generated boundary proxy
(D-187): its concrete class is unknown at build time. A native image cannot generate that class proxy at runtime, so
startup fails with TL0067 naming the bean before the proxy is created. A plain JVM and a JVM AOT host keep creating
the class proxy at runtime. AOT processing cannot tell a native build from a JVM AOT build, so the check runs at
native startup rather than at build time.

Native support covers the servlet stack, optional `topolith-spring-cloud`, audiences and events. CI builds
`samples/hosts/monolith` with GraalVM's `native-maven-plugin` and runs the payment contract suite against the binary.
A JVM job runs the same suite with `spring.aot.enabled=true`. The native CI runner has at least 7 GB of memory.
Every native exception is documented in `delivery/62-roadmap.md`, including the refresh and service-id restrictions
in R-AOT-01. Implements D-174; user documentation and the changelog are covered by R-BUILD-05 and R-BUILD-06.

- AC-AOT-07 (M10.3): AOT generates the listed `provides` set and descriptor content; native runtime uses them without
  reading `package-info.class`, while retaining the listed-contract validation and ownership behavior of D-128.
  Audience and contract-exception validation run at build time without runtime class scanning; JPA entity ownership
  uses generated entity names against runtime factories.
- AC-AOT-08 (M10.3): An AOT build using a hand-written descriptor without a generated listed set fails with TL0064
  naming the module.
- AC-AOT-09 (M10.4, M10 gate): Every non-`none` module, including an external module, has descriptor resource hints
  for actuator access, module migration resource hints and JDK proxy hints for by-value contracts; external HTTP
  client proxy hints are present through Spring's build-time HTTP service registration. Each such module's contract
  types and mapped `remote.http-interface` interfaces, with the interfaces they extend, are registered for
  public-method invocation, and so is `RestClient.Builder` when a module is external or loopback; a host whose only
  active modules are internal gets no `RestClient.Builder` invocation hint.
- AC-AOT-10 (M10.4): Generated hints include `AbstractCircuitBreakerFactory.getConfigurations` and
  `Resilience4JCircuitBreakerFactory.circuitBreakerCustomizers`, so native resilience validation does not fail with
  TL0041 for missing reflective access.
- AC-AOT-11 (M10.4): Generated hints cover Jackson binding for contract types.
- AC-AOT-12 (M10.4): Generated hints cover declared exceptions and their ProblemDetail mapping.
- AC-AOT-13 (M10.4): Generated hints cover actuator payload types.
- AC-AOT-14 (M10.4): Generated hint files contain no contribution from a `none` module.
- AC-AOT-15 (M10.6): CI runs the payment contract suite against both the native monolith binary, built with GraalVM's
  `native-maven-plugin`, and the JVM monolith with `spring.aot.enabled=true`; the native runner has at least 7 GB of
  memory, and native exceptions are documented in the roadmap.
- AC-AOT-16 (M11.2): Generated hints cover Jackson binding for event types. Covered by
  `EventRuntimeHintsTest.ac_aot_16_*` and `ac_evt_06_ac_aot_16_*` (active placements, API-only, `none`,
  recorded metadata).
- AC-AOT-17 (M10 gate): In a native image, an internal or loopback module's contract provider bean whose factory is
  declared to return an interface, and which would take the boundary's class proxy, fails startup with TL0067 naming
  the bean before the proxy is created; a concrete factory type starts, and a plain JVM or JVM AOT host keeps the
  runtime class proxy. A `none` module's bean is never checked.
