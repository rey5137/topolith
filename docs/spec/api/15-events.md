# 15 — Mode-aware events

This file specifies event declarations, cross-module listeners, placement, transports, externalization and inbound
delivery. Descriptor fields are specified in `api/10-descriptors.md`; loopback is specified in
`api/11-modes-activation.md`, the event handshake in `api/13-validation-actuator.md`, and layering in
`delivery/61-build-release.md`. Diagnostic meanings are in `reference/90-catalog.md`.

## Rules

### R-EVT-01 — Event declaration

`@TopolithEvent` is a public, `@Incubating`, type-level marker in `topolith-core`, with no Spring dependency. It
marks an event type in its module's api packages. The annotation processor records the module's marked types as
`publishes`, and the event types from other modules accepted by its `@EventListener`, `@TransactionalEventListener`
or `@ApplicationModuleListener` methods as `listens`. Both descriptor fields are optional; an absent or empty list
means none. Descriptors without either field still parse (R-DESC-02, R-DESC-03, D-27).
Listener metadata resolves inherited generic parameters in the concrete listener class, unwraps
`PayloadApplicationEvent<T>` parameters, and reads event classes through composed annotations and their `@AliasFor`
attributes.

A marker outside its module's api packages fails with TL0068. So does a marker on anything but a record or a final,
concrete top-level or static nested class (an interface, annotation, enum, abstract class, non-final class or inner
class), because events are routed by exact class (D-204); the processor, `topolith:verify` and startup check it. A listener on an undeclared module's event fails with
TL0069, as for the descriptor's dependency declarations. In a Spring TestContext, each event an `internal` module
publishes is round-tripped as JSON at publication with the host's `JsonMapper`, the mapper every event transport
uses for payloads. A value that does not survive fails the test with an `AssertionError` carrying TL0070, or logs
TL0045 under `topolith.test.parity=warn` (D-119). The check applies in internal mode too; it is not a startup check
(D-189). Generated hints cover Jackson binding for event types (R-AOT-02, AC-AOT-16); a `none` module contributes
no event hint or activation. Implements D-175, D-183 and D-189. The build-time `publishes` check is AC-BUILD-23,
not a separate event criterion.

- AC-EVT-01 (M11.2): A module can mark an api type with the public, `@Incubating`, type-level `@TopolithEvent`
  without a Spring dependency in `topolith-core`.
- AC-EVT-02 (M11.2): Processing records marked event types in `publishes` and other modules' event types accepted
  by each of `@EventListener`, `@TransactionalEventListener` and `@ApplicationModuleListener` in `listens`.
  Descriptors with and without these fields parse; absent or empty lists mean none (D-27).
- AC-EVT-03 (M11.2, widened by D-204): A misplaced `@TopolithEvent`, or one on an interface, annotation, enum,
  abstract class, non-final class or inner class, fails with TL0068 naming the type, its module and the api-package
  or kind requirement. A record and a final class are accepted. A hand-written descriptor listing a disallowed kind
  fails with TL0068 in `topolith:verify` and at startup, and a `none` module's entries are not loaded.
- AC-EVT-04 (M11.2): A listener on an undeclared module's event fails with TL0069 naming the publisher, the listener
  and the missing declaration; declaring the dependency permits it.
- AC-EVT-05 (M11.2): A published event value that does not round-trip as JSON fails the test with TL0070 naming the
  publisher, event type and JSON path, including in an all-internal host; under `warn` it logs TL0045 and delivers the
  original; a supported type retains its value.
- AC-EVT-06 (M11.2): A `none` module's event declarations add no runtime hint, listener or other event activation,
  even when its implementation and API artifacts are on the classpath (INV-2).

### R-EVT-02 — Cross-module listener semantics

A listener for another module's `@TopolithEvent` must use `@ApplicationModuleListener`, or
`@TransactionalEventListener(phase = AFTER_COMMIT)` together with `@Async`. Anything else fails startup with
TL0071 in every mode, including the all-internal monolith. Cross-module delivery never depends on synchronous
execution or on the publisher's transaction. Order is not guaranteed in any mode, and listeners must tolerate
duplicates. Same-module listeners are unaffected. Implements INV-6 and D-176.
The check resolves generic listener parameters and Spring payload wrappers. It validates active listener owners
against all known event declarations, including API descriptors of `none` publishers; inactive listener owners
remain excluded (INV-2).

- AC-EVT-07 (M11.2): Both supported cross-module listener forms run asynchronously after the publishing transaction
  commits, including in the monolith; rollback produces no delivery. `@ApplicationModuleListener` runs in its own
  transaction.
- AC-EVT-08 (M11.2): A cross-module listener using plain `@EventListener`, missing `@Async`, or a transaction phase
  other than `AFTER_COMMIT` fails startup with TL0071 naming the publisher, the listener and the required form in
  every placement that activates the listener, including all-internal and loopback placements.
- AC-EVT-09 (M11.2): Same-module listeners retain their Spring semantics and are not rejected by the cross-module
  after-commit and asynchronous check.
- AC-EVT-10 (M11.2): A `none` listening module contributes no listener and receives no event, even when its listener
  classes are present (INV-2).

M11.2 coverage (implemented):

| Criterion | Tests |
|---|---|
| AC-EVT-01 | `EventDescriptorTest.ac_evt_01_*`, `TopolithArchitectureTest.ac_evt_01_*` |
| AC-EVT-02 | `EventDescriptorTest.ac_evt_02_*`, `EventGenerationTest.ac_evt_02_*` |
| AC-EVT-03 | `EventGenerationTest.ac_evt_03_*` |
| AC-EVT-04 | `EventGenerationTest.ac_evt_04_*`, `ac_evt_02_separate_api_artifact_*` |
| AC-EVT-05 | `EventByValueTest.ac_evt_05_*` |
| AC-EVT-06 | `EventByValueTest.ac_evt_06_*`, `EventRuntimeHintsTest.ac_evt_06_*` |
| AC-EVT-07 | `EventListenerCheckTest.ac_evt_07_*` |
| AC-EVT-08 | `EventListenerCheckTest.ac_evt_08_*` |
| AC-EVT-09 | `EventListenerCheckTest.ac_evt_09_*` |
| AC-EVT-10 | `EventListenerCheckTest.ac_evt_10_*` |

### R-EVT-03 — Delivery by placement

Delivery of another module's event follows this table. A `none` row takes precedence: nothing publishes from that
module here, and nothing listens on its behalf. Whenever either side of a cross-module delivery is loopback, the
delivery uses the transport even in one JVM (R-MODE-06, D-120).

| Publisher module | Listener module | Delivery |
|---|---|---|
| internal | internal | In-process Spring event; with Modulith, its Event Publication Registry |
| internal | external | Publisher host externalizes; listener host receives through its inbound |
| internal or external | loopback | Through the transport; the in-process copy is suppressed |
| loopback | internal, external or loopback | Through the transport; the in-process copy is suppressed |
| `none` | any | No subscription: nothing publishes from this module |
| any | `none` | No listener, subscription, consumer group or destination |

An `EventListenerFactory` decorator suppresses the in-process copy for transport crossings. It is ordered before
Spring Modulith's externalization listener factory and does not replace Modulith's multicaster. A crossing listener
accepts only events delivered by the inbound; an externalizer never accepts an inbound copy, so loopback does not
externalize the event a second time. The inbound marks its delivery with an `ApplicationEvent` subtype, checked in
`shouldHandle`. Modulith's payload-only `ConditionalEventListener.supports` cannot perform that check. Resubmitting
a failed inbound publication uses its stored listener id and skips the decorator, reaching only that listener.
Implements D-177.
Inbound copies carry the listening module and reach only that module's listeners (D-192).
The listener decorator preserves ordinary Spring application event types and condition evaluation. Async context
propagation belongs to listener invocations and does not replace host executor beans; transaction-specific factories
load only when `spring-tx` is present (D-195).

- AC-EVT-11 (M11.3): Internal-to-internal delivery uses Spring events, with Modulith's registry when present;
  transport crossings suppress the original in-process copy and accept the inbound copy exactly once per delivery.
- AC-EVT-12 (M11.3): Loopback on either side of a cross-module event uses the transport even in one JVM. The
  decorator runs before Modulith's externalization factory, recognizes the inbound `ApplicationEvent` in
  `shouldHandle`, and prevents an inbound copy from being externalized again without replacing the multicaster.
- AC-EVT-13 (M11.3): Resubmitting a failed inbound publication by listener id reaches only the failed listener,
  despite bypassing the decorator, and causes no further externalization.
- AC-EVT-14 (M11.3): With either publisher or listener `none`, that module contributes no listener, subscription,
  consumer group or destination and there is no delivery for that crossing (INV-2).
- AC-EVT-15 (M11.3): `TopolithPlacementTest` and the mode matrix compare internal and loopback delivery using the
  in-memory transport; payload values, restored context, after-commit asynchronous semantics and tolerance of
  duplicates and reordering agree without relying on a shared transaction.
- AC-EVT-16 (M11.4): Internal-to-external delivery externalizes on the publisher's host and arrives through the
  listener host's broker inbound rather than an in-process listener.
  Covered by `AmqpAdapterTest.ac_evt_16_internal_publisher_externalizes_then_listener_host_receives_inbound`
  (including failed-publication resubmission) and
  `KafkaAdapterTest.ac_evt_16_internal_publisher_externalizes_then_listener_host_receives_inbound`.
- AC-EVT-17 (M11.7): An `OrderPlaced`-style event crosses payment→user with the same observable behavior in the
  monolith and Kafka hybrid sample hosts; the native job also passes the monolith's payment suite.
  The sample uses `PaymentCharged`: user stores an idempotent receipt and exposes the order's `paid` state;
  `AbstractPaymentTest.ac_evt_17_payment_event_marks_user_order_paid` polls that state in each topology.
  Mocked external publishers use a test-only stub transport and emit no events (D-201).

### R-EVT-04 — Transport SPI and selection

`EventTransport` is public and `@Incubating`, in `io.github.rey5137.topolith.spring.boot`. Its outbound half accepts
a serialized envelope from the outbox, carrying the event type, publisher module id, payload and context headers
under D-90's encoding. Its inbound half registers subscriptions for event types and delivers received envelopes.
With multiple transport beans, the host must select one using `topolith.events.transport=<bean name>`; without
selection startup fails with TL0073. Topolith never chooses a winner (INV-4, D-178).

`broker(String destination)` returns the broker family per destination (`kafka`, `amqp`, `in-memory`); equal tokens
mean the same transport. Cloud Stream resolves the destination's binder; a host may mix brokers (D-200).

D-190 fixes the SPI: `send(destination, Envelope)` returns `CompletionStage<Void>` after broker acceptance, in
bounded time. It runs outside a transaction after commit, concurrently and on resubmission; throws or failed stages
leave the publication failed. `supportsInbound()` is read once at startup without contacting the broker.
`subscribe(Map<Subscription, Consumer<Envelope>>)` receives every subscription of the host in one call (D-202), once
during `SmartLifecycle.start`, after all singletons and before the web server, and only when there is at least one
subscription. The map is unmodifiable and iterates in crossing order. The transport starts delivery only inside the
call, once every callback is registered. Its one idempotent close handle is closed on shutdown and stops all
consumption before releasing the callbacks; a record arriving once closing has begun is never acknowledged, and a
callback reached after the host stops throws. A transport that cannot consume throws
`UnsupportedOperationException`. Consumer threads call the
callback; return means the REQUIRES_NEW inbound transaction committed, throws require redelivery without ack.
The immutable `Envelope` fields are `eventType`, `publisherModule`, JSON-string `payload` and D-90 string `headers`;
`Subscription` fields are `eventType`, `destination`, `listeningModule` and `application`, with consumer group
`application + "." + listeningModule`. Event types and default destinations are descriptor binary class names.
Adapters do not re-serialize payload JSON; future envelope metadata uses `topolith-`-prefixed headers.
D-191 captures payload and context on the publishing thread in the envelope publication; resubmission reuses them.
The Cloud Stream adapter supports the Kafka and RabbitMQ binders, plus the test binder. Other binders fail startup
before creating Topolith bindings: TL0077 for inbound and TL0080 for outbound preparation (D-198, D-199).
TL0080 names the publisher module, destination, binder and corrective action, including enabling correlated
publisher confirms for RabbitMQ. After binding, Topolith verifies each Cloud Stream binding (D-206): a failed or
mis-declared consumer binding is TL0077, and a publisher's TL0080 also covers a broker that rejects its exchange or
credentials; a publisher whose broker is unreachable starts and its sends fail until it is reachable.

A crossing without a transport on either side fails startup with TL0072, naming the publisher, listener and missing
transport. This includes loopback, using the same diagnostic as an external crossing (D-120, D-182).

`topolith-spring-test` provides a test-only in-memory `EventTransport`. Every envelope JSON round-trips through the
real inbound path; the transport can inject duplicates and reordering. Selecting it outside a test or for an
`external` crossing fails startup with TL0076. It supports broker-free placement tests, not production delivery
(D-183). Register it explicitly in a by-value test context. Its `hold()` and `release(reverse, copies)` controls
queue and release a batch, including duplicate copies and reversed order; `awaitIdle(Duration)` bounds waits and
surfaces consumer failures, which remain queued per subscription and copy for explicit redelivery. A failed subscriber
does not stop healthy subscribers, and redelivery does not repeat their successful deliveries (D-194).

- AC-EVT-18 (M11.3): The public, `@Incubating` `EventTransport` in
  `io.github.rey5137.topolith.spring.boot` passes the serialized event type, module id, payload and D-90 context
  headers outbound from the outbox, registers inbound event-type subscriptions delivering envelopes, and reports
  the broker per destination through abstract `String broker(String destination)` (D-200).
- AC-EVT-19 (M11.3): A sole transport is used; multiple transport beans without selection fail startup with TL0073,
  naming the candidates and `topolith.events.transport`. Explicit bean-name selection uses only that transport.
- AC-EVT-20 (M11.3): A missing transport on either side of a crossing fails startup with TL0072 naming the publisher,
  listener and missing transport, for external and loopback crossings alike.
- AC-EVT-21 (M11.3): Selecting the in-memory transport outside a test, or with an `external` crossing even in a test,
  fails startup with TL0076 naming the publisher, listener and invalid transport use.
- AC-EVT-22 (M11.3): The in-memory test transport JSON round-trips every envelope through the real inbound, can
  redeliver a duplicate request and reorder deliveries, and exercises a listener that tolerates both without
  relying on event identity or delivery order.
- AC-EVT-23 (M11.3): A `none` module neither requires a transport nor registers a subscription or destination; its
  presence does not create transport resources or a listener (INV-2).
- AC-EVT-43 (M20.2): Each production transport delivers a send from a second thread during publisher refresh.
  After a listener subscribes and closes without receiving anything, a new host of the same group receives every
  event published during downtime. For Kafka, wait for partition assignment before closing and check that the
  native adapter has committed offset zero on the empty partition. Test native Kafka and AMQP and both Cloud
  Stream binders on real brokers without a Kafka reset override. Also exercise early sends with the Cloud Stream
  test binder and in memory.
  Covered by `CloudStreamTransportContractTest.ac_evt_43_*` and `InMemoryEventTransportTest.ac_evt_43_*`.
- AC-EVT-44 (M20.2): Every main class implementing `EventTransport`, including through a sub-interface, appears
  in the delivery contract list or has a documented reason for exclusion. The build rejects unlisted transports,
  stale entries and published reactor modules that depend on `topolith-spring-boot` but are missing from the scan.
  Covered by `EventTransportContractTest.ac_evt_44_*`.

### R-EVT-05 — Outbound externalization

A host with a transport externalizes every `@TopolithEvent` of its internal modules. It does not select events
according to the listeners visible in that host: a publisher cannot see other services' listeners. Without a
transport, delivery is in-process only; a transport crossing still fails under R-EVT-04. Loopback's local publisher
uses the same outbound path. The default destination is the event type's name; the host can override it with
`topolith.events.destinations.<type>` (D-179).

An externalizing host requires Spring Modulith's persistent Event Publication Registry, with no opt-out in 0.1.0.
With a selected transport, every internal publisher counts, not only publishers of a crossing event, whatever the
transport (Cloud Stream and custom transports included): without a registry-backed externalizer over a persistent
registry, startup fails with TL0074, checked in `topolith-spring-boot` (D-203). An event of an internal module
published before the transport is resolved fails with `IllegalStateException` rather than being dropped.
The Modulith adapter supplies Topolith's `EventExternalizationConfiguration`.
A host-defined configuration fails startup with TL0075 unless it composes Topolith's configuration. The docs show
that composition rather than replacing Topolith's event selection.

The Cloud Stream adapter is an `EventTransport` over `StreamBridge`, selected like the other transports and run
by Modulith's registry-backed `EventExternalizerModuleListener` through Topolith's Modulith adapter (D-198).
The publication is recorded in the publishing transaction.
The listener invokes `StreamBridge.send` synchronously after commit. During restart, Modulith can resubmit a
publication before lifecycle startup. A send on the listener thread waits up to `sendTimeout` for Spring
Integration to allow dispatch (D-310). Topolith prepares output bindings during startup and, idempotently, on
the first send after the wait. Kafka and RabbitMQ use bounded native timeouts on Topolith's own bindings (D-198).
RabbitMQ sends wait for correlated publisher confirms and fail on negative confirms, broker failure or
confirmation timeout. Both Cloud Stream and the native AMQP adapter disable mandatory publishing and returns
gating. The broker accepts unroutable messages and may drop them (owner, 2026-12-02). Topolith creates no sender
threads. A failed send leaves a failed publication. Resubmission sends it again.
The adapter is tested against every supported
Modulith version. The supported line is the one Topolith's Spring Boot baseline (4.2) manages, today 2.2.x;
a matrix execution of AC-EVT-28 and AC-EVT-29 is added when a second Boot/Modulith line is supported
(D-197; owner, 2026-12-02). Topolith does not introduce its own outbox.

- AC-EVT-24 (M11.4): With a transport, a host externalizes every marked event of its internal modules, including an
  event with no locally visible listener, and the loopback local publisher uses the same path. Without a transport
  an all-internal host delivers in-process only.
  Covered by `EventDeliveryTest.ac_evt_24_*`, `ModulithAdapterTest.ac_evt_24_*` and
  `ModulithPersistenceTest.ac_evt_24_ac_evt_25_persistent_registry_resubmits_original_envelope_and_context`.
- AC-EVT-25 (M11.4): Externalization defaults to the event type's name and honors
  `topolith.events.destinations.<type>` when configured.
  Covered by `ModulithAdapterTest.ac_evt_25_*` and
  `ModulithPersistenceTest.ac_evt_24_ac_evt_25_persistent_registry_resubmits_original_envelope_and_context`.
- AC-EVT-26 (M11.4): An externalizing host without a persistent Modulith Event Publication Registry fails startup
  with TL0074 naming the publisher, listener when known and missing persistent registry; an in-memory registry does
  not satisfy the requirement and there is no opt-out. Under D-203 this holds for every selected transport, and a
  host with a subscription also fails with TL0074, once per subscription, without a persistent registry.
  Covered by `ModulithAdapterTest.ac_evt_26_missing_or_memory_only_registry_raises_tl0074`, including publisher and
  known listener names. `EventAdapterActivationTest.ac_evt_26_*` also covers a Kafka publisher with Modulith
  absent and a publisher without a selected transport. `EventTransportTest.ac_evt_26_*` covers a custom transport on
  `topolith-spring-boot` alone for publisher and listener-only hosts and the seam per direction;
  `CloudStreamAdapterTest.ac_evt_26_cloud_stream_without_topolith_events_raises_tl0074` a Cloud Stream host without
  `topolith-events`; `ModulithPersistenceTest.ac_evt_26_listener_only_host_requires_a_persistent_registry` a
  listener-only host failing without Modulith or with a memory-only registry and starting with the JDBC registry;
  `ModulithAdapterTest.ac_evt_26_durability_seam_reports_persistent_registry_and_externalizer` the adapter's seam.
  `InMemoryEventTransportTest.ac_evt_24_registry_backed_externalizer_present_sends_once_through_the_transport` and
  `EventTransportTest.ac_evt_24_an_event_published_before_the_transport_is_resolved_fails_instead_of_being_dropped`
  cover the in-memory hand-off and the early publication.
- AC-EVT-27 (M11.4): The adapter supplies Topolith's `EventExternalizationConfiguration`. A host configuration
  replacing it fails startup with TL0075 naming the conflicting configuration; composing Topolith's configuration
  preserves its event selection and starts. The documented composition is exercised.
  Covered by `ModulithAdapterTest.ac_evt_27_*`; the composition example in the events guide is exercised with Modulith
  auto-configuration enabled, including ordinary host events using the host transport and retrying failed delivery,
  and a composed host configuration with no active Topolith publisher. `CloudStreamBinderAotTest.ac_evt_27_*`
  compiles and runs that composed host's generated initializer and externalizes a host event through its transport.
- AC-EVT-28 (M11.5): Cloud Stream outbound uses an `EventTransport` over `StreamBridge`, selected like the other
  transports and run by Modulith's registry-backed `EventExternalizerModuleListener` through Topolith's Modulith
  adapter. The test binder proves the publication is recorded in the
  publishing transaction and the send occurs after commit on the externalizer listener thread; a rollback sends nothing.
  Output bindings are prepared before sending, Kafka and RabbitMQ sends use bounded native timeouts, and sends
  after transport closure fail immediately (D-198).
  Covered by `CloudStreamAdapterTest.ac_evt_28_*` and `CloudStreamLifecycleTest.ac_evt_28_*` on the test binder with the
  persistent JDBC registry; `CloudStreamKafkaBinderTest.ac_evt_29_*` exercises bounded broker rejection, and
  `CloudStreamBinderAotTest.ac_evt_28_*` compiles and runs generated hosts selecting each real binder, asserting
  prepared output bindings and registry-backed publication round trips.
  `CloudStreamAdapterTest.ac_evt_28_*` and `CloudStreamRabbitBinderTest.ac_evt_28_*` also cover configured defaults,
  host customizer coexistence and TL0080 output-preparation diagnostics (D-199).
- AC-EVT-29 (M11.5): A failed Cloud Stream send remains a failed registry publication; resubmitting it sends again.
  These adapter checks run against every supported Modulith version.
  Covered by `CloudStreamAdapterTest.ac_evt_29_*`, `CloudStreamConfirmationTest.ac_evt_29_*` and
  `StreamBinderPolicyTest.ac_evt_29_*` on the BOM-managed Modulith line (D-197), plus
  `CloudStreamKafkaBinderTest.ac_evt_29_*` and `CloudStreamRabbitBinderTest.ac_evt_29_*` against the real
  Kafka and RabbitMQ binders and brokers (D-198), including broker-nack resubmission, confirms-only acceptance of
  unroutable Rabbit messages, and outstanding-event republishing on restart.
- AC-EVT-41 (M20.2): Cloud Stream starts after Spring Integration's running controller even when an earlier
  lifecycle depends on the transport. An earlier send waits outside the transport monitor for at most
  `sendTimeout`. A timeout identifies the destination and cause. A send on the refresh thread fails immediately.
  Interruption fails the stage and restores the interrupt flag. Stop and destruction fail waiting sends even if
  the context starts again immediately. New sends fail immediately while stopped and succeed after restart.
  Failed refresh releases waiting senders before the listener executor waits for its tasks to finish, including
  when the executor was registered between two sends. A send queued until executor destruction fails without
  waiting for startup. Waiting sends neither initialize a lazy executor nor query a `FactoryBean` for its type.
  Standalone transports without a context skip the wait.
  Covered by `CloudStreamLifecycleTest.ac_evt_41_*`, `CloudStreamLifecycleTest.ac_evt_28_*`,
  `CloudStreamTransportContractTest.ac_evt_43_send_*` and `CloudStreamAdapterTest.ac_evt_29_restart_*`.
- AC-EVT-30 (M11.4): A `none` module adds no externalizer listener, publication or destination, including when its
  descriptors, marked types and leftover destination settings are present (INV-2).
  Covered by `ModulithAdapterTest.ac_evt_30_*`, `EventDeliveryTest.ac_evt_30_*` and `AmqpAdapterTest.ac_evt_37_*`,
  with descriptors and leftover destination settings.
- AC-EVT-31 (M11.5): A `none` module creates no Cloud Stream outbound binding, destination, publication or listener
  (INV-2).
  Covered by `CloudStreamAdapterTest.ac_evt_31_*`.

### R-EVT-06 — Inbound delivery

For each event its internal modules listen to whose publisher is not internal in the same host, a host subscribes
through the selected transport. Loopback is a crossing under R-EVT-03 even with both modules locally active; a
`none` publisher or listener contributes no subscription. The inbound adapters are:

- Kafka: a `spring-kafka` listener container, with consumer group `spring.application.name` plus the listening module.
  The container defaults to `earliest` when the host's consumer factory omits `auto.offset.reset`. On assignment
  it commits the starting position of each partition without a committed offset, regardless of reset policy (D-310).
- AMQP: a `spring-amqp` durable queue `<destination>.<group>` bound to the destination's durable fanout exchange, with
  group `application + "." + listeningModule`; one container per queue dispatches by `topolith-event-type` (D-205).
- Cloud Stream: a functional consumer binding using Kafka, RabbitMQ or the test binder. RabbitMQ uses a durable
  `<destination>.<group>` queue, with group exactly `application + "." + listeningModule`. Failed inbound transactions
  retry with backoff without exhaustion; rejected deliveries requeue, with no automatic DLQ binding or republishing.
  A valid present unsubscribed type is acknowledged and skipped; a missing type header fails delivery (D-198).

The inbound deserializes the envelope, restores D-90's call context and republishes the event in a local REQUIRES_NEW
transaction (D-190).
The registry records the publication under each listener's id, enabling transactional event listeners.
`@ApplicationModuleListener` runs after commit, asynchronously and in its own transaction. The broker acknowledges
the message only after the inbound transaction commits. The registry then owns redelivery to each listener,
providing at-least-once delivery, so a host with a subscription requires a persistent registry under any transport;
without one startup fails with TL0074 for each subscription (D-203). A subscribed event without an inbound fails startup with TL0077 naming the
publisher, listener and missing inbound (D-180, D-182).
The subscription set and deserialization lookup come only from resolved internal/loopback modules' `listens`.
TL0077 is validated with TL0072/TL0073/TL0076 before subscribing, using `supportsInbound()`; an unsupported
`subscribe` also raises TL0077, once for each subscription of the host (D-202). With subscriptions, blank
`spring.application.name` fails with TL0079 naming the
listening module and property; without subscriptions no name is required (D-190, D-193).

Kafka and AMQP inbound are tested with Testcontainers; Cloud Stream uses its test binder and real Kafka and RabbitMQ
binders (D-183, D-198). The publisher's
externalized-event and transport report and the listener-side warning are specified in R-VAL-04 (E-7, D-181).

- AC-EVT-32 (M11.3): The inbound deserializes the envelope, restores D-90 context and republishes in a local
  transaction; the registry records each listener's id and after-commit asynchronous delivery occurs, with
  `@ApplicationModuleListener` in its own transaction. Failed listener delivery is retried by the registry.
- AC-EVT-33 (M11.3): An event subscribed through the selected transport without an inbound fails startup with
  TL0077 naming the publisher, listener and missing inbound.
- AC-EVT-34 (M11.4): Kafka inbound uses a listener container with consumer group `spring.application.name` plus
  the listening module; AMQP inbound uses a queue per destination, host and module, `<destination>.<group>`, bound to the destination's
  fanout exchange (D-205). Separate hosts and modules receive their own deliveries. Both adapters pass Testcontainers integration tests.
  Covered by `AmqpAdapterTest.ac_evt_34_*` and `KafkaTransportTest.ac_evt_34_35_*`. `KafkaAdapterTest.ac_evt_34_*`
  supplies broker integration coverage, including two event types sharing one single-partition topic and group;
  the AMQP checks cover a shared destination (one queue, one container) and separate destinations (one queue each). Both broker tests
  also cover modules with disjoint subscriptions sharing a destination, skipping unrelated event types. With two
  types on one group (D-202), a backlog of both waiting across a restart is delivered, closing while both are
  published loses no record, a second batch overlapping an open group is rejected, and a failed start releases the
  groups it registered; the Kafka test also shows a failed container start stops the container already started.
- AC-EVT-39 (M11 gate; D-200, D-205, D-206): The native and Cloud Stream adapters of one broker family deliver to each
  other in both directions, each asserting the event type, publisher module and D-90 context. AMQP: both adapters
  declare the same durable fanout exchange, so either may declare it first; a native listener and a Cloud Stream
  listener of one subscription consume one shared `<destination>.<group>` queue and each event is delivered once.
  Kafka: both use the same topic, UTF-8 JSON payload, `topolith-*` header bytes and consumer group id. An exchange of
  another type under the destination's name fails the native adapter's `subscribe` with TL0077 naming the
  destination, group and broker cause, and its send with a failure naming the destination. Cloud Stream bindings are
  verified after binding (D-206): a RabbitMQ listener host against a topic exchange, with auto-startup on or off, or
  with its broker down, and a Kafka listener host with an unreachable broker under the default background
  `binding-retry-interval` fail startup with TL0077 naming destination, group and cause; a RabbitMQ publisher host
  against a topic exchange or with refused credentials fails with TL0080 naming the destination. A publisher host
  whose broker is unreachable starts: its sends fail and the publication stays incomplete; on RabbitMQ, once the broker
  is reachable a resubmission is delivered through the durable fanout, and the deferred exchange check fails each send
  against a topic exchange with TL0080. Covered by `CloudStreamCrossAdapterTest.ac_evt_39_*`,
  `CloudStreamRabbitBinderTest.ac_evt_39_*`, `AmqpAdapterTest.ac_evt_39_*`, `StreamBinderPolicyTest.ac_evt_39_*` and
  `StreamBinderPolicyTest.ac_evt_36_rabbit_durable_group_*`.
- AC-EVT-40 (M20.1): A host whose `RabbitTemplate` comes from Boot's RabbitMQ auto-configuration has the AMQP
  transport. Covered by `EventAdapterActivationTest.ac_evt_40_boot_rabbit_template_activates_the_amqp_transport`.
- AC-EVT-42 (M20.2): A new Kafka group reads the retained backlog by default. The native adapter honors an
  explicit `latest` and commits the starting position even before the first delivery, so a restart resumes there.
  A new named Cloud Stream Kafka group also reads the backlog by default.
  Covered by `KafkaAdapterTest.ac_evt_42_*` and `CloudStreamTransportContractTest.ac_evt_43_empty_listener_*`.
- AC-EVT-35 (M11.4): Kafka and AMQP acknowledge only after the inbound transaction commits; a failed inbound
  transaction is not acknowledged, and redelivery reaches the real inbound path. Once committed, per-listener
  retry belongs to the registry and does not rerun a successful listener merely because another failed.
  Covered by `AmqpAdapterTest.ac_evt_35_*` (real inbound rollback, broker redelivery and independent registry retry)
  and `KafkaTransportTest.ac_evt_34_35_*` (twelve failures without offset advance). `KafkaAdapterTest.ac_evt_35_*`
  supplies real Kafka inbound coverage, including offset checks across more than the default retry budget.
  Both broker tests verify that skipping unrelated types does not acknowledge a failing subscribed event.
- AC-EVT-36 (M11.5): A Cloud Stream functional consumer subscribes for the listened event through the selected
  transport; its test binder exercises deserialization, restored context, local-transaction publication and
  acknowledgment after commit, including redelivery after a failed inbound transaction. Closing a subscription
  cancels retries promptly and fails racing deliveries without acknowledgment. Missing required envelope metadata
  fails delivery; only a present, valid unsubscribed type is skipped. Generated inbound and outbound bindings
  honor the destination's configured binder. Closing the batch handle rejects on every shared binding before
  unbinding it; deliveries racing the closure fail, and the same group may then subscribe again. A second batch
  overlapping an open group is rejected, and a failed binding unbinds every group of its batch. TL0077 names the
  failed activation's destination and consumer group (D-198, D-202).
  Covered by `CloudStreamAdapterTest.ac_evt_36_*` with the test binder and persistent JDBC registry,
  `CloudStreamLifecycleTest.ac_evt_36_*`, `StreamBinderPolicyTest.ac_evt_36_*`,
  `StreamErrorPolicyTest.ac_evt_36_*`, `EventDeliveryTest.ac_evt_36_*` and
  `CloudStreamKafkaBinderTest.ac_evt_36_*` and `CloudStreamRabbitBinderTest.ac_evt_36_*` against the real
  Kafka and RabbitMQ binders and brokers (D-198).
- AC-EVT-37 (M11.4): An internal listener subscribes only for a transport crossing. A `none` publisher or listener
  contributes no Kafka container or consumer group, AMQP queue or binding, destination, subscription or listener
  (INV-2).
  Covered by `AmqpAdapterTest.ac_evt_37_*` and `EventTransportTest` mode-selection checks.
  `KafkaAdapterTest.ac_evt_37_*` supplies broker group/destination absence checks.
- AC-EVT-38 (M11.5): A `none` publisher or listener contributes no Cloud Stream functional consumer, binding,
  subscription or destination (INV-2).
  Covered by `CloudStreamAdapterTest.ac_evt_38_*`.
