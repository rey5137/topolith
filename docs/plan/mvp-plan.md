# Topolith — MVP Plan

The working plan: how each milestone breaks into slices. `docs/spec/delivery/62-roadmap.md` owns the milestone
definitions and exit criteria once M0.1 writes it; until then, RFC 0001 §10 does. This file holds what to build, never
progress: status is read from git (`mN-<name>` branches, slice commits, `mN-verified` tags).

Milestones M0–M11 make up release **0.1.0**: M0–M4 cover RFC 0001 §10's "0.1 (MVP)"; M5–M7 add its "0.2: Parity and
loopback" row and the resilience deferred by D-16; M8 hardens; M9 adds RFC 0003's gateway audiences (D-146); M10 and M11 add RFC
0004's native images and mode-aware events (D-184). 0.1.0 shipped (D-209).

Milestones M12–M15 make up release **0.2.0**: RFC 0005's extraction report (M12, M13), topology as configuration
(M14) and Kubernetes output (M15), D-210.
Milestones M16–M19 make up release **0.3.0**: RFC 0006's legacy adoption, D-255.
Milestones M20–M23 make up release **0.4.0**: hardening of what 0.3 ships, D-305.

---

## 1. M0 — Spec and bootstrap

**Goal:** the 0.1 spec written, and a build that can host M1 with every gate already wired.

| Slice | Contents | Done when |
|---|---|---|
| M0.1 | Spec child files for the 0.1 scope from RFC 0001: `api/10..13`, `test/20..21`, `delivery/60..62`, `reference/90`, each rule an `R-*` with `AC-*` criteria; first `TLnnnn` codes | Every routed file exists; every RFC 0001 0.1 item maps to an `R-*` id |
| M0.2 | Core, Boot, optional Cloud, processor, Spring test, samples and BOM | M0.2-owned `delivery/61` ACs |
| M0.3 | ArchUnit layering rules for INV-7, with bad fixtures | M0.3-owned `delivery/61` ACs |
| M0.4 | CI PR gate and acceptance-criterion audit | M0.4-owned `delivery/60` ACs |

**Exit:** the spec covers 0.1; CI green on empty modules; every gate a later milestone needs already runs.

M0.2 creates `topolith-core`, `topolith-spring-boot`, `topolith-spring-cloud`, `topolith-processor`,
`topolith-spring-test` and `samples/`, adds BOM entries, and requires `./mvnw verify` green from a clean checkout.
M0.4 runs the PR gate on JDK 21 and 25 and audits that every AC has a named test or owning milestone.

## 2. M1 — Modules and activation

Spec: `api/10`, `api/11`, `api/13`. Model: `architect-review` required for the descriptor format and the activation
mechanism (D-7), since both are public contracts.

| Slice | Contents | Done when |
|---|---|---|
| M1.1 | Descriptor model and module graph in `topolith-core`: parse, `requires`/`optional`, cycles, duplicate ids | `api/10` model ACs |
| M1.2 | `@TopolithModule` and the annotation processor: descriptor generation, `provides` inference, api descriptor | `api/10` processor ACs |
| M1.3 | Mode resolution and inclusion-based activation (D-7, D-8, D-21) | M1.3-owned `api/11` ACs |
| M1.4 | Per-module persistence and migrations | M1.4-owned `api/11` ACs |
| M1.5 | Startup validation, internal version readiness and mode combinations | M1.5-owned validation and exit ACs |
| M1.6 | Per-module Spring Data JDBC repositories, sharing the JPA registration path (Q-17) | M1.6-owned `api/11` ACs |

**Exit:** a host with two modules runs each combination of `internal` and `none`; INV-2 holds by test.

M1.3 uses an import selector (D-30) and `AutoConfigurationImportFilter`. M1.5 tests startup `TLnnnn` failures with
`ApplicationContextRunner` and covers its `api/13` and milestone-exit ACs.
M1.4 uses filtered `PersistenceManagedTypes`, per-module repositories and `db/modules/<id>` migrations (Flyway or Liquibase)
with per-module tracking tables (D-32), while preserving module-owned persistence configuration and preventing `none` contributions.
M1.6 registers an internal module's Spring Data JDBC repositories per module; other non-JPA stores fail with TL0024 in
0.1 (D-36, Q-17).

## 3. M2 — External mode

Spec: `api/12`. Model: `architect-review` for the error-translation contract and D-3.

| Slice | Contents | Done when |
|---|---|---|
| M2.1 | HTTP groups, fixed URL, timeouts and external isolation | M2.1-owned `api/11` and `api/12` ACs |
| M2.2 | Optional Cloud discovery and missing-starter failure | M2.2-owned `api/12` discovery ACs |
| M2.3 | ProblemDetail errors and transport failures | M2.3-owned `api/12` error ACs |
| M2.4 | Exposure, transaction boundary and version readiness | M2.4-owned `api/12` and `api/13` ACs |
| M2.5 | Custom client escape hatch and hybrid contract tests | M2.5-owned `api/12` and `delivery/62` ACs |
| M2.6 | Refresh (D-11, D-12), restart and failure status | M2.6-owned `api/11` and `api/12` ACs |

**Exit:** a hybrid host (one module internal, one external against a running service) passes the same tests as the
monolith.

M2.1 maps `remote.url` to Boot client properties and registers groups for `@HttpExchange` contracts. M2.2 uses
`topolith-spring-cloud` and Spring Cloud LoadBalancer for `remote.service-id`, or fails with the missing starter.
M2.3 translates API errors through ProblemDetail and uses `ModuleUnavailableException` for transport failures.
M2.4 covers `/<id>`, `expose.enabled`, the `SecurityFilterChain` hook, D-2 propagation, the provider version endpoint
and external readiness including endpoint failures (D-24). M2.5 covers `ModuleClients.configure`, the
separate-HTTP-interface option and the hybrid-versus-monolith contract tests. M2.6 implements D-13 through D-15 and
D-20 in the optional integration, and the missing-integration warning in the Boot module (D-23).

## 4. M3 — Boundaries

Spec: `test/20`, `test/21`.

| Slice | Contents | Done when |
|---|---|---|
| M3.1 | Descriptor-driven ArchUnit boundary rules | M3.1-owned `test/20` and `delivery/61` ACs |
| M3.2 | Frozen baseline and packaged resource generation (D-4, D-25) | M3.2-owned `test/20` ACs |
| M3.3 | Startup ownership and cross-module checks (D-17, D-25) | M3.3-owned `test/20` ACs |
| M3.4 | `topolith-spring-test` helpers | M3.4-owned `test/21` ACs |

**Exit:** a deliberate cross-module internal access fails both the test and startup.

M3.1's `TopolithArchitecture.verify()` checks non-API access, undeclared `requires` or `optional`, cycles and contract
types, each with a deliberately failing fixture. M3.2 generates packaged resources from the frozen ArchUnit store.
M3.3 detects internal cross-module references to non-API classes using those resources. M3.4 supplies per-mode test
configuration and mock-server wiring for external dependencies.

## 5. M4 — Reference adopter and 0.1.0

| Slice | Contents | Done when |
|---|---|---|
| M4.1 | Sample modules, hosts and Maven enforcer rules | Shared Payment tests and enforcer AC pass |
| M4.2 | Testcontainers end-to-end tests and latest-modules CI | CI green, including latest-modules job |
| M4.3 | Getting started, legacy adoption and configuration docs | M4.3-owned `delivery/61` and catalog ACs |
| M4.4 | Maven Central release, CHANGELOG and `@Incubating` | M4.4-owned `delivery/61` ACs |
| M4.5 | Documentation site | M4.5-owned `delivery/61` AC |

**Exit:** 0.1.0 published.

M4.1 supplies user and payment `*-api`, `*-module` and `*-service` artifacts, plus monolith, hybrid and `none` hosts.
M4.2 exercises hybrid fixed-URL and Consul discovery with Testcontainers. M4.4 supplies the `0.1.0` changelog.
M4.5 publishes the user guide as a MkDocs site on GitHub Pages.

## 6. M5 — Parity and loopback

| Slice | Contents | Done when |
|---|---|---|
| M5.1 | Spec for loopback mode, by-value proxy, fault injection and the mode matrix; 0.1.0 scope amended | M5 rules and ACs written; `R-ROAD-01` and exclusions amended |
| M5.2 | By-value (JSON round-trip) test proxy in `topolith-spring-test` | M5.2-owned ACs |
| M5.3 | `loopback` mode: in-process module, calls through real HTTP serialization and error mapping | M5.3-owned ACs, including INV-2 |
| M5.4 | Latency and fault injection for loopback | M5.4-owned ACs |
| M5.5 | Mode-matrix parity test over internal, loopback and external (AC-TEST-05, AC-TEST-06) | Sample Payment tests pass in every mode |

**Model:** `opus` / `high` for M5.1, M5.3 and M5.5 (mode semantics, activation, INV-6 parity).

**Exit:** a deliberately mutable DTO or `Page` return fails the tests.

The RFC's "mutation proxy" (§6) is the by-value proxy of M5.2.

## 7. M6 — Call context and observability

| Slice | Contents | Done when |
|---|---|---|
| M6.1 | Spec for the outgoing-auth SPI, context propagation and Observation conventions | M6 rules and ACs written |
| M6.2 | One `topolith.module.call` Observation in both modes, tags `module.id`, `module.mode`, `caller.module` | M6.2-owned ACs |
| M6.3 | MDC and tenant context propagation across external calls | M6.3-owned ACs |
| M6.4 | Outgoing-auth hook per group, default token relay; the local path carries the same `Authentication` | M6.4-owned ACs |

**Model:** `opus` / `high` for M6.1 and M6.4 (public SPI, parity).

**Exit:** the same span name and tags in internal and external mode, and a token relayed end to end.

## 8. M7 — Resilience

| Slice | Contents | Done when |
|---|---|---|
| M7.1 | Spec for per-group retry and circuit breaker and the idempotency declaration; reverses D-16, answers Q-23 | M7 rules and ACs written |
| M7.2 | Idempotency declaration in the annotation, processor and descriptor | M7.2-owned ACs |
| M7.3 | Per-group retry and circuit breaker through Spring Cloud; only idempotent calls retried (D-51 holds) | M7.3-owned ACs |
| M7.4 | Refresh behaviour, sample and docs | M7.4-owned ACs |

**Model:** `opus` / `high` for M7.1 and M7.2 (descriptor format, public annotation).

**Exit:** a non-idempotent call is never retried, and declared exception types survive a breaker.

## 9. M8 — Hardening and 0.1.0

| Slice | Contents | Done when |
|---|---|---|
| M8.1 | RFC 0002 and spec: owner decisions for every open Q (Q-11, Q-13, Q-16–Q-19, Q-21, Q-22, Q-24, Q-26–Q-31); Q-27 and Q-31 decision only | No open Q left; M8 rules and ACs written |
| M8.2 | Startup guards: host `mybatis.mapper-locations` loading a `none` module's mappers (Q-18), excluded Topolith auto-configuration (Q-13), module with no contracts (Q-19) | M8.2-owned ACs |
| M8.3 | `provides` for SPI and lambda-only contracts (Q-11), listed contracts internal-only until M8.6; route-coverage startup check (Q-33); Pattern A migrations on the module's own DataSource (Q-16) | M8.3-owned ACs |
| M8.4 | Per-module R2DBC, MongoDB and MyBatis registration (Q-17) | M8.4-owned ACs |
| M8.5 | Declared checked exceptions across HTTP (Q-21, D-116); bare 4xx and JDK exception mapping (Q-22, D-117) | M8.5-owned ACs |
| M8.6 | Topolith-registered routes for a `provides`-listed contract's bean (Q-32, D-110 relaxed) | M8.6-owned ACs |
| M8.7 | By-value parity on by default with a `warn` valve (Q-26, D-119); `exception` as the parity key, `error` tag documented (Q-30, D-123); test wait for late version-check logs (Q-24, D-118) | M8.7-owned ACs |
| M8.8 | OAuth2 login-session token relay and loopback warning (Q-28); wider context propagation (Q-29) | M8.8-owned ACs |
| M8.9 | Untested paths: fat-JAR nested resources, `java -jar`, DevTools, exploded war, Gradle layout, AOT, load-time weaving | Each has a test or a documented deferral |
| M8.10 | CI runs the getting-started commands; CI job timeouts; RFC/spec migration-path conflict resolved; Dependabot PRs handled | CI green |
| M8.11 | Docs-site pages for M5–M8, CHANGELOG | Docs site and CHANGELOG cover M5–M8 (D-133) |

**Model:** `opus` / `high` for M8.1, M8.3, M8.5, M8.6 and M8.7 (public annotation and descriptor shape, wire format, parity).

**Exit:** every open Q answered, docs cover M5–M8; 0.1.0 not yet published (D-133).

## 10. M9 — Gateway audiences

Builds RFC 0003 (D-138 to D-146) on servlet hosts. Scope and exclusions are D-146's.

| Slice | Contents | Done when |
|---|---|---|
| M9.1 | Spec: new child file `api/14-audiences.md` (R-AUD-01 to R-AUD-06 and their ACs); R-DESC `audiences` field, R-EXT-04, R-EXT-05 and D-44 amended; TL0049 onward in `reference/90` with their `TopolithCode` constants, TL0028 and TL0048 widened; `topolith-spring-cloud-gateway` in R-BUILD-01 and the layering rules | M9 rules, ACs and TL rows written |
| M9.2 | `@Audience` and `Audience.REQUEST_ATTRIBUTE` in the contract package; processor records `audiences` in the module descriptor; startup checks for a misplaced `@Audience` and a descriptor that disagrees with the classes (G-1, G-6) | M9.2-owned ACs |
| M9.3 | One per-`HandlerMethod` classification registry (contract, audience, plain module, host route), consulted by context handling, problem translation, the `Topolith-Module` header, the call observation, route marking and D-126/D-129 coverage; audience on a contract method fails; warnings for `@ExceptionHandler` in a mixed class and an unhandled `ModuleUnavailableException` on an audience route (G-1, G-7) | M9.3-owned ACs; existing contract-wire tests unchanged |
| M9.4 | Audience routes in a host: `topolith.audiences.*`, D-44's post-processor remaps audience methods per listed audience; unknown audience, path clash and reserved source-path key fail; `AudienceRequestMatcher` beans; AOT hint for package-level `@Audience` (G-2) | M9.4-owned ACs, INV-2 test for `none` and `external` modules |
| M9.5 | New optional module `topolith-spring-cloud-gateway`: one gateway `RouterFunction` per (audience, module), HTTP targets for `external` (endpoint, timeouts, LoadBalancer) and `loopback` (R-EXT-10 faults); `none` listed as not served; gateway enabled without SCG Server MVC, client-prefix clash and stray gateway module config fail; reactive gateway host fails (TL0028) (G-3) | M9.5-owned ACs |
| M9.6 | Filters: SCG shortcut resolution on public SCG classes, audience list then module list, unresolved filter name fails; a test pinning the reimplemented binding (G-4) | M9.6-owned ACs |
| M9.7 | In-process target: servlet request wrapper from the final `ServerRequest`, buffered response, client-response stream attribute, `GatewayServerResponse`; `gateway.max-body-size` (413/502); a built-in filter unsupported on an internal target fails; security dispatcher types without `FORWARD` fail; one `http.server.requests` observation for the target hop (G-5) | M9.7-owned ACs |
| M9.8 | Bypass: 404 to direct requests on a gatewayed audience's source paths, per-start loopback key stripped from client requests (G-8); `topolith-spring-test` helper running one test class with the module `internal` and `loopback`; parity ACs per built-in filter family, security and observation in both placements; two gateways in one host | M9.8-owned ACs |
| M9.9 | Actuator `audiences` section (G-6); sample host gatewaying two audiences with token pass-through, docs-site page, CHANGELOG | M9.9-owned ACs; docs site and CHANGELOG cover M9 |

**Model:** `opus` / `high` for M9.1, M9.2, M9.3, M9.4, M9.5, M9.7 and M9.8 (public annotation and descriptor shape,
contract-wire classification, activation, module boundary, placement parity, bypass).

**Exit:** a module's audience routes behave the same through the gateway whether the module is internal, loopback or
external, a `none` module leaves no audience or gateway route, and every RFC 0003 TL code is raised by a test; 0.1.0
not yet published (D-133).

## 11. M10 — Native images and AOT

Builds RFC 0004 Part N (D-170 to D-174). It goes before M11 because events add types that need hints.

| Slice | Contents | Done when |
|---|---|---|
| M10.1 | Spec: new child file `api/16-aot.md` (R-AOT-01 recorded topology and drift, R-AOT-02 generated sets and hints, and their ACs); R-BUILD amended for the verify goal and `topolith-maven-plugin`; D-5's deferrals removed from the roadmap; TL0063 onward for AOT drift, AOT host without a generated listed set, AOT build with refresh on and verify-goal mismatch in `reference/90` with their `TopolithCode` constants | M10 rules, ACs and TL rows written |
| M10.2 | AOT processor records each module's mode, `expose` set, audiences and external `service-id` in generated code; the runtime drift check; refresh on fails the build; each `service-id` added to `spring.cloud.loadbalancer.eager-load.clients` (N-1) | M10.2-owned ACs; INV-2 test for `none` modules |
| M10.3 | D-128's listed `provides` set and descriptor content as generated code; a native host never reads `package-info.class`; an AOT host with a hand-written descriptor and no generated set fails the build (N-2) | M10.3-owned ACs |
| M10.4 | `RuntimeHintsRegistrar` for every module that is not `none`: descriptor resources, by-value proxies, `Resilience4jAdapter`'s reflective reads, Jackson binding for contract types, declared exceptions and ProblemDetail mapping, actuator payloads; a test on the generated hint files that a `none` module adds none (N-3) | M10.4-owned ACs |
| M10.5 | New `topolith-maven-plugin` with `topolith:verify` bound to `verify`, checking a hand-written descriptor's `package`, `provides`, `requires` and `audiences` against compiled classes (`publishes` follows in M11.2) (N-4) | M10.5-owned ACs |
| M10.6 | CI: a JVM job running the monolith's payment contract tests with `spring.aot.enabled=true`, and a native job (runner with at least 7 GB) building `samples/hosts/monolith` and running them against the binary; native exceptions listed in the docs-site roadmap; docs-site page, CHANGELOG (N-5) | Both jobs green; docs site and CHANGELOG cover M10 |

**Model:** `opus` / `high` for M10.1, M10.2, M10.3 and M10.4 (activation at build time, INV-2 and INV-9, descriptor
content).

**Exit:** the monolith sample passes its payment contract tests as a native binary and under JVM AOT, a topology that
differs from the recorded one fails startup, a `none` module contributes no hint, and every M10 TL code is raised by a
test; 0.1.0 not yet published (D-133).

## 12. M11 — Mode-aware events

Builds RFC 0004 Part E (D-175 to D-183).

| Slice | Contents | Done when |
|---|---|---|
| M11.1 | Spec: new child file `api/15-events.md` (R-EVT-01 to R-EVT-06 and their ACs); R-DESC `publishes` and `listens`, R-MODE-06 (D-120 applied) and R-VAL-04 (the handshake) amended; `topolith-events` in R-BUILD-01 and the layering rules; the event TL codes in `reference/90` with their `TopolithCode` constants | M11 rules, ACs and TL rows written |
| M11.2 | `@TopolithEvent`; the processor records `publishes` and `listens`; misplaced marker, listener on an undeclared module's event and non-round-trip event type fail; cross-module listeners must be after-commit async in every mode; `topolith:verify` checks `publishes`; hints for event types (E-1, E-2) | M11.2-owned ACs |
| M11.3 | `EventTransport` SPI and `topolith.events.transport` selection; the `EventListenerFactory` decorator (inbound-only crossing listeners, externalizer never fed an inbound copy); the inbound path (D-90 context, local-transaction republish); the in-memory test transport with duplicates and reordering; E-8's startup failures; placement-parity test internal against loopback (E-3, E-4, E-6, E-8, E-9) | M11.3-owned ACs; INV-2 test for `none` modules |
| M11.4 | New `topolith-events`: the Modulith adapter (Topolith's `EventExternalizationConfiguration`, persistent registry required, a host-defined configuration fails unless composed), Kafka and AMQP inbound with Testcontainers tests (E-5, E-6) | M11.4-owned ACs; no subscription, consumer group or destination for a `none` module |
| M11.5 | Cloud Stream adapter in `topolith-spring-cloud`: an `EventExternalizationTransport` over `StreamBridge` and a functional consumer inbound, tested on the test binder and against each supported Modulith version (E-5, E-6) | M11.5-owned ACs |
| M11.6 | The version handshake reports externalized events and transport; the listener-side warning once per event (E-7) | M11.6-owned ACs |
| M11.7 | The hybrid sample host gains an `OrderPlaced`-style event from payment to user over Kafka, also run in the monolith and the native job; docs-site page, the roadmap's 0.2 and 0.3 rows folded into 0.1.0, CHANGELOG | The event crosses payment→user the same way in monolith and hybrid; docs site and CHANGELOG cover M11 |

**Model:** `opus` / `high` for M11.1 to M11.6 (public annotation, SPI and descriptor shape, the handshake wire format,
listener activation, placement parity).

**Exit:** an event crosses payment→user the same way in monolith and hybrid (RFC 0001 §10), a loopback event is
delivered once through the transport, a `none` module leaves no hint, subscription, consumer group, destination or
listener, the native job passes with events, and every RFC 0004 TL code is raised by a test; 0.1.0 not yet published
(D-133).

## 13. M12 — Extraction report from bytecode

Release 0.2.0 (D-210) starts here. Builds RFC 0005 Part R's static report (D-211, D-212, D-214).

| Slice | Contents | Done when |
|---|---|---|
| M12.1 | Spike first (RFC 0005 spike 1: ASM finds calls in javac 21 `for`, `while` and enhanced-`for` loops and misses no call site ArchUnit's method-call view sees); a failed spike stops the slice for an owner decision. Then `<revision>` to `0.2.0-SNAPSHOT`; spec: new child file `api/17-report.md` (R-REP-01 goal and output, R-REP-02 static findings, R-REP-04 precision, and their ACs); R-BUILD-01 and R-BUILD-02 amended for `topolith-tooling` and its layering rule; `62-roadmap` covers 0.2.0 (R-ROAD-01 scope, R-ROAD-02 M12–M15, exclusions renumbered); TL0081 onward for a report on an unknown or absent module and a blocker under `fail-on=blocker` in `reference/90` with their `TopolithCode` constants | Spike recorded; M12 rules, ACs and TL rows written |
| M12.2 | New `topolith-tooling` (JDK, ASM): the class-path model (module and API descriptors, packaged baselines, `db/modules/<id>` scripts, compiled classes) and the call-site index, moving `topolith-maven-plugin`'s `BytecodeIndex` there; the `@Incubating` `ExtractionReport.analyze` API; Markdown and JSON writers (`report-version: 1`); an ArchUnit rule keeping `topolith-tooling` off every runtime module | M12.2-owned ACs; `topolith:verify` unchanged |
| M12.3 | Blocker findings: frozen non-API reference in either direction, prohibited contract or event type (the D-56 name list moved to `topolith-core` so the ArchUnit rule and the report share it), unroutable contract method (TL0026 and TL0044 conditions), shared table (exact `@Table`/`@Entity`/default-naming match, and a migration outside `db/modules/<id>` touching a module table); a fixture product under `topolith-tooling`'s tests seeding one case per kind | M12.3-owned ACs; each blocker fixture found, no other blocker |
| M12.4 | Cost and info findings: call sites that become remote (both directions, counted), calls in a `@Transactional` method or class, calls inside a backward branch, events that start crossing (with the transports and persistent registry the host's class path has), required peers, audience routes that move; the report's "not visible to bytecode" section | M12.4-owned ACs |
| M12.5 | `topolith:report` in `topolith-maven-plugin` (`-Dtopolith.module`, `-Dtopolith.report.fail-on`, no phase); a CI step reporting the sample's `payment` from `samples/hosts/monolith` with `fail-on=blocker`; docs-site page; CHANGELOG | Sample `payment` reports zero blockers in CI; docs site and CHANGELOG cover M12 |

**Model:** `opus` / `high` for M12.1 (public goal, report format and new module's layering).

**Exit:** the fixture product's report lists every seeded finding and no other blocker (RFC 0001 §10's criterion),
the sample's `payment` reports zero blockers, `topolith-tooling` is on no runtime module's class path, and every M12
TL code is raised by a test.

## 14. M13 — Recorded call evidence

Builds RFC 0005 R-3 (D-213).

| Slice | Contents | Done when |
|---|---|---|
| M13.1 | Spike first (RFC 0005 spike 2: a parent `topolith.module.call` observation is visible to a handler in internal and loopback mode); a failed spike stops the slice for an owner decision. Spec: R-REP-03 recorded findings in `api/17-report.md`, the recorder in `test/21-test-helpers.md` (new R-TEST rule), their ACs and any TL code | Spike recorded; M13 rules and ACs written |
| M13.2 | The recorder in `topolith-spring-test`: an `ObservationHandler` on `topolith.module.call`, on with `topolith.test.record-calls=true`, writing `target/topolith/calls/<test class>.jsonl` (caller, callee, contract method, count, largest count per root call, in-transaction count, nested calls); nothing written when off; INV-2 test that a `none` module gets no entry | M13.2-owned ACs |
| M13.3 | The report reads recorded files: chatty calls (`topolith.report.chatty-threshold`, default 10), bounce-back chains, measured volume ranking the static call sites, each naming its test; a malformed file fails the goal naming it; the sample's mode-matrix run records calls and the CI report step reads them; docs; CHANGELOG | M13.3-owned ACs; docs site and CHANGELOG cover M13 |
| M13.4 | RFC 0005 amendment (record every eligible call whatever thread starts it, explicit attribution, never inferred from the number of running tests) and spec: D-230 and the decisions it needs, R-TEST-07 rewritten (test-invocation identity, recorder-only propagation, audit of unattributed, late and conflicting starts, finalization, exclusive-context sessions), D-227 recorded file v2 with version, provenance and audit, R-REP-03 coverage, TL0084 in `reference/90` with its `TopolithCode` constant, AC-TEST-40..49 and AC-REP-32..35; the amendment stops for owner acceptance | RFC amendment accepted; rules, ACs and TL row written |
| M13.5 | Recorder core: an identity per test invocation, a recorder-private context registry (`context-propagation`), recorder ancestry kept after the parent observation stops, recorded file v2 with the audit, finalization and verification that fails a run with unresolved attribution (TL0084), recording requested without a usable observation registry fails setup; concurrent tests and cached contexts never exchange identities; the Maven plugin's prepare and finalize recording goals (generated run id, run claim, Surefire/Failsafe property wiring, sealing the manifest after the test JVMs exit) | M13.5-owned ACs (AC-TEST-44, -45, -47, -49, -50, -51) |
| M13.6 | HTTP: test-client adapters for `TestRestTemplate`, `WebTestClient` and `MockMvc` carrying the invocation token per request, a test-only server filter restoring recorder scope (servlet async dispatch included), an explicit adapter for unmanaged clients; a missing or invalid token is an audited start | AC-TEST-40 |
| M13.7 | Asynchronous work: `@Async` and Spring executors decorated at submission (existing decorators kept), captured `CompletableFuture` wrappers, `@Scheduled` ticks recorded as unassigned context activity unless run in an explicit scope, in-process event delivery (after-commit kept) and a broker-side correlation adapter or consumer scope | AC-TEST-41, -42 |
| M13.8 | WebFlux (identity and ancestry in the Reactor Context, only recorder state restored), exclusive-context recording sessions, the recorder on/off parity suite across modes | AC-TEST-43, -46, -48 |
| M13.9 | The report reads recorded file v2: coverage counts and attribution policy in Markdown and JSON, legacy files report coverage unknown, unresolved or unfinalized evidence fails with TL0084, unattributed volume never becomes a test-named finding; the sample's inherited `POST /user/orders` test records its user-to-payment row; docs; CHANGELOG | AC-REP-32..35; docs site and CHANGELOG cover the amendment |

**Model:** `opus` / `high` for M13.1 and M13.4 to M13.8 (observation semantics, propagation and parity across modes,
activation); architect review at the gate.

**Exit:** a fixture with a call in a loop and a bounce-back chain shows both as recorded costs naming their tests, the
recorder off writes nothing, a `none` module has no recorder entry, calls started on an embedded-server request thread,
an executor and a reactive hop are recorded under the test that caused them, and no eligible start goes unaccounted
(attributed, or counted in the audit).

## 15. M14 — Topology as configuration

Builds RFC 0005 Part T (D-215 to D-217).

| Slice | Contents | Done when |
|---|---|---|
| M14.1 | Spike first (RFC 0005 spike 3: the generated property source is seen by the AOT processor and the actuator's origin lookup, and Boot's origins tell a packaged config file from an outside source); a failed spike stops the slice for an owner decision. Spec: new child file `api/18-topology.md` (R-TOPO-01 file, R-TOPO-02 generation, R-TOPO-03 build checks, R-TOPO-04 runtime source, and their ACs); R-MODE-01 and the actuator rule amended; the build-time and startup TL codes in `reference/90` with their `TopolithCode` constants | Spike recorded; M14 rules, ACs and TL rows written |
| M14.2 | `topolith-tooling`: the `topology.yml` model and parser (SnakeYAML, `version: 1`, unknown keys fail), `service:` resolution to `service-id` or `url`, the checks that read only the file | M14.2-owned ACs |
| M14.3 | `topolith:generate` (phase `process-classes`, `topolith.deployable` defaulting to the artifact id): the class-path checks (known module missing, listed module without descriptor, required module `none`), `META-INF/topolith/topology.properties` with the deployable name and file hash; a host without the goal unchanged | M14.3-owned ACs |
| M14.4 | `topolith-spring-boot`: the `EnvironmentPostProcessor` adding the generated resource at lowest precedence, the startup failure on a disagreeing packaged config file, outside sources winning, each mode's origin in the `topolith` actuator endpoint; an AOT host built from the file passes the drift check; INV-2 test that a `none` module gets no generated key beyond its `mode` | M14.4-owned ACs |
| M14.5 | `topolith:report -Dtopolith.target=<deployable>`; `samples/topology.yml` drives the sample hosts and `payment-service`, their `application.yml` keeping the other settings; docs-site page; CHANGELOG | Sample suites, native job and mode matrix green from the file; docs site and CHANGELOG cover M14 |

**Model:** `opus` / `high` for M14.1 to M14.4 (activation, INV-3, INV-4, INV-9, the actuator payload); architect
review at the gate.

**Exit:** every sample host starts from `samples/topology.yml` and passes its suite, each build check and the startup
conflict fail with their TL codes in tests, outside sources override with their origin shown, an AOT host built from
the file passes the drift check, and a host without the file is unchanged.

## 16. M15 — Kubernetes output and 0.2.0

Builds RFC 0005 Part K (D-218) and releases 0.2.0.

| Slice | Contents | Done when |
|---|---|---|
| M15.1 | Spec: R-TOPO-05 and its ACs. `<kubernetes>true</kubernetes>` writes `target/topolith/kubernetes/<deployable>-service.yaml` (named by `service-id`, `port:` default 8080, selector `app.kubernetes.io/name`) and `target/topolith/helm/<deployable>-values.yaml` for each deployable exposing a module; nothing for a deployable that exposes none; output parsed back and checked against the file in tests | M15.1-owned ACs |
| M15.2 | Docs-site Kubernetes section; the roadmap page (0.2.0 released scope, legacy adoption as 0.3); CHANGELOG 0.2.0 section; release checks per R-BUILD | Release checks green; docs site and CHANGELOG cover 0.2.0 |

**Exit:** the sample's serving deployables get a `Service` and values fragment whose names match each host's
`remote.service-id`, and 0.2.0 is ready to tag on the owner's decision.

## 17. M16 — Module configuration files

Release 0.3.0 (D-255) starts here. Builds RFC 0006 Part C (D-256, D-257).

| Slice | Contents | Done when |
|---|---|---|
| M16.1 | Spike first (RFC 0006 spike 1: a property source the topology post-processor adds after config-data loading sits below `application.yml`, is visible to AOT and the actuator's origin lookup, and `<id>-<profile>.yml` resolves for active profiles); a failed spike stops the slice for an owner decision. Then `<revision>` to `0.3.0-SNAPSHOT`; spec: R-CONF-01 and its ACs in `api/11-modes-activation.md`; `62-roadmap` covers 0.3.0 (R-ROAD-01 scope, R-ROAD-02 M16–M19); TL0093 (key outside `<id>.`) and TL0094 (root `application.*` in a module's descriptor root) in `reference/90` with their `TopolithCode` constants | Spike recorded; M16 rules, ACs and TL rows written |
| M16.2 | Loading: `config/modules/<id>.yml`/`.properties` and profile variants for `internal` and `loopback` modules, below config data and the generated topology, in host module order, named `topolith module config '<id>' [<resource>]`; AOT records the set; INV-2 test that `none` and `external` load nothing | M16.2-owned ACs |
| M16.3 | Checks: TL0093 naming file, key and target; TL0094 for every module with a descriptor whatever its mode; the sample `payment` moved to `config/modules/payment.yml`; legacy-adoption guide step 3; CHANGELOG | M16.3-owned ACs; sample green |

**Model:** `opus` / `high` with an architect review (activation, INV-2, INV-4, AOT).

**Exit:** a module file is loaded only for `internal` and `loopback` modules, a host value wins, both TL codes are raised
by a test, and an AOT host carries the same sources.

## 18. M17 — The `adopt` goal

Builds RFC 0006 Part A (D-258, D-259).

| Slice | Contents | Done when |
|---|---|---|
| M17.1 | Spike first (RFC 0006 spike 3: copying Flyway's history into the module's tracking table lets Flyway validate and skip every moved script on a database built by the old layout); a failed spike stops the slice. Spec: new child file `api/19-adopt.md` (R-ADOPT-01 goal and output, R-ADOPT-02 checks, R-ADOPT-03 apply) and its ACs; SPEC.md routing row; TL0097 onward for an absent or ambiguous module or contract package, an existing apply target and a `TODO` step under `fail-on=todo` | Spike recorded; M17 rules, ACs and TL rows written |
| M17.2 | `topolith-tooling`: the `@Incubating` adoption analysis and the seven step checks over classes, resources and the effective POM model; Markdown and JSON writers; a legacy-shaped fixture per step in each state | M17.2-owned ACs |
| M17.3 | `topolith:adopt` in `topolith-maven-plugin` (`-Dtopolith.module`, `-Dtopolith.adopt.api`, `-Dtopolith.adopt.fail-on`, `-Dtopolith.adopt.apply`); apply writes `package-info.java`, moves the scripts and writes `<id>-history.sql` (Flyway and Liquibase), refusing on an existing target; a test applying the SQL to a database built by the old layout | M17.3-owned ACs |

**Exit:** every step reports `DONE`, `TODO` and `NOT_APPLICABLE` on its fixture, apply is idempotent and refuses an
existing target, and the history SQL runs no migration twice.

## 19. M18 — Data-ownership checks

Builds RFC 0006 Part O (D-260 to D-263, D-282 to D-288).

| Slice | Contents | Done when |
|---|---|---|
| M18.1 | Spike first (RFC 0006 spike 2: the SQL parser reads every statement Hibernate 7 and Spring Data JDBC emit for the samples on H2 and PostgreSQL, and the `topolith.module.call` observation is current on the thread that flushes at commit in internal and loopback mode); a failed spike stops the slice. Spec: R-ARCH-08 and the R-ARCH-03 `table` line in `test/20-boundaries.md`, R-REP-03's recorded tables, their ACs; TL codes for a cross-owner statement and an unparsed statement under `unparsed=fail`; TL0030 extended | Spike recorded; M18 rules, ACs and TL rows written |
| M18.2 | Ownership model in `topolith-core`/`topolith-tooling` (entity tables, `db/modules/<id>` DDL); the `topolith-spring-test` `DataSource` wrapper and listener under `topolith.test.data-ownership`, attribution per R-ARCH-08 (D-282); `JdbcTemplate`, native-query and flush-at-commit fixtures; production contexts get no wrapper | M18.2-owned ACs |
| M18.3 | The `table` baseline (one explicit `warn` freeze, shrink-only); recorded cross-owner hits and `SHARED_TABLE` with `source: recorded`; docs-site data-ownership page; CHANGELOG | M18.3-owned ACs |

**Model:** `opus` / `high` (attribution in every mode, parity of the check in internal and loopback).

**Exit:** a cross-owner statement fails in internal and loopback mode with module, table, owner and calling frame,
a baselined one passes and can't come back once removed, and the report lists a recorded shared table.

## 20. M19 — Pilot and 0.3.0

Builds RFC 0006 Part P (D-264) and releases 0.3.0.

| Slice | Contents | Done when |
|---|---|---|
| M19.1 | `samples/legacy/inventory-service` (legacy-shaped: root `application.yml`, `db/migration`, controllers at `/items`, its own `DataSource`); a CI step running `topolith:adopt` against a committed expected report | CI checks the expected report |
| M19.2 | The adopted `samples/legacy/inventory` (`-api`, `-module`, `-service`) running standalone and in the monolith with the same contract tests; its history SQL bringing a legacy-built database up to date | Both runs green in CI |
| M19.3 | Legacy-adoption guide rewritten around the goal; the roadmap page (0.3.0 released scope); CHANGELOG 0.3.0 section; release checks per R-BUILD | Release checks green; docs site and CHANGELOG cover 0.3.0 |

**Exit:** the legacy sample is bundled into the monolith and still runs standalone (RFC 0001 §10's criterion), and
0.3.0 is ready to tag on the owner's decision.

## 21. M20 — Boot names, event delivery and release safety

Release 0.4.0 (D-305) starts here. It adds no feature: each slice removes one shared cause of defects and adds the
check that keeps it out. Rules for every slice in M20–M23: write the failing test first and drop the item if it passes;
move every occurrence onto the shared helper, never patch one place; the new check must fail on the old code; a new
startup failure gets its TL row first (INV-10) and a line in the 0.4.0 upgrade notes.

| Slice | Contents | Done when |
|---|---|---|
| M20.1 | Spring Boot 4.2 names: the AMQP transport is ordered after Boot's current RabbitMQ auto-configuration; the internal gateway target takes the error page from the registered `ErrorPageRegistrar` beans, under a servlet path too, and keeps the original status. A name contract test: every class name in `afterName`, `beforeName` and `@ConditionalOnClass(name=)` and every property key main code reads exists on the supported Boot line, R2DBC, MongoDB and MyBatis included | A host with Boot's own `RabbitTemplate` has the transport; the internal and loopback error responses match; the contract test fails with an outdated name |
| M20.2 | Event delivery around startup: a Cloud Stream send waits, at most `sendTimeout`, for the running context; Kafka inbound commits its starting position and a new group reads from the earliest offset. A transport contract test for every `EventTransport`: a send from another thread before the context runs, and events published while the listener host is down (Kafka on a real broker with no `auto.offset.reset`) | Restart republishing passes 200 runs in a row; no event is skipped |
| M20.3 | Release safety: the release bundle is checked before the first uploading step; a module script at or below the Flyway baseline fails startup (TL0020) | A dry run fails on a bad bundle; a `V0__` script fails startup naming the file |

**Model:** M20.2 `opus` / `high` (delivery guarantees, INV-4 and INV-6).

**Exit:** both contract tests run in CI, and no release step can publish an unchecked bundle.

## 22. M21 — Identity, persistence, calls and events

M21.1 comes first; M21.2, M21.3 and M22.2 build on its helpers.

| Slice | Contents | Done when |
|---|---|---|
| M21.1 | Shared identity: a `ClasspathRoot` value (decoded once; knows `BOOT-INF/classes`, `WEB-INF/classes` and split class and resource roots), one resource-owner lookup used by TL0007, TL0020 and TL0043, `Topology.isApiClass`, dashless id collisions over module and API ids, and one module scanner that rejects a `META-INF/spring.components` index. ArchUnit rules keep root comparison and scanner construction in the helpers | A layout matrix passes for a plain JAR, an executable JAR, an exploded archive, split directories and a path with accents, spaces and brackets, on Linux, macOS and Windows |
| M21.2a | Flyway and Liquibase checks read what will run: the host changelog with its real resource accessor, parameters and physical paths; module runners decide from the complete bean registry; an ambiguous host runner fails; unrecognised files and unreadable resources under `db/modules` fail. Fixed-name Boot resources of a module follow D-306 | A `none` module JAR holding every fixed-name resource leaves no trace; a packaged-JAR smoke test per migration tool is green |
| M21.2b | Repositories and MyBatis: repository registrars decide from the complete bean registry; MyBatis keeps the host's session template and backs off for a module's own scan | A module's repositories and mappers register once with a host's or a module's own configuration, in any order |
| M21.3 | Calls and refresh: one contract-method resolver (bridge and generics aware) for every caller; `remote.url` checked at startup by the refresh rule; the transaction boundary always present and deciding at call time; a mapped HTTP interface keeps the contract's exceptions and observation keys; refresh compares resolved values; a switched-off auto-configuration and a missing exception resolver fail startup | The parity matrix passes with a generic contract, a mapped interface, a scoped provider and a parent-context transaction manager; every refresh case passes by direct key and through a placeholder |
| M21.4a | Events: startup fails when an active listener accepts a cross-module event its descriptor doesn't list, or relies on `@Async` that isn't enabled; a retried listener keeps its call context; the Kafka adapter builds its own `String` clients; failing inbound listeners are logged at a bounded rate | A placement test with a supertype listener fails with its TL code; the M20.2 transport contract covers a failing listener and context headers |
| M21.4b | Loopback and gateway: loopback verifies the server that answers; first-request state is resolved lazily; cookies keep all attributes; the internal target follows D-307, and an error page that answers asynchronously is answered 502; the TL0053 host-route check covers `PathMatcher` mappings, deeper overlapping patterns and the router's own case rules; both targets strip the client prefix by the router's case rules | Loopback never accepts another server's answer; a clashing host route of each kind fails with TL0053; a host outside Tomcat fails startup with its TL code |

**Model:** `opus` / `high` (activation INV-2, parity INV-6, loud failure INV-4); `architect-review` required at the gate.

**Exit:** the layout matrix, the leave-no-trace test and the extended parity matrix run in CI.

## 23. M22 — Adoption and table ownership

| Slice | Contents | Done when |
|---|---|---|
| M22.1 | `topolith:adopt` and the Maven goals: one per-profile settings reader with canonical keys; a setting or location that can't be read is `TODO`, never `DONE` or `NOT_APPLICABLE`; profile-only scripts are never moved; callbacks move with their scripts; a provenance file keeps the old layout for later runs; history SQL uses the tools' real default table names and every stored `FILENAME` form, and ends with a row check; generated source roots and missing output directories are handled | A key matrix (base only, profile only, equal, different) passes for every step-5 setting; generated SQL runs on MySQL, MariaDB and PostgreSQL schemas built by the real tools |
| M22.2 | One `TableIdentity` in `topolith-core` for the report and the runtime check (case, quoting, catalog and schema per dialect); entity tables from Hibernate's mapping model when it is present; module migrations and host classes included in the report; the SQL tokenizer flags a file it lost track of; an unresolved `DataSource` or claim is named in the summary | A table-driven test covers each supported dialect; a claim that matches no real table is reported |

**Model:** M22.2 `opus` / `high` (new core type shared by the report and the runtime check).

**Exit:** the report and the runtime check agree on one table for every row of the dialect matrix. A name that differs
only in case is reported as shared, since that is the safe side where the server is case-sensitive.

## 24. M23 — Test support and 0.4.0

| Slice | Contents | Done when |
|---|---|---|
| M23.1 | Test helpers: an ownership violation is recorded and fails the test even when the code under test swallows it; by-value skips the round trip only for a scalar declared as itself; in-memory transports and mock servers reset between methods through one internal contract; mode annotations work as meta-annotations; property conflicts use relaxed names; the mock server records the query | Contract tests for a swallowed violation and for state between methods pass |
| M23.2a | Call recording lifecycle: a failed class doesn't stop later ones; the recorder never throws into application code; a Spring test class without an attached recorder fails instead of reporting zero calls; R-TEST-07 follows D-308 | A contract test drives every recorder callback in a failed and a closed run |
| M23.2b | Call recording capture: thread state is saved and restored; long-lived tasks, empty selections and redirects are handled | A contract test covers each executor and HTTP client path the recorder wraps |
| M23.3 | Fixtures, CI and samples: every random-port fixture binds `127.0.0.1`; the acceptance audit derives shipped slices from tags and the two criteria without a test get one; the payment and order samples keep their data consistent | CI rejects a random-port test without `server.address` and a pending criterion in a tagged milestone |
| M23.4 | One internal prefix matcher for every public `RequestMatcher` and the gateway source gate: servlet path, the host's path parser and MockMvc | A matcher contract test passes over each of those settings and a context path |
| M23.5 | Upgrade notes, docs site, roadmap and CHANGELOG for 0.4.0; release checks per R-BUILD. A code audit of everything changed since 0.3.1 comes before the tag | Release checks green; every new startup failure is in the upgrade notes; no critical or high audit finding is open |

**Model:** M23.4 `opus` / `high` (route coverage).

**Exit:** the full verify passes three times in a row without test reruns, every new check runs in CI, and 0.4.0 is
ready to tag on the owner's decision.
