# 90 — Diagnostics, exceptions and glossary

This file defines 0.1 diagnostic meanings, the exception catalog and shared vocabulary.
Rules that raise a diagnostic refer to its stable code; meanings are never reused.

## Rules

### R-CAT-01 — Diagnostic catalog

Each diagnostic has the meaning and severity below; failures include an actionable fix. TL0012 is suppressed for a
violation in the frozen baseline. Implements INV-4, INV-9, INV-10, D-11, D-12, D-23, D-24 and D-25.

| Code | Meaning | Severity | Owning slice |
|---|---|---|---|
| TL0001 | A host has not declared a valid mode for a known module | failure | M1.3 |
| TL0002 | An internal or loopback module has no implementation JAR | failure | M1.3 |
| TL0003 | A module setting names an unknown module, contradicts the module's mode, or contradicts another setting. Uses: an external module has neither or both URL and service id; a Topolith client property conflicts with Boot's; a module that is neither internal nor loopback is exposed (D-44, D-76); `expose.enabled` is not a boolean; an `expose.*` key under `topolith.modules.<id>` names an unknown module; a host HTTP service group named like an external or loopback module holds an interface that is not that module's; a client customizer names a module that is neither external nor loopback (D-48); a `remote.http-interface` mapping is invalid (D-49); a loopback module sets a non-blank `remote.url` or `remote.service-id`, a user-set Boot `base-url` or `expose.enabled=false` (R-MODE-06), or a provider bean that is `@Primary` or whose class carries `@Priority` (D-84); a `loopback.*` key is set for a module that is not loopback, is unknown, or holds an invalid value (R-EXT-10); an `auth.*` key is set for a module that is neither external nor loopback, is unknown, or holds an invalid value, or `ModuleClients.authenticate` names such a module (R-EXT-13); a `remote.retry.*` or `remote.circuit-breaker.*` key is set for a module that is neither external nor loopback, is unknown, or holds an invalid value (`minimum-number-of-calls` above `sliding-window-size` or an explicit `max-backoff` below `initial-backoff` included), sets `remote.retry.max-attempts` above `1` or `remote.circuit-breaker.enabled=true` alongside `spring.cloud.circuitbreaker.http-services.enabled=true`, another source configures breaker `<id>`, a breaker named `<id>` already exists in `CircuitBreakerRegistry`, an active Resilience4j bulkhead provider is on the factory, or a host `@HttpServiceFallback` targets a module group (R-EXT-14, R-EXT-15) | failure | M1.5 (AC-EXT-11) |
| TL0004 | An internal or loopback module's required module is unavailable | failure | M1.3 |
| TL0005 | More than one provider supplies the same contract | failure | M1.5 |
| TL0006 | Duplicate module or API id, or module ids equal after removing dashes (D-273) | failure | AC-DESC-08 |
| TL0007 | A non-internal module owns a registered bean, auto-configuration, entity or repository | failure | M3.3 |
| TL0008 | Required module dependencies contain a cycle | failure | M1.1 |
| TL0009 | Service-id discovery needs a missing Cloud integration (`spring-cloud-starter-loadbalancer`) | failure | M2.2 (AC-EXT-06) |
| TL0010 | A refreshed mode or client wiring change (a URL/service-id switch, a loopback module's client settings, an `auth.*` key, or an external module's retry or circuit breaker turned on by refresh while Spring Cloud's global HTTP-service breaker is applied, D-106) needs a restart | warning | M2.6, M7.4 |
| TL0011 | Refreshed endpoint, retry or circuit-breaker settings are invalid or the client rebuild failed | warning | M2.6 |
| TL0012 | An internal class references another module's non-API class | failure | M3.3 |
| TL0013 | A module or API descriptor is malformed | failure | M1.5 |
| TL0014 | Cloud context classes are present without Topolith refresh integration | warning | M2.6 |
| TL0015 | The remote handshake endpoint is unavailable, inaccessible, unreadable or of an unsupported format | warning | M2.4 |
| TL0016 | A mode is declared for a module that is not on the classpath | failure | M1.3 |
| TL0017 | Module packages nest, or another module's API package lies under a module's package | failure | M1.3 |
| TL0018 | The host's auto-configuration or entity-scan packages overlap a module's package, or its component, servlet-component or configuration-properties scan covers an internal module, except the standalone module's own (D-60) | failure | M1.4 |
| TL0019 | An internal module's own DataSource, entity-manager, transaction-manager, Flyway, Liquibase or `AbstractJdbcConfiguration` bean is a default candidate and would replace the host's | failure | M1.4 |
| TL0020 | A module's migrations would not run exactly once: no runner or DataSource for its tool, both tools or several changelogs, a host migration location or changelog reaches them, a module with an R2DBC ConnectionFactory and scripts but no DataSource or runner of its own (D-134), a tracking table name is too long, or a module's Flyway script is at version 0 or lower | failure | M1.4 |
| TL0021 | An internal module's entity is managed by no entity-manager factory, or by several | failure | M1.4 |
| TL0022 | An internal module and its host API descriptor declare different contracts | failure | M1.5 |
| TL0023 | A host API descriptor's `api-version` major differs from its module's descriptor or remote provider | warning | M1.5 |
| TL0024 | A Spring Data repository or MyBatis mapper interface in an internal module's or the host's package has no registration. Fix: provide store infrastructure and a single host `SqlSessionFactory` for MyBatis, or register it with `@Enable<Store>Repositories` or `@MapperScan` on the package, or mark an interface left unregistered on purpose `@NoRepositoryBean`. With multiple Spring Data stores, annotate the aggregate for its store (for JDBC, `@Table`) or extend a store-specific repository interface so strict mode can assign it | failure | M1 gate (AC-MODE-30) |
| TL0025 | `topolith.standalone` is set while another module with a descriptor is `internal` | failure | M1 gate (AC-MODE-31) |
| TL0026 | An external or loopback module has no usable client: spring-web or Boot's HTTP service-client auto-configuration (`spring-boot-starter-restclient`) is missing, a provided contract cannot be loaded, or it carries no `@HttpExchange`; an exposed or loopback listed contract has an abstract method without an `@HttpExchange`-family annotation or its host lacks `requestMappingHandlerMapping`; or a loopback module has no plain-HTTP servlet web server listening on a port to call (a non-web application, a context that is not a `WebServerApplicationContext` such as a `@SpringBootTest` `MOCK` environment, `server.port=-1`, or a server that uses SSL by Boot's resolved setting) | failure | M2.1 (AC-EXT-26..28) |
| TL0027 | A contract's exceptions cannot cross HTTP: a contract method of an internal, loopback or external module names a checked exception outside its api packages, or one that is abstract, not public, lacks a public `(String)` or no-arg constructor, or carries a `@ResponseStatus` that is not 4xx or 5xx (D-116); a concrete exception class in its api packages is not public, lacks a public `(String)` or no-arg constructor, or carries a `@ResponseStatus` (direct, composed or inherited) that is not 4xx or 5xx; or a contract’s methods cannot be read. Raised in every topology, a monolith too | failure | M2.3 (AC-EXT-30) |
| TL0028 | A module is exposed (`topolith.modules.<id>.expose.enabled=true`) or `loopback` in a reactive (WebFlux) application, which has no exposure support (D-43, D-44, D-76); or `topolith.audiences.<a>.gateway.enabled=true` in a reactive host (D-140); or a listed audience an internal or loopback module declares in a reactive host (D-167) | failure | M2.4 (AC-EXT-11), M9.5 (AC-AUD-13) |
| TL0029 | A provider bean of an internal module that implements a provided contract is a `final` handler class (a `@Controller`, `@RestController` or `@RequestMapping` type), so the class proxy that carries the contract transaction boundary (D-47) and the call observation (D-89) cannot be made; it fails whether or not a transaction manager or an `ObservationRegistry` bean exists, and turning observation off does not avoid it; the fix is a non-final class; a `final` provider that is not a handler takes an interface proxy | failure | M2.4 (AC-EXT-16) |
| TL0030 | Malformed boundary baseline (including a malformed `table` line), copy outside the module descriptor's root, or an explicit table freeze against a baseline with `table-frozen` (D-58, D-63, D-262, D-287) | failure | M3.3 (AC-ARCH-16), M18.3 (AC-ARCH-53, AC-ARCH-61) |
| TL0031 | An internal module default-candidate bean makes an auto-configuration back off (D-60); make it a non-default candidate and use a qualifier, or move it to the host | failure | M3.3 (AC-ARCH-28) |
| TL0032 | A test class is in a loopback module's package or a subpackage, where D-81's caller rule would treat it as inside the module (D-85); move the test class out of the module's package | failure | M5 gate (AC-TEST-20) |
| TL0033 | More than one `ModuleCallObservationConvention` bean exists, so the call observation's convention is ambiguous; keep one (D-89) | failure | M6.2 (AC-EXT-47) |
| TL0034 | Context propagation is misconfigured: a `topolith.context.mdc-keys` entry is not letters, digits, `.`, `_` and `-` starting with a letter or digit, two entries are equal ignoring case, more than 16 are listed, a key is listed without SLF4J, or more than one `TenantContext` bean exists (D-90, D-91) | failure | M6.3 (AC-EXT-52) |
| TL0035 | An outgoing MDC value is over 1024 characters once percent-encoded or has an ISO control character, so it is not sent; the log names the key, never the value (D-90) | warning | M6.3 (AC-EXT-51) |
| TL0036 | A module has more than one outgoing-auth hook: two `ModuleClients.authenticate` beans, or one and an explicit `topolith.modules.<id>.auth.type`, at startup, or a customizer sets a default `Authorization` header on a module that has a hook; or, on a call, a hook changes an `Authorization` header an interceptor already set, which fails the call with a `TopolithException` (D-92) | failure | M6.4 (AC-EXT-55) |
| TL0037 | `auth.type=client-credentials` cannot be satisfied: Spring Security's OAuth2 client classes are missing, `auth.registration-id` is missing or names no registration in the `ClientRegistrationRepository`, or there is not exactly one `ClientRegistrationRepository` and one `OAuth2AuthorizedClientService` bean to build the hook's manager from, or more than one client-credentials `OAuth2AccessTokenResponseClient` bean (D-94, D-96) | failure | M6.4 (AC-EXT-56) |
| TL0038 | An outgoing tenant is over 1024 characters once percent-encoded or has an ISO control character, so the call fails before it is sent with a `TopolithException` (D-91) | failure | M6.3 (AC-EXT-51) |
| TL0039 | A request carrying `Topolith-Tenant` reached a non-audience module route (R-AUD-01) of a host with no `TenantContext` bean, so the provider answers 500 without running it and the caller receives the unspecified exception (D-98) | failure | M6.3 (AC-EXT-51) |
| TL0040 | A contract's idempotency declarations do not match or are invalid: for an internal, loopback or external module, the descriptor's `idempotent` set differs from the `@Idempotent` annotations on the loaded provided contracts (or an internal or loopback module's module and API descriptors declare different `idempotent` sets), a provided contract places `@Idempotent` on a `default` method or overloads a method name with conflicting `@Idempotent` annotations, or `@Idempotent` is placed on a separate `remote.http-interface` instead of the contract; rebuild the API and module artifacts with the processor or align the descriptor and keep `@Idempotent` on abstract contract methods or the contract interface with consistent overloads (D-100) | failure | M7.2 (AC-DESC-13) |
| TL0041 | Per-group retry or circuit breaker is configured (`topolith.modules.<id>.remote.retry.max-attempts` above `1` or `remote.circuit-breaker.enabled=true`) without the needed Spring Cloud resilience integration: `topolith-spring-cloud`'s resilience configuration is not on the classpath and active (missing or excluded), or `remote.circuit-breaker.enabled=true` does not have exactly one `CircuitBreakerFactory` bean of a supported implementation (in 0.1, `Resilience4JCircuitBreakerFactory`); add `topolith-spring-cloud` (and a single supported factory such as `spring-cloud-starter-circuitbreaker-resilience4j` for a circuit breaker) or turn the setting off (D-101, D-102, D-105) | failure | M7.3 (AC-EXT-67) |
| TL0042 | A Topolith auto-configuration that activates modules (`TopolithAutoConfiguration` and the `Jpa`, `JpaRepositories`, `JdbcRepositories`, `R2dbcRepositories`, `MongoRepositories`, `MyBatisRepositories`, `Flyway` and `Liquibase` `*ModulesAutoConfiguration` classes of `topolith-spring-boot`) is excluded, by `spring.autoconfigure.exclude`, `@SpringBootApplication(exclude)` or `@EnableAutoConfiguration(exclude)`, while the resolved topology has an `internal` or `loopback` module, so the module's beans would silently not load; remove the exclusion or set those modules to `none` or `external`. Excluding one that activates no module, such as the resilience configuration, is not checked (TL0041 covers it). A test slice that never includes Topolith's auto-configuration excludes nothing and is not checked (D-111) | failure | M8.2 (AC-MODE-55) |
| TL0043 | A host's `mybatis.mapper-locations` resolves to a resource owned by a module (under the module's package path, D-61), in every mode, or its `mybatis.type-aliases-package` or `mybatis.type-handlers-package` entry equals, contains or lies inside the package of a non-internal module (D-135), except the standalone module's own; the message names the location and the resource; narrow the location to the host's own XML, since a module's mapper XML lives beside its mapper interface (D-114) | failure | M8.2 (AC-MODE-61) |
| TL0044 | A module does not serve a contract it provides: an internal module has no bean, among the definitions it contributes, of a contract its declaration lists in `provides`; or a module that is internal and exposed, or loopback, has a provided contract method that no module route serves, such as an inferred contract implemented only by a non-handler `@Service`. The message names the module and contract, and the method when route coverage fails; declare the missing bean or provide the uncovered contract method from a module `@RestController` (D-110, D-126) | failure | M8.3 (AC-DESC-16, AC-EXT-82) |
| TL0045 | A by-value parity violation in `warn` mode; names the module, method or event type, argument, result or event, and JSON path without the value (D-119, D-189) | warning | M8.7 (AC-TEST-27) |
| TL0046 | A bearer reaches a non-audience module route (R-AUD-01) unauthenticated; configure the host as a resource server (D-121) | warning | M8.8 (AC-EXT-76) |
| TL0047 | Session relay has multiple registration or authorized-client repository beans; keep one of each (D-121) | failure | M8.8 (AC-EXT-75) |
| TL0048 | A Topolith-registered route clashes with an existing mapping (D-136), including when only path-variable names differ; or an audience remapping clashes (D-139) | failure | M8.6 (AC-EXT-81), M9.4 (AC-AUD-09) |
| TL0049 | An audience reaches a contract method (D-138) | failure | M9.3 (AC-AUD-02) |
| TL0050 | `@Audience` is misplaced or has an invalid name (D-138, D-148) | failure | M9.2 (AC-AUD-01, AC-AUD-03) |
| TL0051 | A mixed controller declares `@ExceptionHandler` (D-138) | warning | M9.3 (AC-AUD-05) |
| TL0052 | An audience configuration key has an invalid name, or a listed audience is not declared by any topology descriptor (D-139, D-148) | failure | M9.4 (AC-AUD-09) |
| TL0053 | A required audience path is missing, or an audience or gateway path is invalid or clashes, including a host route, other `RouterFunction` or SCG route under a served client prefix (D-139, D-140, D-149, D-151, D-168) | failure | M9.4, M9.5, M9 gate (AC-AUD-09, AC-AUD-12, AC-AUD-29) |
| TL0054 | A reserved audience source-path key is set (D-139) | failure | M9.4 (AC-AUD-09) |
| TL0055 | Gateway module configuration is stray (D-140) | failure | M9.5 (AC-AUD-12) |
| TL0056 | A gateway lacks its required dependencies: SCG Server MVC, `topolith-spring-cloud-gateway`, Boot's HTTP client support, a servlet web application (Spring MVC) or SCG Server MVC left enabled; a reactive host gets TL0028 instead (D-140, D-154) | failure | M9.5 (AC-AUD-13) |
| TL0057 | A gateway filter name cannot be resolved (D-141) | failure | M9.6 (AC-AUD-16) |
| TL0058 | A built-in filter that picks the request URL (`Uri`, `RequestHeaderToRequestUri`) is on a Topolith gateway route, in any placement (D-142, D-159, D-166) | failure | M9.7 (AC-AUD-17) |
| TL0059 | Security excludes `FORWARD` with an internal gateway target (D-142) | failure | M9.7 (AC-AUD-19) |
| TL0060 | Internal module descriptor audiences disagree with classes (D-143) | failure | M9.2 (AC-AUD-24) |
| TL0061 | An audience route lacks a `ModuleUnavailableException` handler (D-144) | warning | M9.3 (AC-AUD-05) |
| TL0062 | An internal gateway route reaches an audience handler that returns an asynchronous result (D-157); also logged when an internal target meets asynchronous processing at runtime and answers 502 | failure | M9.7 (AC-AUD-27) |
| TL0063 | AOT topology drift (D-170) | failure | M10.2, M10 gate (AC-AOT-02) |
| TL0064 | An AOT host lacks a generated listed `provides` set (D-171) | failure | M10.3 (AC-AOT-08) |
| TL0065 | An AOT build has Spring Cloud refresh enabled (D-170) | failure | M10.2 (AC-AOT-04) |
| TL0066 | Descriptor verify-goal mismatch (D-173) | failure | M10.5 (AC-BUILD-22), M11.2 (AC-BUILD-23) |
| TL0067 | An internal module's contract provider comes from an interface-returning factory, so AOT cannot pre-generate its boundary proxy (D-187); raised at native startup only, before the class proxy is created | failure | M10 gate (AC-AOT-17) |
| TL0068 | Misplaced or non-final `@TopolithEvent` (D-175, D-204) | failure | M11.2 (AC-EVT-03) |
| TL0069 | Listener on an undeclared module's event (D-175) | failure | M11.2 (AC-EVT-04) |
| TL0070 | Published event value does not round-trip as JSON; raised in a Spring TestContext (D-175, D-183, D-189) | failure | M11.2 (AC-EVT-05) |
| TL0071 | Cross-module listener lacks after-commit async (D-176) | failure | M11.2 (AC-EVT-08) |
| TL0072 | Crossing event lacks transport (D-120, D-182) | failure | M11.3 (AC-EVT-20) |
| TL0073 | Several transports without explicit selection (D-178) | failure | M11.3 (AC-EVT-19) |
| TL0074 | Host with a selected transport lacks durable delivery: an internal publisher without a registry-backed externalizer, or a subscription without a persistent registry (D-179, D-203) | failure | M11.4 (AC-EVT-26) |
| TL0075 | Host externalization configuration replaces Topolith's (D-179) | failure | M11.4 (AC-EVT-27) |
| TL0076 | Invalid in-memory transport use (D-182) | failure | M11.3 (AC-EVT-21) |
| TL0077 | Subscribed event has no inbound (D-182) | failure | M11.3 (AC-EVT-33) |
| TL0078 | The publisher's host does not externalize a listened event, or uses another broker per destination or destination (D-181, D-200) | warning | M11.6 (AC-VAL-16) |
| TL0079 | Event subscription needs a nonblank spring.application.name (D-193) | failure | M11.3 (AC-EVT-33) |
| TL0080 | Event transport cannot prepare its outbound destination (D-199) | failure | M11.5 (AC-EVT-28) |
| TL0081 | Report module unknown or implementation absent (D-211) | failure | M12.5 (AC-REP-04) |
| TL0082 | Report found a blocker under `topolith.report.fail-on=blocker` (D-211) | failure | M12.5 (AC-REP-05) |
| TL0083 | Report input unreadable or malformed, including a recorded SQL hit sidecar (D-225, D-229, D-240, D-263) | failure | M12 gate (AC-REP-22), M13.3 (AC-REP-27), M18.3 (AC-REP-37) |
| TL0084 | Recording coverage unavailable, including incomplete inventory (D-232, D-240) | failure | M13.5 (AC-TEST-47), M13.9 (AC-REP-33) |
| TL0085 | Invalid topology file or selection (D-243) | failure | M14.2 (AC-TOPO-04) |
| TL0086 | Known module missing from deployable (D-243) | failure | M14.3 (AC-TOPO-08) |
| TL0087 | Listed module lacks required descriptor (D-243) | failure | M14.3 (AC-TOPO-09) |
| TL0088 | Invalid deployable target for a module (D-243, D-246) | failure | M14.2 (AC-TOPO-05, AC-TOPO-19) |
| TL0089 | Internal module requires a none module (D-243) | failure | M14.3 (AC-TOPO-10) |
| TL0090 | Packaged configuration conflicts with topology (D-241, D-243, D-248) | failure | M14.4 (AC-TOPO-13) |
| TL0091 | Generated topology has an unexpected or ambiguous origin (D-247) | failure | M14 gate (AC-TOPO-16) |
| TL0092 | Invalid deployable name, Service name, selector or shared port (D-251, D-252) | failure | AC-TOPO-25 |
| TL0093 | Module config key outside `<id>.` or under a reserved prefix (D-257, D-265) | failure | AC-CONF-09 |
| TL0094 | Boot application config, including profiles, in a module descriptor root (D-257) | failure | AC-CONF-10 |
| TL0095 | Mode changed or active module config was never selected (D-266, D-272) | failure | AC-CONF-11 |
| TL0096 | Module ships configuration only outside its owned root (D-270) | failure | AC-CONF-01 |
| TL0097 | Adopt module or contract package absent or ambiguous (D-258) | failure | M17.3 (AC-ADOPT-04) |
| TL0098 | Adopt apply target already exists (D-258) | failure | M17.3 (AC-ADOPT-14) |
| TL0099 | Adopt step is `TODO` under `fail-on=todo` (D-258) | failure | M17.3 (AC-ADOPT-05) |
| TL0100 | Test statement touches a table owned by another module under `fail`, with no frozen pair (D-260, D-262) | failure | M18.2 (AC-ARCH-39..41) |
| TL0101 | Test statement cannot be parsed under `fail` with `topolith.test.data-ownership.unparsed=fail` (D-261) | failure | M18.2 (AC-ARCH-46) |
| TL0102 | Two modules claim the same table identity on one `DataSource`, naming both claims and sources (D-283, D-288) | failure | M18.2 (AC-ARCH-54) |

TL0085 through TL0089 are the R-TOPO-03 build checks. TL0085 covers unreadable/malformed YAML, unsupported version,
unknown keys, duplicate mapping keys, invalid schema/values and an absent selected deployable. TL0087 covers both
an entirely unknown id and an internal/loopback entry without a module descriptor; TL0016/TL0002 remain the runtime
codes for those conditions. A TL0088 repair makes the module internal and exposed in a `service:` target,
or internal in a report target (D-246). Each message names the file, deployable/module where applicable and a fix.
TL0090 names the generated key, both values and both origins for a packaged conflict, including
`defaultProperties` (R-TOPO-04). It allows equal values and leaves outside overrides in Boot's precedence order.
TL0091 names all origins when any copy comes from a foreign jar or multiple eligible copies exist. Keep one
generated topology on the host's class path. Missing modes without a generated resource retain startup TL0001
(R-MODE-01).

TL0092 names the selected deployable, invalid value and naming rule for an opt-in Kubernetes output (R-TOPO-05).
For a shared Service port mismatch it names the service id and every deployable and its resolved port.

TL0093 names the module configuration file, the offending key and where to move it in the runner's or host's
configuration. It covers keys outside `<id>.` and the reserved top-level prefixes `spring`, `server`, `management`,
`logging`, `debug`, `trace` and `topolith`. Module ids may match a reserved prefix. `server.port` still fails for the
module `server` (R-CONF-01).

TL0094 names the resource in a module's descriptor root and its target module configuration file, such as
`config/modules/<id>.yml`. It covers root `application.*` and `application-<profile>.*` files and `config/application*`
files including `config/application-<profile>*`, in every mode (R-CONF-01). It exempts the known code-source root of
`SpringApplication.getMainApplicationClass()` and the roots of class-valued sources from
`SpringApplication.getAllSources()` with `@SpringBootConfiguration` in their type hierarchy (D-269).

TL0095 applies only to modules that ship a base file or any profile variant in `.properties`, `.yml` or `.yaml`
under `config/modules/<id>*` in their configuration root. AOT startup uses the snapshot's record of whether
the module ships such a resource (R-AOT-02). TL0095 names the module, its mode at file selection and its mode at
context refresh. A mode absent at selection and supplied at refresh is a mismatch. If no selection ran and the
module is active at refresh, the selection mode is `<not selected>` (R-CONF-01, D-266, D-272).

TL0096 names a known module, its expected configuration root and the matching files found outside it when the
module has no owned candidate. The check applies in every mode (R-CONF-01, D-270).

TL0097 names the requested module id or contract package and every candidate found: the root package's `api`
subpackages when `-Dtopolith.adopt.api` is unset, or the package that holds no class. Pass `-Dtopolith.adopt.api` or
fix `-Dtopolith.module` (R-ADOPT-01).

TL0098 names the first existing apply target file and leaves the tree unchanged. Remove or rename the file, or
leave the step to the report (R-ADOPT-03).

TL0099 names each step still `TODO` under `-Dtopolith.adopt.fail-on=todo`, with the section of the report that lists
its findings (R-ADOPT-01, R-ADOPT-02).

TL0083 fails on unreadable classes or migrations under `fail-on=blocker`, and on an unreadable or malformed recorded
file under either fail-on setting (R-REP-03, D-229). Malformed recording ownership includes duplicate participant ids,
competing class-file claims and class-owned attributed/late starts in context audits. Counters that cannot reconcile
also fail with TL0083, even alongside an inventory mismatch (D-240).

TL0084 fails recording setup/verification for missing required infrastructure, invalid configuration/token,
conflicting or unresolved ownership, missing claimed ancestry or outstanding work at the deadline. Identified
fixture/autonomous activity and known late starts alone are counted, not failures; no active-test-count inference
is allowed. Requested missing/foreign/incomplete/unfinalized run evidence fails report ingestion under both fail-on
settings (R-TEST-07, R-REP-03, D-232). Missing or extra expected-class inventory members in otherwise well-formed
evidence are TL0084 with the fix to rerun the recording, including alongside foreign/open class evidence or unresolved
audit gaps (D-240). Persist diagnostics before failing verification, never fail the observed
business call. Unreadable/malformed files remain TL0083; this is one failure severity, not a warning (INV-10).
M13.5 adds the `TopolithCode` constant and catalog-count test with AC-TEST-47; M13.4 registers the meaning only.

TL0075 rejects a host-defined `EventExternalizationConfiguration` unless it composes Topolith's configuration.
TL0076 rejects selecting the in-memory transport outside a test or with an `external` crossing, including in a test.

The owning slice names the slice that owns the code's acceptance criterion, not the first slice that raises it. M1.3
raises TL0007 early, only when a host's component scan covers a non-internal module's package (AC-MODE-24); M1.4 also
raises it for a non-internal module's entity or repository that a host registers (AC-MODE-11); M3.3 generalises the
check, including servlet-component and configuration-properties scans and artifact registration resources. M1.4 owns
TL0018 for auto-configuration and entity scans; M3.3 owns its component, servlet-component and configuration-properties
scan cases (D-60). A host migration location or changelog that reaches a non-internal module's scripts is TL0020 in every mode (AC-MODE-27). A known module is one with a module or API descriptor. TL0002 also covers an `internal` or
`loopback` mode for an id with no module descriptor. M5.3 raises TL0002, TL0003, TL0004, TL0010, TL0026 and
TL0028 for a loopback module (AC-MODE-39, AC-MODE-42, AC-MODE-44, AC-MODE-45, AC-MODE-47, AC-MODE-51) and M5.4 raises
TL0003 for `loopback.*` keys (AC-EXT-39). M6.2 raises TL0029 with no transaction manager and no
`ObservationRegistry` bean too (AC-EXT-46), and M6.4 raises TL0003 for `auth.*` keys and TL0010 for their refresh
(AC-EXT-56). M7.2 raises TL0013 for malformed `idempotent` entries and misplaced `@Idempotent` declarations (AC-DESC-11,
AC-DESC-12), M7.3 raises TL0003 for `remote.retry.*` and `remote.circuit-breaker.*` keys (AC-EXT-67), and M7.4 raises
TL0010 and TL0011 for their refresh (AC-EXT-68). M8 adds uses without new meanings: M8.2 raises TL0003 for
`external` or `loopback` on a module without api packages (AC-MODE-62, D-115), M8.3 raises TL0005 for two beans of a
contract a module declaration lists and TL0020 for a module with several DataSources of its own and no runner
(AC-DESC-16, AC-MODE-57, D-110, D-112), M8.4 raises TL0024 for a mapper with several host `SqlSessionFactory` beans
(AC-MODE-58, D-113), M8.6 raises TL0026 and TL0048 for the routes Topolith registers for listed contracts
(AC-EXT-81, D-125, D-136), and M8.8 raises TL0034 and TL0035 for `ContextCarrier` names and values (AC-EXT-78, D-122).
The new codes D-110, D-111, D-114, D-119 and D-121 (two) need are added to the table, with their `TopolithCode`
constants, by the slices that raise them (INV-10); their acceptance criteria name them.

Diagnostic criteria are AC-MODE-02, AC-MODE-05, AC-MODE-08, AC-MODE-21 through AC-MODE-24, AC-MODE-11, AC-MODE-25 through AC-MODE-28, AC-MODE-30, AC-MODE-31, AC-DESC-08,
AC-DESC-10 through AC-DESC-13, AC-VAL-01 through AC-VAL-05, AC-VAL-14, AC-ARCH-09, AC-ARCH-11, AC-EXT-06, AC-MODE-13, AC-MODE-18, AC-EXT-22 through
AC-EXT-24, AC-EXT-30, AC-VAL-10 through AC-VAL-12, AC-MODE-39, AC-MODE-42, AC-MODE-44, AC-MODE-45,
AC-MODE-47, AC-MODE-51, AC-EXT-39, AC-EXT-46, AC-EXT-47, AC-EXT-51, AC-EXT-52, AC-EXT-55, AC-EXT-56, AC-EXT-67,
AC-EXT-68, AC-MODE-55, AC-MODE-57, AC-MODE-58, AC-MODE-61, AC-MODE-62, AC-DESC-16, AC-EXT-71, AC-EXT-76, AC-EXT-78,
AC-EXT-81, AC-EXT-82, AC-TEST-27, AC-AUD-01, AC-AUD-02, AC-AUD-03, AC-AUD-05, AC-AUD-09, AC-AUD-12, AC-AUD-13,
AC-AUD-16, AC-AUD-17, AC-AUD-19, AC-AUD-24, AC-AUD-27, AC-AOT-02, AC-AOT-04, AC-AOT-08, AC-AOT-17,
AC-BUILD-22, AC-BUILD-23, AC-TOPO-04, AC-TOPO-05, AC-TOPO-08 through AC-TOPO-10 and AC-TOPO-13.

**TL0020 — Flyway baseline.** For Topolith-managed Flyway migrations, give every versioned script a version above 0,
such as `V0.1__init.sql`. Check the module's history table before renaming an existing migration. Repeatables are
unaffected.

### R-CAT-02 — Exception catalog

`io.github.rey5137.topolith.contract.ModuleUnavailableException` (in `topolith-core`, final, unchecked) means the
module named by `moduleId()` could not be reached; it is a declared exception of every contract (D-43). Declared
exceptions preserve their type across HTTP, per R-EXT-04. `TopolithException` carries `TLnnnn`-coded topology and configuration failures (D-28);
it is outside INV-6's contract exceptions, and `ModuleUnavailableException` does not extend it. Implements INV-6.

Exception criteria are AC-EXT-09, AC-EXT-10, AC-EXT-29 and AC-EXT-32.

### R-CAT-03 — Vocabulary

Use these terms in descriptors, configuration and diagnostics. Implements P-1 and P-3.

| Term | Meaning |
|---|---|
| Module | A business unit identified by metadata and an id. |
| Contract | An API type a module provides for calls by another module. |
| Host | A Spring Boot application that chooses module modes. |
| Internal | Mode that runs a module's implementation in the host. |
| External | Mode that calls a module through a remote client. |
| None | Mode that does not activate a module or its client. |
| Loopback | Mode that runs a module's implementation in the host and calls its contracts over HTTP on the host's own server. |
| Active for `requires` | An internal or loopback module; external dependencies are satisfied by the remote service. |
| Required dependency | A module that an active module needs through `requires`. |
| Optional dependency | A declared dependency whose absence does not make the graph invalid. |
| Restart pending | Configuration requests wiring or a mode different from the running topology. |
| Call observation | The one `topolith.module.call` Micrometer Observation of a contract call, on the caller's side. |
| Caller module | The module whose package holds the code making a contract call; `_host` for host code. |
| Propagated context | The listed MDC values and the tenant a loopback or external call carries to its provider. |
| Outgoing-auth hook | The one interceptor that sets an external or loopback module's call credentials. |
| Token relay | The default hook: sends the calling thread's bearer token as the call's `Authorization`. |
| Idempotent call | A call to an abstract contract method explicitly declared `@Idempotent` (recorded in `idempotent`) or, when `remote.retry.safe-methods-idempotent=true`, using a safe HTTP method (`GET`, `HEAD`, `OPTIONS`, `TRACE`). |

- AC-CAT-01 (M4.3): The configuration reference uses these mode and restart-pending meanings.
- AC-CAT-02 (M8.11): The configuration reference uses the loopback meaning.
