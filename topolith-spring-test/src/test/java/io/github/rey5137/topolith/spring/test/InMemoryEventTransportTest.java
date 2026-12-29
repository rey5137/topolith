package io.github.rey5137.topolith.spring.test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryEventTransportTest {
    static class Manager extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object tx,
                org.springframework.transaction.TransactionDefinition definition) { }
        @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) { }
        @Override protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) { }
    }
    public record Created(String orderId) { }
    public static class GetterOnly { public String getSecret() { return "private-value"; } }
    private final JsonMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private InMemoryEventTransport transport() {
        var transport = new InMemoryEventTransport(mapper);
        assertEquals("in-memory", transport.broker("orders"));
        transport.setBeanFactory(new DefaultListableBeanFactory());
        return transport;
    }

    private Envelope envelope(String value) {
        return new Envelope(Created.class.getName(), "publisher", mapper.writeValueAsString(new Created(value)),
                Map.of("topolith-context-trace", "captured"));
    }

    private Subscription subscription(String module) {
        return new Subscription(Created.class.getName(), Created.class.getName(), module, "test");
    }

    private static AutoCloseable subscribe(InMemoryEventTransport transport, Subscription subscription,
            java.util.function.Consumer<Envelope> inbound) {
        return transport.subscribe(Map.of(subscription, inbound));
    }

    @Test
    void ac_evt_43_send_from_another_thread_during_refresh_is_delivered() throws Exception {
        var received = new LinkedBlockingQueue<Envelope>();
        var event = envelope("early");
        try (var context = new GenericApplicationContext()) {
            context.registerBean(InMemoryEventTransport.class, () -> new InMemoryEventTransport(mapper));
            context.registerBean(SmartInitializingSingleton.class, () -> () -> {
                assertFalse(context.isRunning());
                var transport = context.getBean(InMemoryEventTransport.class);
                subscribe(transport, subscription("listener"), received::add);
                var send = new FutureTask<>(() -> transport.send(event.eventType(), event)
                        .toCompletableFuture().get(5, TimeUnit.SECONDS));
                Thread.ofPlatform().start(send);
                assertDoesNotThrow(() -> send.get(5, TimeUnit.SECONDS));
            });
            context.refresh();
            assertTrue(context.isRunning());
            assertEquals(event, received.poll(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void ac_evt_22_one_batch_registers_every_subscription_and_a_closed_one_keeps_its_delivery_failed()
            throws Exception {
        try (var transport = transport()) {
            var first = new ArrayList<Envelope>();
            var second = new ArrayList<Envelope>();
            var handle = new java.util.concurrent.atomic.AtomicReference<AutoCloseable>();
            var batch = new java.util.LinkedHashMap<Subscription, java.util.function.Consumer<Envelope>>();
            batch.put(subscription("first"), event -> {
                first.add(event);
                try { handle.get().close(); } catch (Exception failure) { throw new IllegalStateException(failure); }
            });
            batch.put(subscription("second"), second::add);
            handle.set(transport.subscribe(batch));
            transport.send(Created.class.getName(), envelope("stopping"));
            var failure = assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            assertEquals("Event subscription is closed", failure.getMessage());
            assertEquals(List.of(envelope("stopping")), first);
            assertTrue(second.isEmpty());
            transport.release(false, 1);
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            assertTrue(second.isEmpty(), "a closed subscription never consumes its retained delivery");
        }
    }

    @Test
    void ac_evt_22_json_copies_support_duplicate_requests_reordering_and_separate_consumer_groups() throws Exception {
        try (var transport = transport()) {
            var first = new ArrayList<Envelope>();
            var second = new ArrayList<Envelope>();
            var removed = new ArrayList<Envelope>();
            subscribe(transport, subscription("first"), first::add);
            subscribe(transport, subscription("second"), second::add);
            var handle = subscribe(transport, subscription("removed"), removed::add);
            handle.close();
            handle.close();
            transport.hold();
            var one = envelope("one");
            var two = envelope("two");
            transport.send(one.eventType(), one).toCompletableFuture().join();
            transport.send(two.eventType(), two).toCompletableFuture().join();
            assertTrue(first.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> transport.release(false, 0));
            transport.release(true, 2).toCompletableFuture().get(5, TimeUnit.SECONDS);
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(two, two, one, one), first);
            assertEquals(first, second);
            assertNotSame(two, first.getFirst());
            assertEquals("captured", first.getFirst().headers().get("topolith-context-trace"));
            assertTrue(removed.isEmpty());
            transport.send(one.eventType(), one).toCompletableFuture().join();
            transport.send(one.eventType(), one).toCompletableFuture().join();
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(6, first.size(), "a duplicate request must remain deliverable");
            transport.release(false, 1).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(6, first.size(), "an empty release must not replay successful deliveries");
        }
    }

    @Test
    void ac_evt_22_failed_delivery_is_observable_and_retained_without_losing_other_publications() {
        try (var transport = transport()) {
            var fail = new AtomicBoolean(true);
            var received = new ArrayList<Envelope>();
            subscribe(transport, subscription("listener"), event -> {
                if (fail.getAndSet(false)) { throw new IllegalStateException("retry"); }
                received.add(event);
            });
            transport.hold();
            transport.send(Created.class.getName(), envelope("retry"));
            transport.send(Created.class.getName(), envelope("following"));
            transport.release(false, 1);
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            assertEquals(List.of(envelope("following")), received);
            transport.release(false, 1);
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("following"), envelope("retry")), received);
        }
    }

    @Test
    void ac_evt_22_new_send_does_not_release_failed_deliveries() {
        try (var transport = transport()) {
            var fail = new AtomicBoolean(true);
            var attempts = new ArrayList<Envelope>();
            var healthy = new ArrayList<Envelope>();
            subscribe(transport, subscription("failing"), event -> {
                attempts.add(event);
                if (fail.getAndSet(false)) { throw new IllegalStateException("retry"); }
            });
            subscribe(transport, subscription("healthy"), healthy::add);
            transport.send(Created.class.getName(), envelope("first"));
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            transport.send(Created.class.getName(), envelope("second"));
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("first"), envelope("second")), attempts);
            assertEquals(List.of(envelope("first"), envelope("second")), healthy);
            transport.release(false, 1);
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("first"), envelope("second"), envelope("first")), attempts);
            assertEquals(List.of(envelope("first"), envelope("second")), healthy);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void ac_evt_22_failed_subscription_retries_independently_without_repeating_successful_subscriptions(int copies) {
        try (var transport = transport()) {
            var fail = new AtomicBoolean(true);
            var retried = new ArrayList<Envelope>();
            var received = new ArrayList<Envelope>();
            subscribe(transport, subscription("failing"), event -> {
                if (fail.get()) { throw new IllegalStateException("retry"); }
                retried.add(event);
            });
            subscribe(transport, subscription("healthy"), received::add);
            transport.hold();
            transport.send(Created.class.getName(), envelope("retry"));
            transport.release(false, copies);
            var expected = java.util.Collections.nCopies(copies, envelope("retry"));
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            assertEquals(expected, received);
            transport.release(false, 1);
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
            assertEquals(expected, received);
            fail.set(false);
            transport.release(false, 1);
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(expected, retried);
            assertEquals(expected, received);
        }
    }

    @Test
    void ac_evt_22_non_round_trip_payload_fails_tl0070_without_payload_values() {
        try (var transport = transport()) {
            var envelope = new Envelope(GetterOnly.class.getName(), "publisher",
                    mapper.writeValueAsString(new GetterOnly()), Map.of());
            // A getter with a constant value survives; an extra wire field does not.
            var lossy = new Envelope(envelope.eventType(), "publisher", "{\"omitted\":\"private-value\"}", Map.of());
            var failure = assertThrows(AssertionError.class, () -> transport.send(lossy.eventType(), lossy));
            assertTrue(failure.getMessage().contains("TL0070"));
            assertFalse(failure.getMessage().contains("private-value"));
        }
    }

    @Test
    void ac_evt_22_outbound_waits_for_commit_and_runs_on_its_own_executor() {
        try (var transport = transport()) {
            var received = new ArrayList<Envelope>();
            String publisherThread = Thread.currentThread().getName();
            subscribe(transport, subscription("listener"), event -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertNotEquals(publisherThread, Thread.currentThread().getName());
                received.add(event);
            });
            var transaction = new TransactionTemplate(new Manager());
            transaction.executeWithoutResult(status -> {
                transport.onApplicationEvent(new OutboundEvent(transport, Created.class.getName(), envelope("commit")));
                assertTrue(received.isEmpty());
            });
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("commit")), received);
            transaction.executeWithoutResult(status -> {
                transport.onApplicationEvent(new OutboundEvent(
                        transport, Created.class.getName(), envelope("rollback")));
                status.setRollbackOnly();
            });
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(1, received.size());
        }
    }

    /** D-203: with a registry-backed externalizer present, it alone sends, through this transport, exactly once. */
    @Test
    void ac_evt_24_registry_backed_externalizer_present_sends_once_through_the_transport() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("topolithEventDeliveryDurability",
                new io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability() {
                    @Override public boolean durableOutbound() { return true; }
                    @Override public boolean durableInbound() { return true; }
                });
        try (var transport = new InMemoryEventTransport(mapper)) {
            transport.setBeanFactory(beans);
            beans.registerSingleton("transport", transport);
            var received = new ArrayList<Envelope>();
            subscribe(transport, subscription("listener"), received::add);
            new TransactionTemplate(new Manager()).executeWithoutResult(status -> {
                transport.onApplicationEvent(new OutboundEvent(transport, Created.class.getName(), envelope("once")));
                // The externalizer, which a persistent registry runs after commit, sends through the transport.
                TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override public void afterCommit() {
                                transport.send(Created.class.getName(), envelope("once"));
                            }
                        });
            });
            transport.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("once")), received);
        }
    }

    @Test
    void ac_evt_19_unselected_transport_is_passive_and_selected_transport_uses_the_resolved_destination() {
        try (var selected = transport(); var unselected = transport()) {
            var delivered = new ArrayList<Envelope>();
            var unwanted = new ArrayList<Envelope>();
            subscribe(selected, new Subscription(Created.class.getName(), "custom", "listener", "test"),
                    delivered::add);
            subscribe(unselected, subscription("listener"), unwanted::add);
            var event = new OutboundEvent(selected, "custom", envelope("selected"));
            new TransactionTemplate(new Manager()).executeWithoutResult(status -> {
                selected.onApplicationEvent(event);
                unselected.onApplicationEvent(event);
            });
            selected.awaitIdle(Duration.ofSeconds(5));
            unselected.awaitIdle(Duration.ofSeconds(5));
            assertEquals(List.of(envelope("selected")), delivered);
            assertTrue(unwanted.isEmpty());
        }
    }

    @Test
    void ac_evt_22_wait_is_bounded_and_close_is_idempotent() throws Exception {
        var transport = transport();
        var started = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        subscribe(transport, subscription("listener"), event -> {
            started.countDown();
            try { assertTrue(unblock.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
        });
        try {
            transport.send(Created.class.getName(), envelope("wait"));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofMillis(5)));
        } finally {
            unblock.countDown();
            transport.close();
            transport.close();
        }
        assertThrows(IllegalStateException.class, () -> transport.send(Created.class.getName(), envelope("closed")));
        assertThrows(IllegalStateException.class, () -> subscribe(transport, subscription("closed"), event -> { }));
    }
}
