package io.github.rey5137.topolith.events;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.BrokerInboundHost;
import org.springframework.context.ApplicationContext;
import org.springframework.modulith.events.EventPublication.Status;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;

final class BrokerTestSupport {
    static void await(BooleanSupplier condition) throws InterruptedException {
        await(condition, () -> "condition met within 45 seconds");
    }

    static void await(BooleanSupplier condition, Supplier<String> description) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(25); }
        assertThat(condition.getAsBoolean()).as(description).isTrue();
    }

    static void retryListener(ApplicationContext context) throws InterruptedException {
        var healthy = context.getBean(BrokerInboundHost.Healthy.class);
        var failing = context.getBean(BrokerInboundHost.Failing.class);
        var repository = context.getBean(EventPublicationRepository.class);
        Supplier<String> state = () -> {
            var incomplete = repository.findIncompletePublications();
            return "listener retry within 45 seconds: healthy.received=" + healthy.received()
                    + ", failing.attempts=" + failing.attempts() + ", failing.received=" + failing.received()
                    + ", incomplete publications=" + incomplete.size() + " " + incomplete.stream()
                            .map(publication -> publication.getTargetIdentifier() + ":" + publication.getStatus())
                            .toList();
        };
        // Listener counters advance before the registry records the outcome.
        await(() -> {
            var incomplete = repository.findIncompletePublications();
            return healthy.received() == 1 && failing.attempts() == 1 && incomplete.size() == 1
                    && incomplete.getFirst().getStatus() == Status.FAILED;
        }, state);
        failing.fail(false);
        context.getBean(FailedEventPublications.class).resubmit(
                ResubmissionOptions.defaults().withMinAge(Duration.ZERO));
        await(() -> failing.received() == 1 && repository.findIncompletePublications().isEmpty(), state);
        assertThat(healthy.received()).isEqualTo(1);
        assertThat(failing.attempts()).isEqualTo(2);
    }

    static final class Probe implements EventTransport {
        final EventTransport delegate;
        final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();
        final AtomicInteger returned = new AtomicInteger();
        final List<Envelope> sent = new CopyOnWriteArrayList<>();
        volatile boolean failSend;
        volatile Runnable afterInbound = () -> { };

        Probe(EventTransport delegate) { this.delegate = delegate; }
        @Override public java.util.concurrent.CompletionStage<Void> send(String destination, Envelope envelope) {
            sent.add(envelope);
            if (failSend) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("send failed"));
            }
            return delegate.send(destination, envelope);
        }
        @Override public String broker(String destination) { return delegate.broker(destination); }
        @Override public boolean supportsInbound() { return delegate.supportsInbound(); }
        @Override public AutoCloseable subscribe(java.util.Map<Subscription, Consumer<Envelope>> batch) {
            subscriptions.addAll(batch.keySet());
            java.util.Map<Subscription, Consumer<Envelope>> wrapped = new java.util.LinkedHashMap<>();
            batch.forEach((subscription, inbound) -> wrapped.put(subscription, envelope -> {
                inbound.accept(envelope);
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                afterInbound.run();
                returned.incrementAndGet();
            }));
            return delegate.subscribe(java.util.Collections.unmodifiableMap(wrapped));
        }
    }

    /** Two types on one consumer group: a backlog of both, waiting while the host is down, is delivered on restart. */
    static void restartWithBacklogLosesNothing(EventTransport transport, String firstDestination,
            String secondDestination, String host) throws Exception {
        var first = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var second = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var batch = batch(firstDestination, secondDestination, host, first, second, 0);
        try (var running = transport.subscribe(batch)) {
            send(transport, firstDestination, "first", 0);
            send(transport, secondDestination, "second", 1);
            await(() -> first.size() == 1 && second.size() == 1);
        }
        for (int id = 2; id < 12; id++) {
            send(transport, id % 2 == 0 ? firstDestination : secondDestination, id % 2 == 0 ? "first" : "second", id);
        }
        try (var restarted = transport.subscribe(batch)) {
            await(() -> first.size() == 6 && second.size() == 6,
                    () -> "backlog delivered: first=" + first + ", second=" + second);
        }
    }

    /** Closing while two types are published to one group loses nothing: unacknowledged records come back. */
    static void closeWhilePublishingLosesNothing(EventTransport transport, String destination, String host)
            throws Exception {
        var first = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var second = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var batch = batch(destination, destination, host, first, second, 20);
        int count = 40;
        var handle = transport.subscribe(batch);
        var published = java.util.concurrent.CompletableFuture.runAsync(() -> {
            for (int id = 0; id < count; id++) { send(transport, destination, id % 2 == 0 ? "first" : "second", id); }
        });
        try {
            await(() -> first.size() + second.size() >= 6);
        } finally { handle.close(); }
        published.get(30, java.util.concurrent.TimeUnit.SECONDS);
        try (var restarted = transport.subscribe(batch)) {
            await(() -> first.size() == count / 2 && second.size() == count / 2,
                    () -> "every record delivered: first=" + first + ", second=" + second);
        }
    }

    private static java.util.Map<EventTransport.Subscription, Consumer<EventTransport.Envelope>> batch(
            String firstDestination, String secondDestination, String host, java.util.Set<String> first,
            java.util.Set<String> second, long pause) {
        return java.util.Map.of(
                new EventTransport.Subscription("first", firstDestination, "user", host), envelope -> {
                    pause(pause);
                    first.add(envelope.payload());
                },
                new EventTransport.Subscription("second", secondDestination, "user", host), envelope -> {
                    pause(pause);
                    second.add(envelope.payload());
                });
    }

    private static void pause(long millis) {
        try { Thread.sleep(millis); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static void send(EventTransport transport, String destination, String type, int id) {
        var envelope = new EventTransport.Envelope(type, "payment", "{\"id\":" + id + "}", java.util.Map.of());
        transport.send(destination, envelope).toCompletableFuture().join();
    }

    /** One batch subscription, as the host makes it (D-202). */
    static AutoCloseable subscribe(EventTransport transport, EventTransport.Subscription subscription,
            Consumer<EventTransport.Envelope> inbound) {
        return transport.subscribe(java.util.Map.of(subscription, inbound));
    }

    private BrokerTestSupport() { }
}
