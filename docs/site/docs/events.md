# Events

Declare cross-module events in the publisher's API with `@TopolithEvent`. Module descriptors record `publishes` and
`listens`, and startup validates listener dependencies, placement and transport selection. Cross-module listeners
must run asynchronously after commit (`@Async` with `@TransactionalEventListener`, or `@ApplicationModuleListener`).

`@TopolithEvent` marks only a record or a final, concrete top-level or static nested class, because events are routed
by exact class. An interface, enum, abstract, non-final or inner class fails with `TL0068`, at compile time, in
`topolith:verify` and at startup.

## Sample: payment to user

Payment publishes `PaymentCharged` inside the successful charge transaction. User records the payment id in its own
receipt table and exposes `paid` through `GET /user/orders/{id}`. A rolled-back charge produces no receipt; duplicate
receipts are safe because payment id is the table's key. The receipt is independent of order creation, so an event
that arrives before the order is saved is still reflected when the order is read.

<!-- snippet: samples/payment/payment-api/src/main/java/io/github/rey5137/topolith/samples/payment/api/PaymentCharged.java#payment-charged -->
```java
/** A successful charge, identified by payment id so consumers can tolerate duplicate delivery. */
@TopolithEvent
public record PaymentCharged(String id, String reference, BigDecimal amount, String tenant) {
}
```

<!-- snippet: samples/user/user-module/src/main/java/io/github/rey5137/topolith/samples/user/PaymentReceipts.java#payment-receipt-listener -->
```java
@Async
@TransactionalEventListener
public void charged(PaymentCharged event) {
    try {
        jdbc.update("insert into user_payment_receipt (payment_id) values (?)", event.id());
    } catch (DuplicateKeyException ignored) {
        // Redelivery of an already recorded payment is harmless.
    }
}
```

The shared `ac_evt_17_payment_event_marks_user_order_paid` test places an order and polls until it is paid. It runs
in the monolith, loopback, Kafka hybrid (fixed URL and Consul), and the monolith's native job. The `none` host has no
user listener or receipt table. HTTP mock contexts emit no payment events; see [testing](testing.md).

## Placement and transports

When payment and user are both internal, the monolith delivers the Spring event in process without a transport.
A loopback side crosses a transport even in one JVM; the monolith loopback tests select `InMemoryEventTransport`.
That transport is test-only and cannot serve an external crossing.

In the hybrid sample payment runs in `payment-service` and user stays internal. Payment externalizes through Kafka;
the hybrid host subscribes using `spring.application.name` and the listening module id as its consumer group.
The tests start Kafka and payment-service on one Testcontainers network. Payment uses the network listener, while
the host uses Kafka's mapped port. Both processes configure `spring.kafka.bootstrap-servers` (or
`KAFKA_BOOTSTRAP_SERVERS`, default `localhost:9092` for a local run).

An internal publisher externalizes when a transport is selected, even if no listener is visible in its host.
A module in `none` contributes no listener, subscription or destination. Delivery can repeat: consumers should
handle duplicate events using an event or business id. Topolith ships no broker.

## Optional broker adapters

Add `topolith-events` with Spring Kafka or Spring AMQP and the corresponding Spring Boot broker auto-configuration.
The externalizing payment-service uses Spring Modulith's JDBC Event Publication Registry
(`spring-modulith-starter-jdbc`), with schema initialization enabled. Its sample datasource is H2 in memory; use a
persistent datasource in a deployment that must recover outstanding publications after a process restart.
Every host with a selected transport needs durable delivery, whatever the transport, including Cloud Stream and a
custom `EventTransport`. A host with an internal publisher needs `topolith-events` and a persistent registry,
so a failed send is resubmitted. A host with a subscription, including a listener-only host such as user-service,
needs the persistent registry too: the inbound republication is recorded, so a failed after-commit listener runs
again after the broker has acknowledged the message. Otherwise startup fails with TL0074. Configure async execution
in that host.

A custom `EventTransport` receives every inbound subscription of the host in one `subscribe` call at startup. It
must start consuming only inside that call and return one handle whose close stops consuming before it releases the
callbacks. Then several event types can share one destination or consumer group without losing a waiting backlog.

The Kafka and AMQP adapters interoperate with Cloud Stream's Kafka and RabbitMQ binders, so replicas of one
host may run either during a rolling switch. On RabbitMQ every destination is a durable fanout exchange and a
subscription is the durable queue `<destination>.<application>.<module>`, which both adapters declare identically.
Kafka uses the topic and the consumer group `<application>.<module>` in both. An exchange of another type under a
destination's name fails the native adapter's startup with TL0077 and a broker 406. With Cloud Stream, Topolith checks
each binding after the binder creates it, rather than relying on the binder's logs or its background retry: a
listener whose binding fails, or whose exchange or queue is not what Topolith declares, fails startup with TL0077, and
a publisher whose broker rejects its exchange or credentials fails with TL0080. An exchange that an earlier Cloud
Stream run declared as a topic exchange (the binder default) must be deleted before the host starts. A publisher whose
broker is unreachable at startup logs a warning and starts: its sends fail and the publications are resubmitted once
the broker is back, and on RabbitMQ the exchange check runs before the first send that reaches the broker. A listener
binding with `auto-startup=false` skips only the "is it running" check.

A new Kafka group reads the retained backlog by default, including events published while the listener was
offline. With the native Kafka adapter, set `spring.kafka.consumer.auto-offset-reset=latest` to skip records
already present at the first assignment. The adapter commits the starting position even if the listener stops
before receiving a record. On restart the group resumes at its committed offset, so it can read events that
arrived during downtime.

When Modulith republishes outstanding events on restart, Cloud Stream waits up to 30 seconds for Spring Integration
to start before dispatching. A timeout leaves the publication failed and available for resubmission.

When several transports exist, explicitly select one with `topolith.events.transport`. A host-defined Modulith
`EventExternalizationConfiguration` must compose Topolith's configuration through
`TopolithEventExternalization.compose(hostConfiguration)`; replacing it fails with TL0075.
The optional `topolith-spring-cloud` integration also provides a Cloud Stream transport, including inbound delivery.

The module's `/<id>/.topolith/handshake` reports externalized events, destinations and broker families. A listener
checks its publisher's handshake and warns with TL0078 on incompatible placement. See [diagnostics](diagnostics.md)
and [running the samples](guide/getting-started.md#5-running-monolith-vs-hybrid).
