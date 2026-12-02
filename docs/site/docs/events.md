# Events

## Optional broker adapter (M11 development)

The development branch provides `topolith-events`. Its optional integrations activate only when their libraries
are present. Add Spring Kafka or Spring Rabbit and a persistent Spring Modulith Event Publication Registry
(for example, the JDBC starter). With multiple transports, select the bean name using
`topolith.events.transport=topolithKafkaEventTransport` or `topolithAmqpEventTransport`.
Every internal or loopback publisher externalizes its marked events, even without a local listener. Override a
destination using `topolith.events.destinations.<binary-event-type-name>`; the default is that binary type name.

The adapter supplies event selection and routing. If the host supplies an `EventExternalizationConfiguration`,
compose it with the Topolith hook; replacing it fails with TL0075. This example preserves Topolith's selection:

```java
@Configuration(proxyBeanMethods = false)
class ComposingHost {
    @Bean
    EventExternalizationConfiguration hostConfiguration(TopolithEventExternalization topolith) {
        return topolith.compose(EventExternalizationConfiguration.disabled());
    }
}
```

The types are `org.springframework.modulith.events.EventExternalizationConfiguration` and
`io.github.rey5137.topolith.events.TopolithEventExternalization`. The hook also accepts an existing host
configuration in place of `disabled()`. Missing persistent storage fails with TL0074.

Composed ordinary host events use the host's `EventExternalizationTransport` bean.
A host with an internal publisher and a selected transport requires the persistent registry even when Modulith
is absent; startup fails with TL0074.

Kafka uses a consumer group named `<spring.application.name>.<module>` and retries failed inbound transactions
without exhaustion. Event types mapped to the same destination and group share one listener container. A
permanently failing message blocks its partition until repaired. AMQP uses a durable queue
with the same name, bound to each destination's durable fanout exchange. Both acknowledge after the inbound
transaction commits; retries of individual after-commit listeners belong to Modulith's registry (D-196).
Modules in `none` mode contribute no subscriptions, queues, groups or externalizer publications.

Mode-aware events are **not part of 0.1**. This page describes the intended design so you can plan for it.

!!! warning "Roadmap"
    Only the "What works today" section describes 0.1 behaviour. See the [roadmap](roadmap.md).

## What works today

Topolith does not change how Spring application events behave. Between two internal modules in the same host, a
normal Spring application event is delivered in-process as usual. Topolith does not inspect event types, and it does
not check that an event would be lost when a listener's module becomes `external` or `none`. If you publish events
across modules, check this yourself before you change a mode.

## Planned design

- Modules publish events declared in their `*-api`.
- When publisher and listener are both internal, delivery is the normal Spring application event.
- When either one is external, delivery goes through an externalization SPI, with adapters for Spring Modulith event
  externalization (using the transactional outbox), Spring Cloud Stream, or your own.
- When an event would cross a process boundary and no adapter is available, startup fails and names the publisher, the
  listener and the missing adapter.
- Topolith ships no broker.
