# Diagnostic codes

Every topology or configuration problem carries a stable `TLnnnn` code and a fix-it message. A code's meaning is never
reused. A **failure** stops startup (or, for the boundary codes, fails the check); a **warning** is logged and the host
keeps running.

## Startup topology

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0001` | A host has not declared a valid mode for a known module. | failure | Set `topolith.modules.<id>.mode` to `internal`, `external`, `loopback` or `none`. |
| `TL0002` | An internal module has no implementation JAR (also an `internal` mode for an id with no module descriptor). | failure | Add the `<id>-module` JAR, or choose `external` or `none`. |
| `TL0003` | A module setting names an unknown module, contradicts the module's mode, or contradicts another setting: an external module with neither or both `remote.url` and `remote.service-id`; a Topolith client property that conflicts with Boot's; a module that is not internal being exposed; `expose.enabled` not a boolean; an invalid `remote.http-interface` mapping; a client customizer for a module that is not external; an `expose.*` key under an unknown module; a host HTTP service group named like an external module that holds another module's interface. | failure | Fix the named setting so exactly one endpoint is set and the setting matches the mode. |
| `TL0004` | An internal module's required module is unavailable. | failure | Make the required module `internal` or `external`, or remove the requirement. |
| `TL0005` | More than one provider supplies the same contract. | failure | Keep one provider of the contract. |
| `TL0006` | Two module descriptors, or two API descriptors, declare the same id. | failure | Give each module a unique id. |
| `TL0008` | Required module dependencies contain a cycle. | failure | Break the cycle in `requires`; move one edge to `optional` if it is not needed to start. |
| `TL0013` | A module or API descriptor is malformed (also a blank `-Atopolith.apiVersion`). | failure | Regenerate the descriptor with the processor, or correct the hand-written file. |
| `TL0016` | A mode is declared for a module that is not on the classpath. | failure | Add the module's API or module JAR, or remove the property. |
| `TL0017` | Module packages nest, or another module's API package lies under a module's package. | failure | Move the packages so none contains another. |
| `TL0022` | An internal module and its host API descriptor declare different contracts. | failure | Align the API JAR and the module version. |
| `TL0025` | `topolith.standalone` is set while another module with a descriptor is `internal`. | failure | Set the other modules to `external` or `none`, or drop `topolith.standalone`. |

## Ownership and scanning

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0007` | A non-internal module owns a registered bean, auto-configuration, entity or repository. | failure | Narrow the host's scan so it does not cover the module, or set the module `internal`. |
| `TL0018` | The host's auto-configuration or entity-scan packages overlap a module's package, or a component, servlet-component or configuration-properties scan covers an internal module. | failure | Keep host scan packages away from module packages (the standalone module's own package is exempt). |
| `TL0019` | An internal module's own `DataSource`, entity-manager, transaction-manager, Flyway, Liquibase or `AbstractJdbcConfiguration` bean is a default candidate and would replace the host's. | failure | Declare it `@Bean(defaultCandidate = false)` with a `@Qualifier`. |
| `TL0020` | A module's migrations would not run exactly once: no runner or `DataSource` for its tool, both tools or several changelogs, a host location or changelog reaches them, a tracking table name is too long, or a module's Flyway script is at version 0 or lower. | failure | Use one tool per module under `db/modules/<id>`, keep host migration locations away from it, and give versioned Flyway scripts versions above 0. |
| `TL0021` | An internal module's entity is managed by no entity-manager factory, or by several. | failure | Make exactly one entity-manager factory manage it. |
| `TL0024` | A Spring Data repository or MyBatis mapper interface in an internal module's or the host's package has no registration. | failure | Register it (`@Enable<Store>Repositories` or `@MapperScan`), or mark it `@NoRepositoryBean`. With several stores, annotate the aggregate for its store or extend a store-specific interface. |
| `TL0031` | An internal module's default-candidate bean makes an auto-configuration back off. | failure | Make it a non-default candidate with a qualifier, or move it to the host. |
| `TL0032` | A test class is in a loopback module's package or a subpackage. | failure | Move the test class out of the module's package. |

**TL0020 — Flyway baseline.** For Topolith-managed Flyway migrations, give every versioned script a version above 0,
such as `V0.1__init.sql`. Check the module's history table before renaming an existing migration. Repeatables are
unaffected.

## External mode and contracts

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0009` | Service-id discovery needs a missing Cloud integration. | failure | Add `spring-cloud-starter-loadbalancer`. |
| `TL0026` | An external module has no usable client: no spring-web or `spring-boot-starter-restclient`, a provided contract cannot be loaded, or it carries no `@HttpExchange`. | failure | Add `spring-boot-starter-restclient`; annotate the contract or map a separate HTTP interface. |
| `TL0027` | A contract's exceptions cannot cross HTTP: a contract method declares a checked exception outside its module's API packages, or an exception class in its API packages is not public, lacks a public `(String)` or no-arg constructor, or has a `@ResponseStatus` that is not 4xx or 5xx. Raised in every topology. | failure | Declare checked exceptions in the module's API packages; ensure API exception classes are public, have a public constructor and a 4xx or 5xx status. |
| `TL0028` | A module is exposed in a reactive (WebFlux) application, which has no exposure support; or a reactive host uses loopback, lists an audience an internal or loopback module declares, or enables a gateway. | failure | Set `expose.enabled=false`, disable loopback or the gateway as applicable, or use a servlet application. |
| `TL0029` | A `final` handler class (`@Controller`, `@RestController`, `@RequestMapping`) provides an internal module's contract, whatever beans the host has; turning observation off does not avoid it. | failure | Make the class non-final. |
| `TL0040` | A contract's idempotency declarations do not match or are invalid: the descriptor's `idempotent` set differs from the `@Idempotent` annotations on the loaded provided contracts (or the module and API descriptors disagree), a contract places `@Idempotent` on a `default` method or overloads a method name with conflicting `@Idempotent` annotations, or `@Idempotent` is placed on a separate `remote.http-interface` instead of the contract. | failure | Put `@Idempotent` on the contract interface or its abstract methods in the API package with consistent overloads, and rebuild the API and module artifacts with the processor. |
| `TL0041` | Per-group retry or circuit breaker is configured (`remote.retry.max-attempts` above `1` or `remote.circuit-breaker.enabled=true`) without `topolith-spring-cloud`'s resilience configuration on the classpath and active (not excluded) or, for a circuit breaker, without exactly one `CircuitBreakerFactory` bean of a supported implementation (`Resilience4JCircuitBreakerFactory`). | failure | Add `topolith-spring-cloud` (and a single supported factory such as `spring-cloud-starter-circuitbreaker-resilience4j` when `remote.circuit-breaker.enabled=true`), or turn the setting off. |
| `TL0042` | Module activation auto-configuration is excluded while a module is internal or loopback. | failure | Remove the exclusion or select `none` or `external` for those modules. |
| `TL0043` | A host MyBatis mapper location includes a module's mapper XML. | failure | Narrow the host location to its own mapper XML. |
| `TL0044` | An internal module is missing a provided contract bean, or an exposed or loopback contract method has no route. | failure | Supply the contract bean or a module controller serving the method. |
| `TL0045` | A by-value parity check found a violation in `warn` mode. | warning | Correct the contract or provider to preserve by-value parity. |

## Call context and authentication

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0033` | More than one `ModuleCallObservationConvention` bean exists. | failure | Keep one convention bean. |
| `TL0034` | An MDC key or carrier name is invalid or duplicated, more than 16 keys and carriers are configured, a key lacks SLF4J, or multiple `TenantContext` beans exist. | failure | Correct the key list and carriers, or keep one `TenantContext` bean. |
| `TL0035` | An outgoing MDC or carrier value is over 1024 characters once encoded or has a control character, so it is not sent. | warning | Shorten the value or remove its control characters. |
| `TL0036` | A module has more than one outgoing-auth hook, or a hook changes an `Authorization` header a client customizer set. | failure | Keep one hook: `topolith.modules.<id>.auth.type` or one `ModuleClients.authenticate` bean. |
| `TL0037` | `auth.type=client-credentials` cannot be satisfied: no OAuth2 client classes, a missing or unknown `auth.registration-id`, or not exactly one `ClientRegistrationRepository` and one `OAuth2AuthorizedClientService` bean. | failure | Add Spring Security's OAuth2 client (`spring-security-oauth2-client`) and a matching client registration. |
| `TL0038` | An outgoing tenant is over 1024 characters once encoded or has a control character, so the call fails before it is sent. | failure | Shorten the tenant id your `TenantContext` returns, or remove its control characters. |
| `TL0039` | A request carrying `Topolith-Tenant` reached a non-audience module route of a host with no `TenantContext` bean, so the provider answers 500 without running. | failure | Add a `TenantContext` bean to the provider host. |
| `TL0046` | A bearer token reached a non-audience module route unauthenticated. | warning | Configure the host as a resource server for the caller's tokens. |
| `TL0047` | Session relay has multiple registration or authorized-client repository beans. | failure | Keep one repository of each type. |
| `TL0048` | A route Topolith registered for a listed contract clashes with an existing mapping, also when only path-variable names differ; or an audience remapping clashes. | failure | Give the handlers distinct mappings. |

## Audiences and gateways

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0049` | An audience reaches a contract method. | failure | Opt the method out or move the audience annotation. |
| `TL0050` | `@Audience` is misplaced or has an invalid name. | failure | Apply it to an owned handler, controller or handler package and use valid names. |
| `TL0051` | A mixed controller declares `@ExceptionHandler`. | warning | Separate its audience error advice. |
| `TL0052` | An audience key name is invalid or a listed audience is undeclared. | failure | Correct the name and declare it in a topology module, or remove it. |
| `TL0053` | An audience path is missing, or an audience or gateway path is invalid or clashes, including a host route under a served client prefix. | failure | Set valid, non-overlapping paths. |
| `TL0054` | A reserved audience source-path key is set. | failure | Remove the reserved key. |
| `TL0055` | Gateway module configuration is stray. | failure | Configure a served module declaring the audience. |
| `TL0056` | Gateway dependencies are missing. | failure | Add the named gateway dependencies. |
| `TL0057` | A gateway filter name cannot be resolved. | failure | Register or correct the filter. |
| `TL0058` | A built-in filter that picks the target URL is on a gateway route. | failure | Remove the filter. |
| `TL0059` | Security excludes `FORWARD` for an internal target. | failure | Include `FORWARD` in dispatcher types. |
| `TL0060` | Descriptor audiences disagree with classes. | failure | Rebuild the module descriptor. |
| `TL0061` | An audience route lacks a `ModuleUnavailableException` handler. | warning | Add applicable advice. |
| `TL0062` | Async internal audience handler (also logged on the runtime 502). | failure | Use a synchronous handler or HTTP target. |

## AOT and descriptor verification

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0063` | AOT topology drift. | failure | Restore settings or rebuild. |
| `TL0064` | An AOT host lacks a generated listed `provides` set. | failure | Rebuild the AOT host. |
| `TL0065` | An AOT build has Spring Cloud refresh enabled. | failure | Disable refresh before building. |
| `TL0066` | Descriptor verify-goal mismatch. | failure | Regenerate descriptors. |
| `TL0067` | A native image has a contract provider from an interface-returning factory. | failure | Declare the concrete provider type and rebuild. |

## Boundaries

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0012` | An internal class references another module's non-API class. Suppressed for a violation in the frozen baseline. | failure | Depend on the other module's API. Only violations that already existed when the baseline was frozen are suppressed. |
| `TL0030` | A packaged boundary baseline is malformed, or a second copy exists. | failure | Regenerate it with `TopolithBaseline.generate`. |

## Refresh and readiness

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0010` | A refreshed mode, URL/service-id wiring change or loopback client setting (including `remote.retry.*` and `remote.circuit-breaker.*`) needs a restart, as does an external module's retry or circuit breaker turned on by a refresh while Spring Cloud's global HTTP-service breaker is applied. | warning | Restart the host. The running topology is unchanged until then. |
| `TL0011` | Refreshed endpoint, retry or circuit-breaker settings are invalid or the client rebuild failed. | warning | Correct the settings. The old client, retry policy and circuit breaker keep serving. |
| `TL0014` | Cloud context classes are present without Topolith refresh integration. | warning | Add `topolith-spring-cloud` if you want refresh handling. |
| `TL0015` | The remote module handshake is unavailable, inaccessible or unreadable. | warning | Check the remote provider and its exposure. The host stays ready. |
| `TL0023` | A host API descriptor's `api-version` major differs from its module's descriptor or the remote provider. | warning | Align the API JAR with the module version. |

The exposed module handshake, `GET /<id>/.topolith/handshake`, reports `apiVersion` and externalized events
with the broker family per destination. It discloses event types, destinations and broker families; edge gateways
should not route `/*/.topolith/**`. An events-only listener also checks its publisher through `remote.*`.

## Events

| Code | Meaning | Severity | Fix |
|---|---|---|---|
| `TL0068` | Misplaced or non-final `@TopolithEvent` | failure | Declare a record or final class in its publisher API. |
| `TL0069` | Listener on an undeclared module's event | failure | Declare the publisher dependency. |
| `TL0070` | Published event value does not round-trip as JSON; raised in a Spring TestContext | failure | Use JSON values that round-trip unchanged. |
| `TL0071` | Cross-module listener lacks after-commit async | failure | Use an after-commit async listener. |
| `TL0072` | Crossing event lacks transport | failure | Configure an event transport. |
| `TL0073` | Several transports without explicit selection | failure | Select topolith.events.transport explicitly. |
| `TL0074` | Host with a selected transport lacks durable delivery: an internal publisher without a registry-backed externalizer, or a subscription without a persistent registry | failure | Add `topolith-events` and Spring Modulith with a persistent registry, such as `spring-modulith-starter-jdbc`. |
| `TL0075` | Host externalization configuration replaces Topolith's | failure | Compose Topolith’s externalization configuration. |
| `TL0076` | Invalid in-memory transport use | failure | Use in-memory only in tests without external crossings. |
| `TL0077` | Subscribed event has no inbound | failure | Choose an inbound-capable transport. |
| `TL0078` | The publisher's host does not externalize a listened event, or uses another broker per destination or destination | warning | Align publisher destination and broker with the listener. |
| `TL0079` | Event subscription needs a nonblank spring.application.name | failure | Set spring.application.name. |
| `TL0080` | Event transport cannot prepare its outbound destination | failure | Check broker connectivity and destination configuration. |
| `TL0081` | Unknown or absent report module | failure | Select a module present on the host class path; see the [extraction report guide](guide/extraction-report.md). |
| `TL0082` | Report blocker with `fail-on=blocker` | failure | Resolve blockers or use `fail-on=none`; see the [extraction report guide](guide/extraction-report.md). |
| `TL0083` | Unreadable or malformed report input | failure | Fix the named input; see [report](guide/extraction-report.md). |
| `TL0084` | Recording coverage unavailable or inventory incomplete | failure | Fix setup or named calls and rerun recording; see [report][report]. |

[report]: guide/extraction-report.md

TL0083 fails the report for unreadable classes or migrations with `fail-on=blocker`. An unreadable or malformed
recorded file fails under either fail-on setting; fix the named `target/topolith/calls/*.jsonl` file or rerun its tests
to regenerate it. The existing class/migration fix is to repair the migration or compile with a Java release the
analyzer reads. Duplicate participant ids, competing class-file claims, class-owned attributed/late starts in context
audits and counters that cannot reconcile are malformed (TL0083), even alongside an inventory mismatch.
TL0084 fails under either setting when a requested recording run is missing, unresolved, unfinalized or incomplete.
Missing or extra expected-class inventory members in otherwise well-formed evidence are TL0084, including alongside
foreign/open class evidence or unresolved audit gaps; rerun the recording. Inspect its audit and correct its setup.

## Topology diagnostics

| Code | Meaning | Severity | Likely fix |
| --- | --- | --- | --- |
| `TL0085` | Invalid topology file or selection | failure | Fix the named file, setting or deployable selection. |
| `TL0086` | Known module omitted from the deployable | failure | List the module and its mode. |
| `TL0087` | Listed module lacks a required descriptor | failure | Correct the id or add the required artifact. |
| `TL0088` | Invalid deployable target for a module | failure | Use an internal target, exposed for `service`. |
| `TL0089` | Internal module requires a `none` module | failure | Enable the required module or remove the dependency. |
| `TL0090` | Packaged property conflicts with topology | failure | Remove the duplicate or match the generated value. |
| `TL0091` | Foreign or duplicate generated topology | failure | Keep one host copy. Remove dependency copies. |
| `TL0092` | Invalid Kubernetes name, label or shared port | failure | Fix the name or label, or align shared ports. |

## Module configuration

| Code | Meaning | Severity | Likely fix |
| --- | --- | --- | --- |
| `TL0093` | Disallowed key in a module configuration file | failure | Move the key to runner or host config. |
| `TL0094` | Boot application config in a module root | failure | Move module defaults to `config/modules/<id>.yml`. |
| `TL0095` | Mode changed after module config selection | failure | Set the mode before file selection. |
| `TL0096` | Module config exists only outside its owned root | failure | Move it to the root named in the error. |

## Adoption

| Code | Meaning | Severity | Likely fix |
| --- | --- | --- | --- |
| `TL0097` | Adopt module or contract package absent or ambiguous | failure | Pass `-Dtopolith.adopt.api` or fix `-Dtopolith.module`. |
| `TL0098` | Adopt apply target already exists | failure | Remove or rename the named file. |
| `TL0099` | Adopt step still `TODO` under `fail-on=todo` | failure | Resolve the listed steps. |

## Data ownership

| Code | Meaning | Severity | Likely fix |
| --- | --- | --- | --- |
| `TL0100` | A test statement touches a table another module owns, with no frozen pair | failure | Call the owner's contract, or freeze the pair with one `warn` run (see [Data ownership](data-ownership.md)). |
| `TL0101` | A test statement can't be parsed under `unparsed=fail` | failure | Simplify the statement, or drop `topolith.test.data-ownership.unparsed=fail` to only count it. |
| `TL0102` | Two modules claim the same table on one `DataSource` | failure | Keep the table in one module's entities and migrations. |
