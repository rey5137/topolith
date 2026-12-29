package io.github.rey5137.topolith.spring.cloud;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderConfirmed;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EnvelopeHeaders;
import io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.function.context.FunctionRegistry;
import org.springframework.cloud.stream.binder.test.InputDestination;
import org.springframework.cloud.stream.binder.test.OutputDestination;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static io.github.rey5137.topolith.spring.boot.CloudStreamHost.TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("cloud-stream")
class CloudStreamAdapterTest {
    @Test void ac_evt_28_publication_is_transactional_and_send_runs_after_commit_on_listener_thread() throws Exception {
        CloudStreamHost.runner("internal", "none").run(context -> {
            assertThat(context).hasNotFailed();
            var output = context.getBean(OutputDestination.class);
            var sends = context.getBean(CloudStreamHost.Outbound.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var publisher = Thread.currentThread().getName();
            transaction.executeWithoutResult(status -> {
                context.publishEvent(new OrderPlaced("committed"));
                assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                        "SELECT COUNT(*) FROM EVENT_PUBLICATION", Integer.class)).isEqualTo(1);
                assertThat(sends.messages).isEmpty();
            });
            var message = output.receive(5000, TYPE);
            assertThat(message).isNotNull();
            assertThat(new String((byte[]) message.getPayload(), StandardCharsets.UTF_8))
                    .isEqualTo("{\"id\":\"committed\"}");
            assertThat(message.getHeaders()).containsEntry("topolith-event-type", TYPE)
                    .containsEntry("topolith-publisher-module", "payment");
            assertThat(context).hasSingleBean(EventExternalizerModuleListener.class);
            assertThat(sends.threads).isNotEmpty().allMatch(name -> name.startsWith("stream-listener-"))
                    .doesNotContain(publisher);
            assertThat(sends.transactions).containsOnly(false);
            await(() -> context.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
            int beforeRollback = context.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT COUNT(*) FROM EVENT_PUBLICATION", Integer.class);
            transaction.executeWithoutResult(status -> {
                context.publishEvent(new OrderPlaced("rolled-back"));
                assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                        "SELECT COUNT(*) FROM EVENT_PUBLICATION", Integer.class)).isEqualTo(beforeRollback + 1);
                status.setRollbackOnly();
            });
            assertThat(output.receive(100, TYPE)).isNull();
            assertThat(context.getBean(EventPublicationRepository.class).findIncompletePublications()).isEmpty();
            assertThat(sends.messages).hasSize(1);
        });
    }

    @Test void ac_evt_29_failed_send_is_persisted_and_resubmission_preserves_payload_context_and_override()
            throws Exception {
        CloudStreamHost.runner("internal", "none", "topolith.events.destinations." + TYPE + "=orders")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var sends = context.getBean(CloudStreamHost.Outbound.class);
                    sends.failures.set(1);
                    var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                    MDC.put("trace", "original");
                    try { transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("retry"))); }
                    finally { MDC.remove("trace"); }
                    var repository = context.getBean(EventPublicationRepository.class);
                    await(() -> !repository.findFailedPublications(
                            EventPublicationRepository.FailedCriteria.ALL).isEmpty());
                    assertThat(context.getBean(OutputDestination.class).receive(100, "orders")).isNull();
                    assertThat(repository.findIncompletePublications()).hasSize(1);
                    var persisted = (EventTransport.Envelope) repository.findIncompletePublications().getFirst()
                            .getEvent();
                    assertThat(persisted.payload()).isEqualTo("{\"id\":\"retry\"}");
                    assertThat(persisted.headers()).containsKey("Topolith-Mdc-trace");
                    context.getBean(IncompleteEventPublications.class).resubmitIncompletePublications(ignored -> true);
                    var delivered = context.getBean(OutputDestination.class).receive(5000, "orders");
                    assertThat(delivered).isNotNull();
                    assertThat(new String((byte[]) delivered.getPayload(), StandardCharsets.UTF_8))
                            .isEqualTo(persisted.payload());
                    assertThat(delivered.getHeaders()).containsAllEntriesOf(EnvelopeHeaders.encode(persisted));
                    await(() -> repository.findIncompletePublications().isEmpty());
                    assertThat(sends.messages).hasSize(2);
                });
    }

    @Test void ac_evt_29_restart_republishes_outstanding_events_before_lifecycle_start() throws Exception {
        String url = "jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        var database = org.h2.jdbcx.JdbcConnectionPool.create(url, "sa", "");
        try {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                    new org.springframework.core.io.ClassPathResource(
                            "org/springframework/modulith/events/jdbc/schemas/v2/schema-h2.sql")).execute(database);
            var runner = CloudStreamHost.runner("internal", "none",
                    "topolith.events.destinations." + TYPE + "=restart-orders",
                    "spring.modulith.events.republish-outstanding-events-on-restart=true")
                    .withInitializer(context -> ((org.springframework.context.support.GenericApplicationContext)
                            context)
                            .addBeanFactoryPostProcessor(beans -> ((org.springframework.beans.factory.support
                                    .AbstractBeanDefinition) beans.getBeanDefinition("dataSource"))
                                    .setInstanceSupplier(() -> org.h2.jdbcx.JdbcConnectionPool.create(url, "sa", ""))));
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                context.getBean(CloudStreamHost.Outbound.class).failures.set(1);
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                        .executeWithoutResult(status -> context.publishEvent(new OrderPlaced("restart")));
                await(() -> !context.getBean(EventPublicationRepository.class)
                        .findFailedPublications(EventPublicationRepository.FailedCriteria.ALL).isEmpty());
            });
            var send = new StartupSend();
            var restart = runner.withInitializer(context -> context.addBeanFactoryPostProcessor(beans -> {
                beans.addBeanPostProcessor(new BeanPostProcessor() {
                    @Override public Object postProcessAfterInitialization(Object bean, String name) {
                        if (!(bean instanceof TopolithStreamAutoConfiguration.StreamTransport transport)) {
                            return bean;
                        }
                        var observed = spy(transport);
                        doAnswer(call -> {
                            send.entering();
                            var result = (CompletionStage<?>) call.callRealMethod();
                            send.observe(result);
                            return result;
                        }).when(observed).send(eq("restart-orders"), any());
                        return observed;
                    }
                });
                ((BeanDefinitionRegistry) beans).registerBeanDefinition("holdRefresh",
                        new RootBeanDefinition(SmartInitializingSingleton.class, () -> send::holdRefresh));
            }));
            restart.run(context -> {
                assertThat(context).hasNotFailed();
                var delivered = context.getBean(OutputDestination.class).receive(5000, "restart-orders");
                assertThat(delivered).isNotNull();
                assertThat(new String((byte[]) delivered.getPayload(), StandardCharsets.UTF_8))
                        .isEqualTo("{\"id\":\"restart\"}");
                await(() -> context.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
                assertThat(context.getBean(CloudStreamHost.Outbound.class).messages).hasSize(1);
                assertThat(context.getBean(OutputDestination.class).receive(100, "restart-orders")).isNull();
            });
        } finally {
            new JdbcTemplate(database).execute("SHUTDOWN");
            database.dispose();
        }
    }

    @Test void ac_evt_31_none_publisher_leaves_no_outbound_resources() throws Exception {
        assertNoEventResources("none", "none");
    }

    @Test void ac_evt_38_none_publisher_or_listener_leaves_no_functional_consumer_or_binding() throws Exception {
        assertNoEventResources("none", "internal");
        assertNoEventResources("external", "none");
    }

    private static void assertNoEventResources(String publisher, String listener) throws Exception {
        CloudStreamHost.runner(publisher, listener, "topolith.events.destinations." + TYPE + "=unused")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(
                            org.springframework.cloud.stream.config.ProducerMessageHandlerCustomizer.class);
                    context.publishEvent(new OrderPlaced("absent"));
                    var bindings = context.getBean(BindingService.class);
                    assertThat(bindings.getConsumerBindingNames()).isEmpty();
                    assertThat(bindings.getProducerBindingNames()).isEmpty();
                    assertThat(context.getBean(BindingServiceProperties.class).getBindings()).isEmpty();
                    assertThat(context.getBean(FunctionRegistry.class).getNames(Consumer.class))
                            .noneMatch(name -> name.startsWith("topolithEvents_"));
                    assertThat(context).doesNotHaveBean(EventExternalizerModuleListener.class);
                    assertThat(context.getBean(EventPublicationRepository.class).findIncompletePublications())
                            .isEmpty();
                    assertThat(context.getBean(CloudStreamHost.Outbound.class).messages).isEmpty();
                });
    }

    @Test void ac_evt_36_functional_consumer_restores_context_records_locally_and_returns_after_commit()
            throws Exception {
        CloudStreamHost.runner("external", "internal", "topolith.events.destinations." + TYPE + "=orders")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var bindings = context.getBean(BindingService.class);
                    assertThat(bindings.getConsumerBindingNames()).hasSize(1);
                    var name = bindings.getConsumerBindingNames()[0];
                    var properties = context.getBean(BindingServiceProperties.class);
                    assertThat(properties.getBindingDestination(name)).isEqualTo("orders");
                    assertThat(properties.getGroup(name)).isEqualTo("host.user");
                    assertThat(context.getBean(FunctionRegistry.class).getNames(Consumer.class))
                            .contains(name.substring(0, name.length() - "-in-0".length()));
                    var gate = context.getBean(CloudStreamHost.Gate.class);
                    gate.entered = new CountDownLatch(1);
                    gate.release = new CountDownLatch(1);
                    var input = context.getBean(InputDestination.class);
                    var delivery = CompletableFuture.runAsync(() -> input.send(message(TYPE, "received"), "orders"));
                    try {
                        assertThat(gate.entered.await(5, TimeUnit.SECONDS)).isTrue();
                        assertThat(delivery).isNotDone();
                        assertThat(gate.commits).hasValue(0);
                    } finally { gate.release.countDown(); }
                    delivery.get(5, TimeUnit.SECONDS);
                    assertThat(gate.commits).hasValue(1);
                    assertThat(gate.publications).containsExactly(1);
                    assertThat(gate.traces).containsExactly("captured");
                    var listener = context.getBean(CloudStreamHost.Listener.class);
                    await(() -> listener.received().size() == 1);
                    assertThat(listener.received()).containsExactly("received");
                    await(() -> listener.traces().size() == 1);
                    assertThat(listener.traces()).containsExactly("captured");
                    assertThat(MDC.get("trace")).isNull();
                    CloudStreamHost.stop(context);
                    CloudStreamHost.stop(context);
                    assertThat(bindings.getConsumerBindingNames()).isEmpty();
                    assertThat(properties.getBindings()).isEmpty();
                    CloudStreamHost.start(context);
                    input.send(message(TYPE, "restarted"), "orders");
                    await(() -> listener.received().size() == 2);
                    assertThat(listener.received()).containsExactly("received", "restarted");
                });
    }

    @Test void ac_evt_36_retry_exhaustion_never_acknowledges_or_advances_past_failed_transaction() throws Exception {
        CloudStreamHost.runner("external", "internal").run(context -> {
            assertThat(context).hasNotFailed();
            var gate = context.getBean(CloudStreamHost.Gate.class);
            var listener = context.getBean(CloudStreamHost.Listener.class);
            var input = context.getBean(InputDestination.class);
            gate.failures.set(1000000);
            var delivery = CompletableFuture.runAsync(() -> {
                input.send(message(TYPE, "retry"), TYPE);
                input.send(message(TYPE, "following"), TYPE);
            });
            try {
                await(() -> gate.attempts.get() >= 5);
                assertThat(delivery).isNotDone();
                assertThat(gate.commits).hasValue(0);
                assertThat(listener.received()).isEmpty();
                assertThat(context.getBean(EventPublicationRepository.class).findIncompletePublications()).isEmpty();
            } finally { gate.failures.set(0); }
            delivery.get(5, TimeUnit.SECONDS);
            await(() -> listener.received().size() == 2);
            assertThat(gate.attempts.get()).isGreaterThan(5);
            assertThat(gate.commits).hasValue(2);
            assertThat(listener.received()).containsExactlyInAnyOrder("retry", "following");
        });
    }

    @Test void ac_evt_36_shared_destination_dispatches_types_and_groups_and_closes_idempotently() throws Exception {
        CloudStreamHost.runner("none", "none").run(context -> {
            assertThat(context).hasNotFailed();
            var transport = context.getBean(EventTransport.class);
            var first = new java.util.ArrayList<EventTransport.Envelope>();
            var second = new java.util.ArrayList<EventTransport.Envelope>();
            var other = new java.util.ArrayList<EventTransport.Envelope>();
            var one = new EventTransport.Subscription(TYPE, "shared", "user", "host");
            var two = new EventTransport.Subscription("payment.api.Other", "shared", "user", "host");
            var three = new EventTransport.Subscription(TYPE, "shared", "payment", "host");
            var batch = new java.util.LinkedHashMap<EventTransport.Subscription,
                    java.util.function.Consumer<EventTransport.Envelope>>();
            batch.put(one, first::add);
            batch.put(two, second::add);
            batch.put(three, other::add);
            var all = transport.subscribe(batch);
            try {
                assertThat(context.getBean(BindingService.class).getConsumerBindingNames()).hasSize(2);
                assertThatThrownBy(() -> transport.subscribe(Map.of(new EventTransport.Subscription(
                        "payment.api.Third", "shared", "user", "host"), first::add)))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate event subscription");
                var input = context.getBean(InputDestination.class);
                input.send(message(TYPE, "one"), "shared");
                input.send(message(two.eventType(), "two"), "shared");
                input.send(message("payment.api.Unsubscribed", "skip"), "shared");
                assertThat(first).hasSize(1);
                assertThat(first.getFirst().payload()).isEqualTo("{\"id\":\"one\"}");
                assertThat(first.getFirst().headers())
                        .containsExactlyEntriesOf(Map.of("Topolith-Mdc-trace", "captured"));
                assertThat(second).hasSize(1);
                assertThat(other).hasSize(1);
                var nativeHeaders = new java.util.LinkedHashMap<String, Object>();
                EnvelopeHeaders.encode(first.getFirst()).forEach((key, value) ->
                        nativeHeaders.put(key, value.getBytes(StandardCharsets.UTF_8)));
                input.send(MessageBuilder.withPayload(first.getFirst().payload().getBytes(StandardCharsets.UTF_8))
                        .copyHeaders(nativeHeaders).build(), "shared");
                assertThat(first).hasSize(2);
                assertThat(first.get(1)).isEqualTo(first.getFirst());
                assertThat(other).hasSize(2);
            } finally { all.close(); all.close(); }
            assertThat(context.getBean(BindingService.class).getConsumerBindingNames()).isEmpty();
            assertThat(context.getBean(BindingServiceProperties.class).getBindings()).isEmpty();
        });
    }

    /** D-203: the Cloud Stream transport is selected, but nothing externalizes or records events durably. */
    @Test void ac_evt_26_cloud_stream_without_topolith_events_raises_tl0074() throws Exception {
        CloudStreamHost.withoutEventsAdapter("internal", "none").run(context -> assertThat(context.getStartupFailure())
                .hasStackTraceContaining("TL0074: Internal publishers [payment]")
                .hasStackTraceContaining("registry-backed event externalizer over a persistent Event Publication"));
        CloudStreamHost.withoutEventsAdapter("external", "internal").run(context -> assertThat(
                context.getStartupFailure()).hasStackTraceContaining("TL0074: Event '" + TYPE
                        + "' from publisher 'payment' to listener 'user': inbound delivery requires a persistent"));
        CloudStreamHost.runner("external", "internal").run(context -> assertThat(context).hasNotFailed());
    }

    @Test void ac_evt_31_stream_absence_does_not_load_adapter() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(TopolithStreamAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader(StreamBridge.class)).run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(EventTransport.class);
                });
    }

    @Test void ac_evt_28_transport_preserves_json_and_fails_rejection_and_exception() throws Exception {
        var bridge = mock(StreamBridge.class);
        var bindings = StreamBinderPolicyTest.testBindings();
        var properties = new BindingServiceProperties();
        var functions = mock(FunctionRegistry.class);
        var transport = new TopolithStreamAutoConfiguration.StreamTransport(bridge, bindings, properties, functions,
                Duration.ofMillis(100));
        var envelope = new EventTransport.Envelope(TYPE, "payment", " { \"id\" : 7 } ",
                Map.of("trace/ü", "captured", "topolith-event-type", "context"));
        var orders = TopolithStreamAutoConfiguration.StreamTransport.outputBinding("orders");
        try {
            transport.prepareOutputs(java.util.List.of("orders"));
            when(bridge.send(eq(orders), any())).thenAnswer(call -> {
                Message<?> message = call.getArgument(1);
                assertThat(message.getPayload()).isEqualTo(envelope.payload());
                assertThat(message.getHeaders()).containsAllEntriesOf(EnvelopeHeaders.encode(envelope));
                return true;
            });
            transport.send("orders", envelope).toCompletableFuture().get(1, TimeUnit.SECONDS);
            when(bridge.send(eq(orders), any())).thenReturn(false);
            assertThatThrownBy(() -> transport.send("orders", envelope).toCompletableFuture().join())
                    .hasCauseInstanceOf(IllegalStateException.class).hasMessageContaining("rejected");
            when(bridge.send(eq(orders), any())).thenThrow(new IllegalStateException("binder unavailable"));
            assertThatThrownBy(() -> transport.send("orders", envelope).toCompletableFuture().join())
                    .hasCauseInstanceOf(IllegalStateException.class).hasMessageContaining("binder unavailable");
        } finally { transport.destroy(); transport.destroy(); }
        verify(bindings, times(1)).unbindProducers(null, orders);
    }

    @Test void ac_evt_28_transport_ambiguity_requires_explicit_selection() throws Exception {
        var runner = CloudStreamHost.runner("internal", "none")
                .withBean("otherTransport", EventTransport.class, () -> mock(EventTransport.class));
        runner.run(context -> assertThat(context.getStartupFailure()).hasStackTraceContaining("TL0073"));
        runner.withPropertyValues("topolith.events.transport=topolithStreamEventTransport").run(context -> {
            assertThat(context).hasNotFailed();
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .executeWithoutResult(status -> context.publishEvent(new OrderPlaced("selected")));
            assertThat(context.getBean(OutputDestination.class).receive(5000, TYPE)).isNotNull();
        });
    }

    @Test void ac_evt_36_failed_subscription_removes_partial_binding_and_can_be_retried() throws Exception {
        CloudStreamHost.runner("none", "none").run(context -> {
            assertThat(context).hasNotFailed();
            var bindings = StreamBinderPolicyTest.testBindings();
            var properties = new BindingServiceProperties();
            var functions = context.getBean(FunctionRegistry.class);
            var transport = new TopolithStreamAutoConfiguration.StreamTransport(context.getBean(StreamBridge.class),
                    bindings, properties, functions);
            var subscription = new EventTransport.Subscription(TYPE, "orders", "user", "host");
            var batch = new java.util.LinkedHashMap<EventTransport.Subscription,
                    java.util.function.Consumer<EventTransport.Envelope>>();
            batch.put(subscription, ignored -> { });
            batch.put(new EventTransport.Subscription(TYPE, "orders", "payment", "host"), ignored -> { });
            doReturn(java.util.List.of()).doThrow(new IllegalStateException("binding rejected"))
                    .when(bindings).bindConsumer(any(), any());
            try {
                assertThatThrownBy(() -> transport.subscribe(batch))
                        .isInstanceOf(io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle
                                .ActivationFailure.class)
                        .hasMessageContaining("destination=orders, group=host.payment")
                        .hasMessageContaining("binding rejected")
                        .hasRootCauseInstanceOf(IllegalStateException.class);
                verify(bindings, times(2)).bindConsumer(any(), any());
                verify(bindings, times(2)).unbindConsumers(any());
                assertThat(properties.getBindings()).isEmpty();
                doReturn(java.util.List.of()).when(bindings).bindConsumer(any(), any());
                var handle = transport.subscribe(Map.of(subscription, ignored -> { }));
                assertThat(properties.getBindings()).hasSize(1);
                handle.close();
                handle.close();
                assertThat(properties.getBindings()).isEmpty();
            } finally { transport.destroy(); }
        });
    }

    @Test void ac_evt_36_shutdown_attempts_every_binding_even_if_one_unbind_fails() throws Exception {
        CloudStreamHost.runner("none", "none").run(context -> {
            assertThat(context).hasNotFailed();
            var bindings = StreamBinderPolicyTest.testBindings();
            var properties = new BindingServiceProperties();
            var transport = new TopolithStreamAutoConfiguration.StreamTransport(context.getBean(StreamBridge.class),
                    bindings, properties, context.getBean(FunctionRegistry.class));
            transport.subscribe(Map.of(new EventTransport.Subscription(TYPE, "orders", "user", "host"), ignored -> { },
                    new EventTransport.Subscription(TYPE, "orders", "payment", "host"), ignored -> { }));
            doThrow(new IllegalStateException("unbind rejected"), new IllegalStateException("unbind rejected"))
                    .when(bindings).unbindConsumers(any());
            try {
                assertThatThrownBy(transport::destroy).isInstanceOf(IllegalStateException.class)
                        .hasMessage("unbind rejected").satisfies(failure ->
                                assertThat(failure.getSuppressed()).hasSize(1));
                verify(bindings, times(2)).unbindConsumers(any());
                assertThat(properties.getBindings()).isEmpty();
            } finally { transport.destroy(); }
        });
    }

    @Test void ac_evt_36_all_shared_callbacks_exist_before_queued_delivery_starts() throws Exception {
        CloudStreamHost.runner("none", "none").run(context -> {
            var bindings = StreamBinderPolicyTest.testBindings();
            var properties = new BindingServiceProperties();
            var received = new java.util.ArrayList<String>();
            var transport = new TopolithStreamAutoConfiguration.StreamTransport(context.getBean(StreamBridge.class),
                    bindings, properties, context.getBean(FunctionRegistry.class));
            var queued = java.util.List.of(message(TYPE, "a"), message("payment.api.Other", "b"));
            when(bindings.bindConsumer(any(), any())).thenAnswer(call -> {
                org.springframework.messaging.MessageChannel channel = call.getArgument(0);
                queued.forEach(event -> channel.send(MessageBuilder
                        .withPayload(new String(event.getPayload(), StandardCharsets.UTF_8))
                        .copyHeaders(event.getHeaders()).build()));
                return java.util.List.of();
            });
            try {
                var batch = new java.util.LinkedHashMap<EventTransport.Subscription,
                        java.util.function.Consumer<EventTransport.Envelope>>();
                batch.put(new EventTransport.Subscription(TYPE, "shared", "user", "host"),
                        event -> received.add(event.payload()));
                batch.put(new EventTransport.Subscription("payment.api.Other", "shared", "user", "host"),
                        event -> received.add(event.payload()));
                transport.subscribe(batch);
                assertThat(received).containsExactly("{\"id\":\"a\"}", "{\"id\":\"b\"}");
                verify(bindings, times(1)).bindConsumer(any(), any());
            } finally { transport.destroy(); }
        });
    }

    @Test void ac_evt_28_generated_bindings_inherit_configured_consumer_and_producer_defaults() throws Exception {
        CloudStreamHost.runner("external", "internal",
                "spring.cloud.stream.default.consumer.back-off-initial-interval=7",
                "spring.cloud.stream.default.producer.partition-count=3").run(context -> {
            assertThat(context).hasNotFailed();
            ((EventSubscriptionLifecycle) context.getBean(EventTransport.class))
                    .prepareOutputs(java.util.List.of(TYPE));
            var properties = context.getBean(BindingServiceProperties.class);
            assertThat(properties.getBindings()).hasSize(2);
            assertThat(properties.getBindings().values()).anySatisfy(binding ->
                    assertThat(binding.getConsumer().getBackOffInitialInterval()).isEqualTo(7));
            assertThat(properties.getBindings().values()).anySatisfy(binding ->
                    assertThat(binding.getProducer().getPartitionCount()).isEqualTo(3));
        });
    }

    @Test void ac_evt_28_unsupported_output_binder_fails_startup_with_tl0080() throws Exception {
        var bindings = StreamBinderPolicyTest.bindings(mock(org.springframework.cloud.stream.binder.Binder.class));
        CloudStreamHost.runner("internal", "none", "spring.cloud.stream.default-binder=unsupported")
                .withInitializer(context -> ((org.springframework.context.support.GenericApplicationContext) context)
                        .registerBean("unsupportedOutput",
                                org.springframework.beans.factory.config.BeanPostProcessor.class,
                                () -> new org.springframework.beans.factory.config.BeanPostProcessor() {
                                    @Override public Object postProcessAfterInitialization(Object bean, String name) {
                                        return bean instanceof BindingService ? bindings : bean;
                                    }
                                })).run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("TL0080").hasStackTraceContaining("publisher=payment")
                        .hasStackTraceContaining("destination=" + TYPE).hasStackTraceContaining("binder=unsupported")
                        .hasStackTraceContaining("Select the Kafka, RabbitMQ or test binder"));
    }

    @Test void ac_evt_36_unsupported_binder_fails_startup_with_tl0077() throws Exception {
        var bindings = StreamBinderPolicyTest.bindings(mock(org.springframework.cloud.stream.binder.Binder.class));
        CloudStreamHost.runner("external", "internal").withInitializer(context ->
                ((org.springframework.context.support.GenericApplicationContext) context).registerBean(
                        "unsupportedBinder", org.springframework.beans.factory.config.BeanPostProcessor.class,
                        () -> new org.springframework.beans.factory.config.BeanPostProcessor() {
                            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                                return bean instanceof BindingService ? bindings : bean;
                            }
                        })).run(context -> assertThat(context).hasFailed()
                                .getFailure().hasStackTraceContaining("TL0077")
                                .hasStackTraceContaining("no verified broker acceptance/redelivery policy"));
        verify(bindings, times(0)).bindConsumer(any(), any());
    }

    @Test void ac_evt_36_activation_diagnostic_names_the_failed_destination_and_group() throws Exception {
        var bindings = StreamBinderPolicyTest.testBindings();
        CloudStreamHost.runner("external", "internal").withInitializer(context -> {
            ((org.springframework.context.support.GenericApplicationContext) context).registerBean(
                    "secondDestinationFailure", org.springframework.beans.factory.config.BeanPostProcessor.class,
                    () -> new org.springframework.beans.factory.config.BeanPostProcessor() {
                        @Override public Object postProcessAfterInitialization(Object bean, String name) {
                            if (!(bean instanceof org.springframework.cloud.stream.binding.BindingService)) {
                                return bean;
                            }
                            var properties = context.getBean(BindingServiceProperties.class);
                            var supported = mock(org.springframework.cloud.stream.binder.test.TestChannelBinder.class);
                            var unsupported = mock(org.springframework.cloud.stream.binder.Binder.class);
                            when(bindings.createBinderWrapper(isNull(), anyString(), eq(
                                    org.springframework.messaging.MessageChannel.class))).thenAnswer(call -> {
                                        String binding = call.getArgument(1);
                                        var binder = TYPE.equals(properties.getBindingDestination(binding))
                                                ? unsupported : supported;
                                        return new org.springframework.cloud.stream.binder.BinderWrapper(
                                                binder, binding, binding);
                                    });
                            return bindings;
                        }
                    });
        }).run(context -> {
            assertThat(context).hasFailed();
            var failure = context.getStartupFailure();
            while (failure.getCause() != null) { failure = failure.getCause(); }
            assertThat(failure).hasMessageContaining("TL0077").hasMessageContaining("destination=" + TYPE)
                    .hasMessageContaining("group=host.user")
                    .hasMessageNotContaining("destination=" + OrderConfirmed.class.getName());
        });
    }

    private static Message<byte[]> message(String type, String id) {
        var envelope = new EventTransport.Envelope(type, "payment", "{\"id\":\"" + id + "\"}",
                Map.of("Topolith-Mdc-trace", "captured"));
        return MessageBuilder.withPayload(envelope.payload().getBytes(StandardCharsets.UTF_8))
                .copyHeaders(EnvelopeHeaders.encode(envelope)).build();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(10); }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
