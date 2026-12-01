# RFC 0004 — Native images and mode-aware events in 0.1.0

- **Status:** accepted
- **Affects:** R-ROAD-01, R-ROAD-02, R-MODE-01, R-MODE-06, R-DESC-*, R-VAL-04, R-TEST-04, R-TEST-05, R-BUILD-01;
  D-5, D-19, D-118, D-120, D-128; RFC 0001 §7, §9, §10; INV-2, INV-4, INV-6, INV-7, INV-9 (applied, not changed)
- **Decisions:** N-1 to N-5 and E-1 to E-9 below, recorded as D-170 to D-183, and the release scope as D-184
  (`docs/spec/reference/92-decisions-questions.md`)
- **Discussion:** none (owner decision)

## Summary

This RFC moves two later rows of RFC 0001 §10 into 0.1.0. They are the "0.2" native-image work that D-5 deferred and
the "0.3" mode-aware events row:

- **Native and AOT (N-1 to N-5).** A host built with Spring AOT or as a GraalVM native image works with Topolith. The
  build records each module's mode, and startup fails if the runtime configuration asks for different ones (INV-9).
  The D-128 listed-contract set moves into generated code. A `topolith:verify` Maven goal checks a hand-written
  descriptor against bytecode (D-19). CI builds and tests the sample monolith as a native image.
- **Mode-aware events (E-1 to E-9).** A module declares its events with `@TopolithEvent` on a type in its `*-api`.
  - When publisher and listener share a process, delivery is the normal Spring application event.
  - When they don't, delivery goes through a public `@Incubating` externalization SPI. Built-in adapters:
    - Spring Modulith event externalization, outbound through the transactional outbox;
    - Spring Cloud Stream;
    - Topolith-owned inbound for Kafka and AMQP.
  - A test-only in-memory transport lets loopback exercise the remote path without a broker.
  - An event that would be lost fails startup.

## Motivation

- **Events are lost silently today.** Topolith does not inspect events (`docs/site/docs/events.md`). When a listener's
  module turns `external`, its in-JVM events are no longer delivered and nothing reports it. This is RFC 0001 §12's
  risk 5, the top migration pain the RFC cites. It is also the one place where 0.1.0 would break INV-4's promise that
  nothing is silently ignored.
- **Native images are deferred on a path that already leaks.** D-128 reads `package-info.class` as a class-path
  resource, which a native image does not have. So a native host today loses listed contracts without an error.
  INV-9 already says "fixed at build time for AOT and native images", but nothing enforces it.

## Design

### Part N — Native images and AOT

**N-1. Modes are recorded at build time.** Topolith's `BeanFactoryInitializationAotProcessor` writes each module's
resolved mode, its `expose` set and its listed audiences into generated code.

- With AOT on, startup resolves the same keys from the runtime environment and compares them with the recorded
  values. Any difference fails startup with a new TL code that names the module, the recorded value and the runtime
  value.
- Endpoints (`url`), timeouts and resilience settings stay runtime. Only the topology is fixed, with two exceptions
  that Spring Cloud imposes under AOT:
  - **No refresh.** Spring Cloud's `RefreshScope` cannot be generated ahead of time. Resilience4J's refresh-scoped
    registry fails AOT processing unless `spring.cloud.refresh.enabled=false`. So an AOT host reads these settings at
    startup and does not refresh them (R-EXT-18 onward does not apply). Topolith's AOT processor fails the build with
    a TL code when refresh is still on, naming the property.
  - **Service ids are fixed.** Spring Cloud LoadBalancer creates a child context per service id, and under AOT it
    can do that only for ids listed in `spring.cloud.loadbalancer.eager-load.clients` at build time. An unlisted id
    fails each call at runtime. The AOT processor adds each external module's `service-id` to that list, records it
    with the topology, and the drift check covers it.

**N-2. Generated code replaces class-path scanning.**

- The D-128 listed `provides` set is written into generated code, so a native host never reads `package-info.class`.
- So is each descriptor's content, with the descriptor resources kept as a hint for the actuator.
- An AOT host with a hand-written descriptor and no generated set fails at build time rather than at runtime.

**N-3. Runtime hints.** A `RuntimeHintsRegistrar` registers what Topolith needs, for every module that is not `none`
(INV-2):

- the descriptor resources;
- JDK proxies for the by-value proxy. Spring's HTTP service registry already hints the external clients' proxies,
  since Topolith's registrar runs at build time;
- the members `Resilience4jAdapter` reads reflectively for TL0003 (`getConfigurations()` and
  `circuitBreakerCustomizers`). Without them a native host fails at startup with TL0041;
- Jackson binding for contract and event types;
- the declared exceptions and ProblemDetail mapping;
- the actuator payload types.

A `none` module contributes no hint. A test checks the generated hint files for that.

**N-4. The `topolith:verify` goal (lifts D-19).** A new `topolith-maven-plugin` module adds a goal bound to `verify`.
It checks a hand-written descriptor's `package`, `provides`, `requires`, `audiences` and `publishes` against the
module's compiled classes, and fails the build with a TL code per mismatch. A generated descriptor passes trivially.
Gradle is later.

**N-5. CI.** A native job builds `samples/hosts/monolith` with GraalVM's `native-maven-plugin` and runs the payment
contract tests against the binary. A JVM job runs the same suite with `spring.aot.enabled=true`. Native support
covers the servlet stack, the optional Spring Cloud module, audiences and events. Exceptions found during the build
are listed in `roadmap.md`, never left implicit. The first two are known: no refresh, and service ids fixed at build
time (N-1). The native build needs about 5 GB of memory (5.15 GB peak RSS for a minimal Spring Cloud host), so the
CI runner must have at least 7 GB.

### Part E — Mode-aware events

**E-1. Declaration.**

- `@TopolithEvent` (public, `@Incubating`, type-level) marks an event type in a module's api packages.
- The processor records the module's `publishes` (its `@TopolithEvent` types) and `listens` in the descriptor. A
  module listens to an event when one of its `@EventListener`, `@TransactionalEventListener` or
  `@ApplicationModuleListener` methods takes another module's `@TopolithEvent` type.
- Both fields are optional and unknown to older readers (D-27).
- New TL failures:
  - `@TopolithEvent` outside an api package;
  - a listener on an undeclared module's event (as for `requires`);
  - an event type that does not round-trip as JSON (checked as D-119 checks contract types).

**E-2. Listener semantics (INV-6).** A listener for another module's event must be after-commit and asynchronous:

- `@ApplicationModuleListener`, or
- `@TransactionalEventListener(phase = AFTER_COMMIT)` together with `@Async`.

Anything else fails startup in every mode, the monolith included, so internal-mode tests cannot pass on behaviour that
breaks once the module is extracted. Order is not guaranteed in any mode, and listeners must tolerate duplicates.
Same-module listeners are unaffected.

**E-3. Delivery by placement.**

| Publisher module | Listener module | Delivery |
|---|---|---|
| internal | internal | in-process Spring event; with Modulith, its Event Publication Registry |
| internal | external | the publisher's host externalizes (E-5); the listener's host receives through its inbound (E-6) |
| internal or external | loopback | through the transport even in one JVM (D-120); the in-process copy is suppressed |
| `none` | any | no subscription. Not a lost event: nothing publishes |
| any | `none` | no listener, subscription, consumer group or destination (INV-2) |

The loopback in-process copy is suppressed by an `EventListenerFactory` decorator, not by replacing Modulith's
multicaster. It is ordered before Modulith's externalization listener factory and does two things:

- For a crossing event, a listener accepts only envelopes delivered by the inbound.
- An externalizer never accepts an inbound copy, so a loopback event is not externalized a second time.

The inbound marks what it delivers with an `ApplicationEvent` subtype, and the decorator checks it in `shouldHandle`.
Modulith's `ConditionalEventListener.supports` sees only the payload, so it cannot make this check. A failed inbound
publication is resubmitted to its stored listener by listener id. That path skips the decorator and reaches only that
listener, which is the intended behaviour.

**E-4. The SPI.** `EventTransport` (public, `@Incubating`, `io.github.rey5137.topolith.spring.boot`) has two halves:

- outbound: hand over a serialized envelope (event type, module id, payload, context headers under D-90's encoding)
  from the outbox;
- inbound: register a subscription for an event type and deliver received envelopes.

A host with more than one transport bean and no `topolith.events.transport=<bean name>` fails startup. Topolith never
picks one (INV-4).

**E-5. Outbound: when a host externalizes.** A host externalizes every `@TopolithEvent` of its internal modules
whenever a transport is present. A host with no transport delivers in-process only, which is the monolith case. The
default destination is the event type's name, overridable per event with `topolith.events.destinations.<type>`.

- **Outbox required.** A host that externalizes needs Spring Modulith's persistent Event Publication Registry.
  Without it startup fails, with no opt-out in 0.1.0.
- **The Modulith adapter** supplies Topolith's `EventExternalizationConfiguration`. A host that defines its own fails
  with a TL code unless it composes Topolith's, which the docs show.
- **The Cloud Stream adapter** is a Modulith `EventExternalizationTransport` over `StreamBridge`, run by Modulith's
  registry-backed `EventExternalizerModuleListener`. The publication is recorded in the publishing transaction, and
  `StreamBridge.send` runs after commit on the listener's thread. A failed send leaves the publication failed, and
  resubmission sends it again. Nothing calls `StreamBridge` directly from a publishing thread. Both types sit in
  Modulith's `events.support` package, so the adapter is tested against each supported Modulith version.

**E-6. Inbound: an inbox.** For each event its internal modules listen to and whose publisher is not internal in the
same host, the listener's host subscribes through the selected transport:

- Kafka: a `spring-kafka` listener container. The consumer group is the host's `spring.application.name` plus the
  listening module.
- AMQP: a `spring-amqp` queue per host and module, bound to the destination exchange.
- Cloud Stream: a functional consumer binding.

A received envelope is deserialized, restores the call context (D-90) and is published inside a local transaction,
so the registry records it under each listener's id and `@TransactionalEventListener` listeners fire. An
`@ApplicationModuleListener` then runs after commit, asynchronously and in its own transaction. The broker message is
acknowledged after the inbound transaction commits. From then on the registry owns redelivery to the listener, which
gives at-least-once delivery.

**E-7. The listener-side check.** It extends D-118's version handshake. The publisher module's host reports which
events it externalizes and through which transport. When the listener's host finds that the publisher does not
externalize an event it listens to, or uses another transport, it reports a warning TL code once per event, as
D-118's readiness warning does. It is a warning because the remote host may be mid-deploy.

**E-8. What fails at startup.** Each of these fails with the publisher, the listener and what is missing:

- a crossing event with no transport, on either side (D-120's code);
- no inbound for a subscribed event;
- the in-memory transport selected outside a test, or with an `external` crossing;
- the checks in E-1, E-2, E-4 and E-5.

**E-9. Test support.** `topolith-spring-test` ships an in-memory `EventTransport`. It JSON round-trips every
envelope and runs the real inbound path, so `TopolithPlacementTest` and the mode matrix cover crossing events
without a broker. It can also inject duplicates and reordering, as latency and fault injection do for calls
(R-EXT-10). By-value checks apply to events in internal mode too (D-119). The Kafka and AMQP adapters get
Testcontainers integration tests, and the Cloud Stream adapter uses its test binder.

### Layering (INV-7)

| Piece | Module | Guard |
|---|---|---|
| `@TopolithEvent` | `topolith-core` | none (JDK only) |
| `EventTransport` SPI, startup checks, `EventListenerFactory` decorator | `topolith-spring-boot` | none |
| Modulith adapter, Kafka and AMQP inbound | new `topolith-events` (RFC 0001 §4 name) | `@ConditionalOnClass` per broker and for Modulith |
| Cloud Stream adapter | `topolith-spring-cloud` | `@ConditionalOnClass(StreamBridge)` |
| In-memory transport | `topolith-spring-test` | test only |
| AOT processor and hints | each module that owns the hinted types | none |
| `topolith:verify` | new `topolith-maven-plugin` | — |

### Milestones

- **M10, native and AOT:** N-1 to N-5. It goes first, because events add types that need hints.
- **M11, events:** E-1 to E-9. It is split into declaration and checks, the SPI with in-memory test transport and
  loopback, the Modulith adapter with Kafka and AMQP inbound, the Cloud Stream adapter, then the sample and docs.
  The sample's hybrid host gains an `OrderPlaced`-style event from payment to user over Kafka.

### New ids (numbered at acceptance)

- **Rules:**
  - R-AOT-01 (recorded topology and drift);
  - R-AOT-02 (generated sets and hints);
  - R-BUILD amendment (the verify goal and the plugin module);
  - R-EVT-01 to R-EVT-06 (declaration, listener semantics, placement, SPI, outbound, inbound) in a new child file
    `api/15-events.md`;
  - amendments to R-DESC (`publishes`, `listens`), R-MODE-06 (D-120 applied), R-VAL-04 (the handshake) and R-ROAD-01.
- **TL codes** (TL0063 onward):
  - AOT topology drift;
  - AOT host without a generated listed set;
  - AOT build with Spring Cloud refresh on;
  - verify-goal mismatch;
  - misplaced `@TopolithEvent`;
  - listener on an undeclared module's event;
  - non-round-trip event type;
  - cross-module listener not after-commit async;
  - crossing event without transport;
  - several transports without selection;
  - externalizing host without a persistent registry;
  - host-defined `EventExternalizationConfiguration`;
  - in-memory transport outside tests;
  - publisher not externalizing a listened event (warning).
- **ACs:** each rule gets an INV-2 test (a `none` module leaves no hint, subscription, consumer group, destination
  or listener). Events get a placement-parity test (internal and loopback, in memory) and the RFC 0001 §10 exit
  criterion: an event crosses payment→user the same way in monolith and hybrid. The native job passes the monolith's
  payment suite.

## Compatibility

Nothing released breaks. 0.1.0 is not tagged (D-133), and this RFC ships in it.

- `@TopolithEvent`, `EventTransport` and the `topolith.events.*` keys are new and `@Incubating`.
- `publishes` and `listens` are optional descriptor fields (D-27).
- A host with no `@TopolithEvent` and no transport behaves as before, apart from E-2. That check applies only to
  listeners of another module's `@TopolithEvent` type, and no such type exists before this RFC.
- AOT and native support is additive: a JVM host without AOT is unchanged.

This amends:

- D-5 (native is in 0.1.0);
- D-19 (the goal ships);
- D-120 (built now);
- RFC 0001 §7's adapter list (Kafka and AMQP inbound named);
- RFC 0001 §10 and `docs/site/docs/roadmap.md` (the 0.2 and 0.3 rows fold into 0.1.0).

## Alternatives

- **Topolith HTTP push**, posting events to the listener host's route. Rejected:
  - Routing is inverted. A publisher host cannot see listener modules in other services, and adding a listener
    would mean redeploying every publisher host.
  - It needs its own outbox, which RFC 0001 §7 rules out.
  - It adds a framework-owned route and its security surface.
- **Modulith adapter only, Cloud Stream later** (the architect's recommendation). Smaller, but the owner wants both
  adapters in 0.1.0.
- **Per-host externalization list.** It is explicit, but a missed entry loses events in another service with no
  error.
- **Warn on synchronous cross-module listeners.** Easier adoption, but internal-mode tests would pass on behaviour
  that breaks once the module is extracted (INV-6).
- **`@TopolithModule(publishes = …)` lists.** A second list to keep in sync. The marker is on the type that already
  sits in the api package.
- **JVM AOT only, no native CI.** Cheaper, but "native supported" would then be untested.
- **Do nothing.** 0.1.0 ships with silent event loss and a native path that drops listed contracts.

## Unresolved questions

Owner decisions, all accepted on 2026-12-01: the marker on the api type (E-1); after-commit async in every mode (E-2); the Modulith,
Cloud Stream, Kafka and AMQP scope (E-4 to E-6); always externalize, with the listener-side check (E-5, E-7); the
outbox required, with no opt-out (E-5); native with the AOT guard, the verify goal and native CI (N-1 to N-5).

A spike (Spring Boot 4.2.0, Spring Modulith 2.2.0, Spring Cloud 2026.0.0, GraalVM CE 25) confirmed all four
before acceptance:

1. **Inbound republish.** An event that the inbound republishes inside a local transaction gets a JDBC registry entry
   under the listener's id. Its `@ApplicationModuleListener` fires after commit, in its own transaction, and the
   entry completes (E-6).
2. **Cloud Stream from the outbox.** An `EventExternalizationTransport` over `StreamBridge` records the publication in
   the publishing transaction. It sends nothing before commit and sends after it. A failed send leaves the
   publication `FAILED`, and resubmission delivers it (E-5).
3. **Loopback suppression.** The decorator works under Modulith's `PersistentApplicationEventMulticaster`. The
   in-process copy reaches no listener and creates no publication, and the inbound copy is delivered exactly once.
   The spike found one gap: the decorator must also guard the externalizer, or the inbound copy is externalized
   again (E-3). Resubmitting a failed inbound publication reaches the listener and not the externalizer.
4. **Native.** LoadBalancer (`lb://` HTTP service group, and the no-instance message) and Resilience4J (registry,
   `replace`, open state) work in a native image, with three conditions. Refresh must be off, service ids must be
   listed at build time (N-1), and Topolith's reflective reads need hints (N-3). JVM AOT needs the first two as well.
