# Configuration Reference

Topolith resolves module modes once at context refresh from `topolith.*` properties. Any unsatisfiable
or ambiguous topology fails startup with a `TLnnnn` diagnostic code and an actionable fix message.

## Modes and Status Vocabulary

These terms are used in descriptors, configuration, diagnostics and the actuator endpoint:

| Term | Meaning |
|---|---|
| Internal | Mode that runs a module's implementation in the host. |
| External | Mode that calls a module through a remote client. |
| Loopback | Mode that runs a module's implementation in the host and calls its contracts over HTTP on the host's own server. |
| None | Mode that does not activate a module or its client. |
| Restart pending | Configuration requests wiring or a mode different from the running topology. |

## Configuration Properties

| Property | Type | Default | Refresh | Invalid |
|---|---|---|---|---|
| `topolith.modules.<id>.mode` | `Mode` | required | Restart (`TL0010`) | `TL0001`, `TL0002`, `TL0004`, `TL0016` |
| `topolith.standalone` | `String` | — | Restart (`TL0010`) | `TL0025` |
| `topolith.modules.<id>.remote.url` | `URI` | — | Refresh (`TL0010`, `TL0011`) | `TL0003` |
| `topolith.modules.<id>.remote.service-id` | `String` | — | Refresh (`TL0010`, `TL0011`) | `TL0003`, `TL0009` |
| `topolith.modules.<id>.remote.connect-timeout` | `Duration` | `2s` | Refresh (`TL0011`) | `TL0003` |
| `topolith.modules.<id>.remote.read-timeout` | `Duration` | `5s` | Refresh (`TL0011`) | `TL0003` |
| `topolith.modules.<id>.remote.http-interface.<contract FQN>` | `String` | — | Restart | `TL0003`, `TL0026` |
| `topolith.modules.<id>.expose.enabled` | `boolean` | `false` | Restart | `TL0003`, `TL0028` |

### Property Details

- **`topolith.modules.<id>.mode`:** Required explicit mode (`internal`, `external`, `loopback` or `none`,
  trimmed and case-insensitive) for each known module (a module with a module or API descriptor on the classpath).
  Default: required — absent or invalid values fail startup with `TL0001`, except that the module named by
  `topolith.standalone` defaults to `internal`. Setting `internal` without the module implementation descriptor JAR
  fails with `TL0002`; setting `external` or `none` for an unknown module id fails with `TL0016`; an `internal` module
  whose required dependency is `none` or unknown fails with `TL0004`. An `external` module requires
  `spring-boot-starter-restclient` on the host classpath (`TL0026`). On an `EnvironmentChangeEvent` (with
  `topolith-spring-cloud`), a mode change logs warning `TL0010` naming the running and requested modes and marks
  `restartPending` (`mode`) on the actuator endpoint without altering the running topology.
- **`topolith.standalone`:** Names the single module a standalone `*-service` runs; that module defaults to `internal`. Exempts that module from host scan overlap (`TL0018`) and
  default-candidate infrastructure
  bean checks (`TL0019`). Fails with `TL0025` if any other module with a module descriptor is `internal`. Refreshing
  `topolith.standalone` re-evaluates requested modes, logs `TL0010` on any difference and marks `restartPending`.
- **`topolith.modules.<id>.remote.url` and `topolith.modules.<id>.remote.service-id`:** Every
  `external` module must set exactly one of `remote.url` (mapped as `<url>/<id>` to
  `spring.http.serviceclient.<id>.base-url`) or `remote.service-id` (mapped as `lb://<service-id>/<id>` for Spring
  Cloud LoadBalancer and a `DiscoveryClient`); setting neither or both, an unparsable URL, or a conflicting explicit
  Boot `base-url` fails with `TL0003`. An external module requires `spring-boot-starter-restclient` (`TL0026`), and
  using `remote.service-id` requires `spring-cloud-starter-loadbalancer` (`TL0009`). With `topolith-spring-cloud`,
  refreshing `remote.url` to a new URL or `remote.service-id` to a new service id rebuilds the HTTP client in place
  (logging `TL0011` and keeping the running client if invalid); switching between `remote.url` and `remote.service-id`
  logs `TL0010` and marks `restartPending` (`wiring`).
- **`topolith.modules.<id>.remote.connect-timeout` and `topolith.modules.<id>.remote.read-timeout`:** Per-group connect and read timeouts, defaulting to `2s` and `5s` unless overridden by Boot's
  `spring.http.serviceclient.<id>.*` or `spring.http.clients.*` timeouts. Invalid `Duration` values or conflicting
  explicit Topolith and Boot group timeouts fail startup with `TL0003`. Refreshing timeouts with
  `topolith-spring-cloud` rebuilds the client in place (or logs `TL0011` on invalid values).
- **`topolith.modules.<id>.remote.http-interface.<contract FQN>`:** Maps a provided contract class name
  to a loadable sub-interface carrying `@HttpExchange` when the contract API itself avoids `spring-web`. Requires a
  case-preserving property source (environment variables are unsupported). Fails with `TL0003` when the module is
  unknown or not `external`, the key is malformed, or the contract is not in `provides`; fails with `TL0026` when the
  mapped interface cannot be loaded, does not extend the contract, or has no `@HttpExchange`.
- **`topolith.modules.<id>.expose.enabled`:** Controls exposure of an `internal` module's web routes under
  `/<id>` and its `/<id>/.topolith/handshake` endpoint. Defaults to `false` in every topology so a monolith exposes no
  module routes unless opted in. Fails with `TL0003` if non-boolean, set on a non-internal module, or set under
  `expose.*` for an unknown module id; fails with `TL0028` when enabled in a reactive WebFlux application.

## Module persistence

Internal and loopback modules register their own Spring Data R2DBC and MongoDB repositories and MyBatis mappers,
in addition to JPA and JDBC. A module's own registration takes precedence. MyBatis uses the host's single
`SqlSessionFactory`; put module mapper XML beside its interface and keep it out of the host's
`mybatis.mapper-locations`, and do not name its package in `mybatis.type-aliases-package` or
`mybatis.type-handlers-package` (TL0043). External and none modules register no module repositories or mappers.

## Module configuration files

A module ships its own defaults in `config/modules/<id>.properties`, `.yml` or `.yaml`, in the same class-path root
as its descriptor (usually the `*-module` JAR's `src/main/resources`). Profile variants use
`config/modules/<id>-<profile>.*`.

The payment sample's `payment-module/src/main/resources/config/modules/payment.yml`:

<!-- snippet: samples/payment/payment-module/src/main/resources/config/modules/payment.yml#module-defaults -->
```yaml
payment:
  max-amount: 1000
```

- **Only `internal` and `loopback` modules load their files.** A module in `external` or `none` contributes no
  configuration.
- **Host settings win.** Module files rank below every host source (application files, environment variables,
  system properties and generated topology) and above `defaultProperties`. A host overrides a default by setting
  the same key, such as `payment.max-amount: 500`.
- **Profiles.** A variant loads even without a base file. Variants override the base, and later active profiles
  override earlier ones. With no active profile, Boot's default profiles apply. For the same name, `.properties`
  beats `.yml`, which beats `.yaml`.
- **Module order.** When two modules set the same key, a required module ranks above the modules that `require`
  it; otherwise the smaller module id ranks higher.
- **Keys must start with `<id>.`** The prefixes `spring`, `server`, `management`, `logging`, `debug`, `trace` and
  `topolith` belong to the host. A key outside the module prefix, including `spring.config.activate.on-profile`, fails
  with `TL0093`. Choose profiles with the filename instead.
- **No `application.*` in a module.** An `application.*` or `config/application*` file in a module's descriptor root
  fails with `TL0094`, because Boot would load it and could silently shadow the host's copy.
- **Keep the file in its own root.** A `config/modules/<id>.*` file found only in another JAR or directory fails
  with `TL0096`.
- **Set the mode before file selection.** A mode that changes after the files are chosen, for example from a later
  property source, fails with `TL0095`. The [test helpers](../testing.md) apply `@TopolithModuleMode` before
  selection.

Boot's origin lookup (for example, the `configprops` actuator) names each source as
`topolith module config '<id>' [<resource>]`. AOT records the selected files at build time, and selecting
different files at startup fails with `TL0063`.

## Compile-Time Annotation Processor Option

| Option | Type | Default | Description & Diagnostic |
|---|---|---|---|
| `-Atopolith.apiVersion` | `String` | required | Sets `api-version` in descriptors (`TL0013` if blank). |

## API Version Readiness and Actuator Status

- **API version readiness:** At application readiness, Topolith compares each host `<id>-api` descriptor's
  major `api-version` against the internal module descriptor's major version, or for an `external` module against
  `GET /<id>/.topolith/handshake` (using the group's mandatory timeouts). A major version mismatch logs
  warning `TL0023` once; an unreachable or non-2xx remote version endpoint (or unreadable body) logs warning `TL0015`.
  Neither fails startup nor marks an otherwise-ready host unready.
- **Actuator endpoint (`topolith`):** Read-only `@Endpoint(id = "topolith")` (exposed through Spring Boot
  Actuator's `management.endpoints.web.exposure.include`). Reports top-level `restartPending` (`boolean`) and a
  `modules` map keyed by known module id containing `mode`, plus optional `requestedMode`, `restartPending` (`["mode"]`,
  `["wiring"]`), and `refresh` (`status: "failed"`, `code: "TL0011"`, `message`, `at`).
- **Refresh dependency warning:** If Spring Cloud context classes are present at startup without
  `topolith-spring-cloud`, Topolith logs warning `TL0014`.

## Examples

The host examples use the shared [topology file](../topology.md) to generate their module settings.

### Monolith Host (`internal` modules)

<!-- snippet: samples/topology.yml#monolith-modes -->
```yaml
monolith:
  modules:
    user: {mode: internal, expose: true}
    payment: internal
    inventory: {mode: internal, expose: true}
```

### Hybrid Host (`internal` and `external` modules)

<!-- snippet: samples/topology.yml#hybrid-modes -->
```yaml
hybrid:
  modules:
    user: {mode: internal, expose: true}
    payment: {mode: external, service: payment-service}
```

### Standalone Service (`topolith.standalone`)

<!-- snippet: samples/payment/payment-service/src/main/resources/config/payment-service/application.yml#standalone -->
```yaml
topolith:
  standalone: payment
```

## Audience and gateway properties

These keys are **`@Incubating`**, fixed at context refresh and at build time for AOT. Each `<a>` names a declared
audience. See [gateway audiences](../audiences.md) for routing, security and complete examples.

| Property | Type | Default | Invalid |
|---|---|---|---|
| `topolith.audiences.<a>.path` | Literal path | required | `TL0052`, `TL0053` |
| `topolith.audiences.<a>.modules.<id>.path` | Reserved | — | `TL0054` |
| `topolith.audiences.<a>.gateway.enabled` | boolean | `false` | `TL0052`, `TL0056` |
| `topolith.audiences.<a>.gateway.path` | Literal path | audience `path` | `TL0053` |
| `topolith.audiences.<a>.gateway.modules.<id>.path` | Literal path | `<gateway.path>/<id>` | `TL0053`, `TL0055` |
| `topolith.audiences.<a>.gateway.filters` | List of shortcuts | empty | `TL0057`, `TL0058` |
| `topolith.audiences.<a>.gateway.modules.<id>.filters` | List of shortcuts | empty | `TL0055`, `TL0057`, `TL0058` |
| `topolith.audiences.<a>.gateway.max-body-size` | Nonnegative data size | `256KB` | `TL0052` |

Audience filters run before module filters, in each list's order. `max-body-size` limits filter-buffered bodies;
oversized requests answer 413, oversized responses 502. Disabled gateways ignore their other gateway keys.
Source prefixes always include the module id; module source-path overrides are reserved. Gateway client prefixes
must not overlap one another, local source paths or contract prefixes. Gateway routes use the module's configured
remote endpoint/timeouts or loopback faults, independently of contract retries and circuit breakers.
