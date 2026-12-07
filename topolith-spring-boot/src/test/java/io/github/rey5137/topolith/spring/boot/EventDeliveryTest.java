package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.eventdeliveryfixture.publisher.api.Created;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.InboundEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.slf4j.MDC;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.core.ConditionalEventListener;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.modulith.events.core.TargetEventPublication;
import org.springframework.modulith.events.support.PersistentApplicationEventMulticaster;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@Tag("modulith-core")
class EventDeliveryTest {
    record Receipt(Created event, String trace, boolean transaction, String thread) { }
    record Stored(Object payload, List<PublicationTargetIdentifier> targets) { }

    static class Listener {
        final BlockingQueue<Receipt> received = new LinkedBlockingQueue<>();
        private final java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        private final BlockingQueue<Boolean> failures = new LinkedBlockingQueue<>();
        public BlockingQueue<Receipt> received() { return received; }
        public BlockingQueue<Boolean> failures() { return failures; }
        public void failNext() { fail.set(true); }
        @ApplicationModuleListener
        public void receive(Created event) {
            if (fail.getAndSet(false)) {
                failures.add(true);
                throw new IllegalStateException("retry listener");
            }
            received.add(new Receipt(event, MDC.get("trace"),
                    TransactionSynchronizationManager.isActualTransactionActive(), Thread.currentThread().getName()));
        }
    }

    static class Externalizer implements ConditionalEventListener {
        final BlockingQueue<EventTransport.Envelope> sent = new LinkedBlockingQueue<>();
        @Override public boolean supports(Object payload) { return payload instanceof EventTransport.Envelope; }
        @TransactionalEventListener
        public void externalize(Object payload) { sent.add((EventTransport.Envelope) payload); }
    }

    static class Transport implements DurableEventTransport {
        final List<Subscription> subscriptions = new ArrayList<>();
        final List<Consumer<Envelope>> callbacks = new ArrayList<>();
        int closed;
        boolean unsupported;
        int batches;
        boolean closeFails;
        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            List.copyOf(callbacks).forEach(inbound -> inbound.accept(envelope));
            return CompletableFuture.completedFuture(null);
        }
        @Override public String broker(String destination) { return "kafka"; }
        @Override public boolean supportsInbound() { return true; }
        @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> batch) {
            if (unsupported) { throw new UnsupportedOperationException(); }
            batches++;
            subscriptions.addAll(batch.keySet());
            callbacks.addAll(batch.values());
            return () -> {
                callbacks.clear();
                closed++;
                if (closeFails) { throw new IllegalStateException("close failure"); }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync(proxyTargetClass = true)
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import(EventListenerConfiguration.class)
    static class Host {
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder()
                .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE).build(); }
        @Bean EventTransportTest.Manager transactionManager() { return new EventTransportTest.Manager(); }
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            var executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setThreadNamePrefix("event-delivery-");
            return executor;
        }
        @Bean ContextPropagation contextPropagation(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
            return new ContextPropagation(List.of("trace"), 0, true,
                    beans.getBeanProvider(TenantContext.class), List.of());
        }
        @Bean First first() { return new First(); }
        @Bean Second second() { return new Second(); }
        @Bean Externalizer externalizer() { return new Externalizer(); }
    }

    private ApplicationContextRunner runner(String first, String second, Transport transport, List<Stored> stored) {
        return runner("internal", first, second, transport, stored);
    }

    private ApplicationContextRunner runner(String publisher, String first, String second,
            Transport transport, List<Stored> stored) {
        String type = Created.class.getName();
        var modules = Stream.of("publisher", "first", "second").map(id -> ModuleDescriptor.builder(id)
                .packageName(Created.class.getPackageName().replace("publisher.api", id))
                .apiPackages(List.of(Created.class.getPackageName().replace("publisher.api", id + ".api")))
                .apiVersion("1.0.0").publishes(id.equals("publisher") ? Set.of(type) : Set.of())
                .listens(id.equals("publisher") ? Set.of() : Set.of(type)).build()).toList();
        var topology = Topology.resolve(modules, List.of(),
                Map.of("publisher", publisher, "first", first, "second", second), null);
        var events = new EventTopology(topology, Map.of(type, "publisher"),
                Map.of("first", Set.of(type), "second", Set.of(type)));
        return new ApplicationContextRunner().withUserConfiguration(Host.class)
                .withPropertyValues("spring.application.name=delivery")
                .withBean(EventTransport.class, () -> transport)
                .withInitializer(context -> {
                    var generic = (GenericApplicationContext) context;
                    generic.registerBean("topolithEventTransportRuntime", EventTransportRuntime.class,
                            () -> new EventTransportRuntime(context.getBeanFactory(),
                                    context.getEnvironment(), events));
                    // Factory method ownership is used by production; these two test beans share a host factory.
                    generic.addBeanFactoryPostProcessor(beans -> {
                        beans.getBeanDefinition("first").setBeanClassName(First.class.getName());
                        beans.getBeanDefinition("second").setBeanClassName(Second.class.getName());
                    });
                    var resolution = new TopologyResolver.Resolution(topology,
                            Map.of(First.class.getName(), "first", Second.class.getName(), "second"), Map.of(),
                            List.of(), Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                            Map.of(), List.of(), Set.of(), Map.of());
                    context.getBeanFactory().registerSingleton(TopologyResolver.RESOLUTION_BEAN, resolution);
                    Publications.register(generic, stored);
                });
    }

    static class First extends Listener {
        @Override @ApplicationModuleListener public void receive(Created event) { super.receive(event); }
    }
    static class Second extends Listener {
        @Override @ApplicationModuleListener public void receive(Created event) { super.receive(event); }
    }

    // JUnit inspects test-class method signatures before filtering tags, including compiler-generated lambdas.
    static class Publications {
        static void register(GenericApplicationContext context, List<Stored> stored) {
            context.registerBean("applicationEventMulticaster", PersistentApplicationEventMulticaster.class,
                    () -> new PersistentApplicationEventMulticaster(() -> registry(stored), context::getEnvironment));
        }

        static void resubmit(ApplicationContext context, Stored publication) {
            context.getBean(PersistentApplicationEventMulticaster.class).getTransactionalEventListeners()
                    .invoke(TargetEventPublication.of(publication.payload(), publication.targets().getFirst()),
                            ignored -> { });
        }

        private static EventPublicationRegistry registry(List<Stored> stored) {
            return (EventPublicationRegistry) Proxy.newProxyInstance(EventDeliveryTest.class.getClassLoader(),
                    new Class<?>[] {EventPublicationRegistry.class}, (proxy, method, args) -> {
                        if (method.getName().equals("store")) {
                            @SuppressWarnings("unchecked")
                            var targets = ((Stream<PublicationTargetIdentifier>) args[1]).toList();
                            stored.add(new Stored(args[0], targets));
                            return targets.stream().map(target -> TargetEventPublication.of(args[0], target)).toList();
                        }
                        return null;
                    });
        }
    }

    @Test
    void ac_evt_24_internal_registry_records_local_listeners_and_externalizes_with_transport() {
        var stored = new ArrayList<Stored>();
        var transport = new Transport();
        runner("internal", "internal", transport, stored).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            new TransactionTemplate(context.getBean(EventTransportTest.Manager.class))
                    .executeWithoutResult(status -> context.publishEvent(new Created("internal")));
            assertNotNull(context.getBean("first", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertNotNull(context.getBean("second", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertEquals(2, stored.size());
            var local = stored.stream().filter(value -> value.payload() instanceof Created).findFirst().orElseThrow();
            assertEquals(2, local.targets().size());
            assertTrue(transport.subscriptions.isEmpty());
            assertNotNull(context.getBean(Externalizer.class).sent.poll(5, TimeUnit.SECONDS));
        });
    }

    @Test void ac_evt_24_transport_absent_keeps_internal_publication_in_process() {
        var stored = new ArrayList<Stored>();
        runner("internal", "internal", null, stored).run(context -> {
            assertNull(context.getStartupFailure());
            new TransactionTemplate(context.getBean(EventTransportTest.Manager.class))
                    .executeWithoutResult(status -> context.publishEvent(new Created("internal")));
            assertNotNull(context.getBean("first", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertNotNull(context.getBean("second", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertEquals(1, stored.size());
            assertInstanceOf(Created.class, stored.getFirst().payload());
            assertTrue(context.getBean(Externalizer.class).sent.isEmpty());
        });
    }

    @Test void ac_evt_24_internal_or_loopback_publisher_externalizes_without_local_listeners() {
        for (String mode : List.of("internal", "loopback")) {
            var stored = new ArrayList<Stored>();
            var transport = new Transport();
            runner(mode, "none", "none", transport, stored).run(context -> {
                assertNull(context.getStartupFailure());
                new TransactionTemplate(context.getBean(EventTransportTest.Manager.class))
                        .executeWithoutResult(status -> context.publishEvent(new Created("outbound")));
                assertNotNull(context.getBean(Externalizer.class).sent.poll(5, TimeUnit.SECONDS));
                assertEquals(1, stored.size());
                assertInstanceOf(EventTransport.Envelope.class, stored.getFirst().payload());
                assertTrue(transport.subscriptions.isEmpty());
            });
        }
    }

    @Test
    void ac_evt_30_none_publisher_has_no_externalization_and_none_listener_has_no_delivery() {
        for (boolean publisherNone : List.of(true, false)) {
            var transport = new Transport();
            var stored = new ArrayList<Stored>();
            runner(publisherNone ? "none" : "internal", "none", "internal", transport, stored).run(context -> {
                if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
                new TransactionTemplate(context.getBean(EventTransportTest.Manager.class))
                        .executeWithoutResult(status -> context.publishEvent(new Created("none")));
                assertTrue(context.getBean("first", Listener.class).received().isEmpty());
                var second = context.getBean("second", Listener.class);
                if (publisherNone) {
                    assertTrue(second.received().isEmpty());
                    assertTrue(stored.isEmpty());
                } else {
                    assertNotNull(second.received().poll(5, TimeUnit.SECONDS));
                    var local = stored.stream().filter(value -> value.payload() instanceof Created)
                            .findFirst().orElseThrow();
                    assertEquals(1, local.targets().size());
                }
                assertTrue(transport.subscriptions.isEmpty());
                var externalizer = context.getBean(Externalizer.class);
                if (publisherNone) { assertTrue(externalizer.sent.isEmpty()); }
                else { assertNotNull(externalizer.sent.poll(5, TimeUnit.SECONDS)); }
            });
        }
    }

    @Test
    void ac_evt_18_resubmitted_publication_preserves_the_original_serializable_context() {
        var stored = new ArrayList<Stored>();
        var transport = new Transport();
        runner("loopback", "loopback", transport, stored).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var externalizer = context.getBean(Externalizer.class);
            MDC.put("trace", "original trace");
            try {
                new TransactionTemplate(context.getBean(EventTransportTest.Manager.class))
                        .executeWithoutResult(status -> context.publishEvent(new Created("resubmit")));
                var first = externalizer.sent.poll(5, TimeUnit.SECONDS);
                assertNotNull(first);
                assertEquals("original%20trace", first.headers().get("Topolith-Mdc-trace"));
                MDC.put("trace", "resubmission thread");
                var publication = stored.getFirst();
                Publications.resubmit(context, publication);
                assertEquals(first, externalizer.sent.poll(5, TimeUnit.SECONDS));
                assertEquals("resubmission thread", MDC.get("trace"));
            } finally { MDC.remove("trace"); }
        });
    }

    @Test
    void ac_evt_33_unsupported_batch_reports_tl0077_for_each_subscription() {
        var transport = new Transport();
        transport.unsupported = true;
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            Throwable failure = context.getStartupFailure();
            assertNotNull(failure);
            while (failure.getCause() != null) { failure = failure.getCause(); }
            String message = failure.getMessage();
            assertEquals(2, message.split("TL0077", -1).length - 1, message);
            assertTrue(message.contains("listener 'first'") && message.contains("listener 'second'"), message);
            assertEquals(0, transport.closed);
        });
    }

    @Test
    void ac_evt_18_stop_closes_the_batch_handle_once_even_when_close_fails() {
        var transport = new Transport();
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            transport.closeFails = true;
            var runtime = context.getBean(EventTransportRuntime.class);
            assertThrows(IllegalStateException.class, runtime::stop);
            assertEquals(1, transport.closed);
            assertFalse(runtime.isRunning());
            runtime.stop();
            assertEquals(1, transport.closed);
        });
    }

    @Test
    void ac_evt_18_a_callback_reached_after_stop_throws_so_the_record_is_redelivered() {
        var transport = new Transport();
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var callback = transport.callbacks.getFirst();
            context.getBean(EventTransportRuntime.class).stop();
            var envelope = new EventTransport.Envelope(Created.class.getName(), "publisher", "{\"order_id\":\"x\"}",
                    Map.of());
            var failure = assertThrows(IllegalStateException.class, () -> callback.accept(envelope));
            assertTrue(failure.getMessage().contains("closed"), failure.getMessage());
        });
    }

    @Test
    void ac_evt_11_12_two_subscriptions_deliver_only_their_own_inbound_copies_after_commit() {
        var transport = new Transport();
        var stored = new ArrayList<Stored>();
        runner("loopback", "loopback", transport, stored).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            Listener first = context.getBean("first", Listener.class);
            Listener second = context.getBean("second", Listener.class);
            var transaction = new TransactionTemplate(context.getBean(EventTransportTest.Manager.class));
            MDC.put("trace", "publication trace");
            try {
                transaction.executeWithoutResult(status -> {
                    context.publishEvent(new Created("one"));
                    assertTrue(first.received().isEmpty());
                    assertTrue(second.received().isEmpty());
                });
                var envelope = context.getBean(Externalizer.class).sent.poll(5, TimeUnit.SECONDS);
                assertNotNull(envelope);
                assertEquals("{\"order_id\":\"one\"}", envelope.payload());
                assertEquals("publication%20trace", envelope.headers().get("Topolith-Mdc-trace"));
                MDC.put("trace", "consumer trace");
                transport.send(envelope.eventType(), envelope).toCompletableFuture().join();
                assertEquals("consumer trace", MDC.get("trace"));
                for (Listener listener : List.of(first, second)) {
                    Receipt receipt = listener.received().poll(5, TimeUnit.SECONDS);
                    assertNotNull(receipt);
                    assertEquals(new Created("one"), receipt.event());
                    assertEquals("publication trace", receipt.trace());
                    assertTrue(receipt.transaction());
                    assertTrue(receipt.thread().startsWith("event-delivery-"));
                    assertNull(listener.received().poll(100, TimeUnit.MILLISECONDS));
                }
                assertTrue(context.getBean(Externalizer.class).sent.isEmpty());
                assertEquals(3, stored.size());
                assertInstanceOf(EventTransport.Envelope.class, stored.getFirst().payload());
                assertEquals(1, stored.get(1).targets().size());
                assertEquals(1, stored.get(2).targets().size());
            } finally { MDC.remove("trace"); }
        });
        assertEquals(1, transport.closed);
        assertTrue(transport.callbacks.isEmpty());
    }

    @Test
    void ac_evt_11_internal_listener_does_not_receive_the_loopback_inbound_copy() {
        var transport = new Transport();
        runner("internal", "loopback", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var transaction = new TransactionTemplate(context.getBean(EventTransportTest.Manager.class));
            transaction.executeWithoutResult(status -> context.publishEvent(new Created("mixed")));
            var internal = context.getBean("first", Listener.class);
            assertNotNull(internal.received().poll(5, TimeUnit.SECONDS));
            var envelope = context.getBean(Externalizer.class).sent.poll(5, TimeUnit.SECONDS);
            transport.send(envelope.eventType(), envelope).toCompletableFuture().join();
            assertNotNull(context.getBean("second", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertNull(internal.received().poll(100, TimeUnit.MILLISECONDS));
            assertEquals(List.of("second"), transport.subscriptions.stream()
                    .map(EventTransport.Subscription::listeningModule).toList());
        });
    }

    @Test
    void ac_evt_13_listener_id_resubmission_bypasses_crossing_filter_without_externalization() {
        var stored = new ArrayList<Stored>();
        var transport = new Transport();
        runner("loopback", "loopback", transport, stored).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var mapper = context.getBean(JsonMapper.class);
            var first = context.getBean("first", Listener.class);
            first.failNext();
            transport.callbacks.getFirst().accept(new EventTransport.Envelope(Created.class.getName(), "publisher",
                    mapper.writeValueAsString(new Created("retry")), Map.of()));
            assertNotNull(first.failures().poll(5, TimeUnit.SECONDS));
            assertTrue(first.received().isEmpty());
            Publications.resubmit(context, new Stored(new Created("retry"), stored.getFirst().targets()));
            assertNotNull(first.received().poll(5, TimeUnit.SECONDS));
            assertTrue(context.getBean("second", Listener.class).received().isEmpty());
            assertTrue(context.getBean(Externalizer.class).sent.isEmpty());
        });
    }

    @Test
    void ac_evt_32_inbound_commits_requires_new_before_ack_and_rejects_unknown_envelopes() {
        var transport = new Transport();
        runner("loopback", "internal", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var committed = new java.util.concurrent.atomic.AtomicBoolean();
            context.getSourceApplicationContext().addApplicationListener(event -> {
                if (event instanceof InboundEvent<?>) {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertNotEquals("publisher-transaction",
                            TransactionSynchronizationManager.getCurrentTransactionName());
                    TransactionSynchronizationManager.registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override public void afterCommit() { committed.set(true); }
                            });
                }
            });
            var envelope = new EventTransport.Envelope(Created.class.getName(), "publisher",
                    context.getBean(JsonMapper.class).writeValueAsString(new Created("ack")), Map.of());
            var transaction = new TransactionTemplate(context.getBean(EventTransportTest.Manager.class));
            transaction.setName("publisher-transaction");
            transaction.executeWithoutResult(status -> {
                transport.callbacks.getFirst().accept(envelope);
                assertTrue(committed.get());
                assertEquals("publisher-transaction", TransactionSynchronizationManager.getCurrentTransactionName());
                status.setRollbackOnly();
            });
            assertNotNull(context.getBean("first", Listener.class).received().poll(5, TimeUnit.SECONDS));
            assertThrows(IllegalArgumentException.class, () -> transport.callbacks.getFirst().accept(
                    new EventTransport.Envelope("unknown.Type", "publisher", "{}", Map.of())));
            assertThrows(IllegalArgumentException.class, () -> transport.callbacks.getFirst().accept(
                    new EventTransport.Envelope(Created.class.getName(), "unknown", envelope.payload(), Map.of())));
            assertTrue(context.getBean(Externalizer.class).sent.isEmpty());
        });
    }

    @Test
    void ac_evt_33_subscribe_unsupported_maps_to_tl0077_and_stop_is_idempotent() {
        var transport = new Transport();
        transport.unsupported = true;
        runner("loopback", "internal", transport, new ArrayList<>()).run(context -> {
            Throwable failure = context.getStartupFailure();
            while (failure.getCause() != null) { failure = failure.getCause(); }
            assertTrue(failure.getMessage().contains("TL0077"), failure.getMessage());
        });
        transport.unsupported = false;
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var runtime = context.getBean(EventTransportRuntime.class);
            runtime.start();
            runtime.stop();
            runtime.stop();
            assertEquals(1, transport.closed);
        });
    }

    @Test
    void ac_evt_36_one_batch_carries_every_callback_and_duplicate_start_does_not_resubscribe() {
        var transport = new Transport();
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var runtime = context.getBean(EventTransportRuntime.class);
            assertEquals(1, transport.batches);
            assertEquals(List.of("first", "second"), transport.subscriptions.stream()
                    .map(EventTransport.Subscription::listeningModule).toList());
            assertEquals(2, transport.callbacks.size());
            runtime.start();
            assertEquals(1, transport.batches);
            runtime.stop();
            runtime.start();
            assertEquals(2, transport.batches);
            assertEquals(2, transport.callbacks.size());
        });
    }

    @Test
    void ac_evt_36_activation_failure_maps_to_tl0077_for_its_subscription_only() {
        class UnsupportedTransport extends Transport {
            @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> batch) {
                throw new io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle.ActivationFailure(
                        List.copyOf(batch.keySet()).get(1), new UnsupportedOperationException("binder policy"));
            }
        }
        var transport = new UnsupportedTransport();
        runner("loopback", "loopback", transport, new ArrayList<>()).run(context -> {
            Throwable failure = context.getStartupFailure();
            assertNotNull(failure);
            while (failure.getCause() != null) { failure = failure.getCause(); }
            String message = failure.getMessage();
            assertEquals(1, message.split("TL0077", -1).length - 1, message);
            assertTrue(message.contains("binder policy"), message);
            assertTrue(message.contains("group=delivery.second"), message);
            assertFalse(message.contains("group=delivery.first"), message);
        });
    }

}
