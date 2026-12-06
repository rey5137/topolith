package io.github.rey5137.topolith.spring.test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import io.github.rey5137.topolith.spring.boot.internal.TestEventTransport;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.core.ResolvableType;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * A test broker with real JSON boundaries and the production inbound callback. It accepts publications after commit
 * on its own executor. Hold and release deliveries to exercise duplicates, reordering and redelivery (D-194).
 */
@Incubating
public final class InMemoryEventTransport implements TestEventTransport, GenericApplicationListener,
        BeanFactoryAware, DisposableBean, AutoCloseable {
    private record Pending(String destination, Envelope envelope, Registration registration,
                           Consumer<Runnable> snapshot) { }
    private final JsonMapper mapper;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "topolith-event-transport");
        thread.setDaemon(true);
        return thread;
    });
    private final List<Registration> registrations = new CopyOnWriteArrayList<>();
    private final List<Pending> pending = new ArrayList<>();
    private final List<Pending> failed = new ArrayList<>();
    private final List<CompletableFuture<Void>> deliveries = new ArrayList<>();
    private ConfigurableListableBeanFactory beans;
    private Executor deliveryExecutor = executor;
    private Supplier<Consumer<Runnable>> snapshots;
    private boolean held;
    private boolean closed;
    private volatile Boolean deferred;

    public InMemoryEventTransport(JsonMapper mapper) { this.mapper = java.util.Objects.requireNonNull(mapper); }

    @Override public void setBeanFactory(BeanFactory factory) {
        beans = (ConfigurableListableBeanFactory) factory;
        if (beans.containsSingleton(RecordingSupport.RECORDER)) { Recording.install(this); }
    }
    @Override public boolean inTestContext() { return beans != null && beans.containsSingleton(ByValue.RECORDER); }
    @Override public String broker(String destination) { return "in-memory"; }
    @Override public boolean supportsInbound() { return true; }
    @Override public boolean supportsAsyncExecution() { return false; }
    @Override public boolean supportsEventType(ResolvableType type) { return true; }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (!(event instanceof OutboundEvent outbound) || outbound.getSource() != this) { return; }
        if (!TransactionSynchronizationManager.isSynchronizationActive() || deferred()) { return; }
        Runnable committed = captured(() -> schedule(() -> send(outbound.destination(), outbound.getPayload())
                .toCompletableFuture().join()));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { committed.run(); }
        });
    }

    /** D-203: a registry-backed externalizer already sends through this transport, so the direct path stays off. */
    private boolean deferred() {
        if (deferred == null) {
            deferred = beans != null && beans.getBeanProvider(EventDeliveryDurability.class).stream()
                    .anyMatch(durability -> !(durability instanceof EventTransport) && durability.durableOutbound());
        }
        return deferred;
    }

    @Override
    public synchronized CompletionStage<Void> send(String destination, Envelope envelope) {
        checkOpen();
        Envelope copy = roundTrip(envelope);
        pending.add(new Pending(java.util.Objects.requireNonNull(destination), copy, null,
                snapshots == null ? null : snapshots.get()));
        if (!held) {
            var batch = new ArrayList<>(pending);
            pending.clear();
            dispatch(batch, false, 1);
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public synchronized AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
        checkOpen();
        var added = subscriptions.entrySet().stream()
                .map(entry -> new Registration(entry.getKey(), entry.getValue())).toList();
        registrations.addAll(added);
        return () -> added.forEach(Registration::close);
    }

    /** Retains accepted publications until {@link #release(boolean, int)}. */
    public synchronized void hold() { checkOpen(); held = true; }

    /** Releases the current batch, optionally reversed, delivering each item {@code copies} times per subscription. */
    public synchronized CompletionStage<Void> release(boolean reverse, int copies) {
        checkOpen();
        if (copies < 1) { throw new IllegalArgumentException("copies must be positive"); }
        var batch = new ArrayList<>(failed);
        failed.clear();
        batch.addAll(pending);
        pending.clear();
        held = false;
        return dispatch(batch, reverse, copies);
    }

    private CompletionStage<Void> dispatch(List<Pending> batch, boolean reverse, int copies) {
        if (reverse) { Collections.reverse(batch); }
        return schedule(() -> {
            Throwable failure = null;
            for (var item : batch) {
                var targets = item.registration() == null ? registrations : List.of(item.registration());
                for (int copy = 0; copy < copies; copy++) {
                    for (var registration : targets) {
                        try {
                            if (item.snapshot() == null) { registration.deliver(item); }
                            else {
                                item.snapshot().accept(() -> registration.deliver(item));
                            }
                        }
                        catch (RuntimeException | Error exception) {
                            synchronized (this) {
                                failed.add(new Pending(item.destination(), item.envelope(), registration,
                                        item.snapshot()));
                            }
                            if (failure == null) { failure = exception; }
                            else if (failure != exception) { failure.addSuppressed(exception); }
                        }
                    }
                }
            }
            if (failure instanceof Error error) { throw error; }
            if (failure != null) { throw new java.util.concurrent.CompletionException(failure); }
        });
    }

    /** Waits for accepted asynchronous work; consumer failures are observable and remain available for redelivery. */
    public void awaitIdle(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            List<CompletableFuture<Void>> work;
            synchronized (this) {
                if (deliveries.isEmpty()) { return; }
                work = List.copyOf(deliveries);
            }
            try {
                CompletableFuture.allOf(work.toArray(CompletableFuture[]::new))
                        .get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for event delivery", failure);
            } catch (java.util.concurrent.ExecutionException failure) {
                if (failure.getCause() instanceof Error error) { throw error; }
                if (failure.getCause() instanceof RuntimeException runtime) { throw runtime; }
                throw new java.util.concurrent.CompletionException(failure.getCause());
            } catch (java.util.concurrent.TimeoutException failure) {
                throw new IllegalStateException("Timed out waiting for event delivery", failure);
            } finally {
                synchronized (this) { deliveries.removeIf(task -> work.contains(task) && task.isDone()); }
            }
        }
    }

    private synchronized CompletableFuture<Void> schedule(Runnable work) {
        checkOpen();
        var future = CompletableFuture.runAsync(work, deliveryExecutor);
        deliveries.add(future);
        return future;
    }

    private Runnable captured(Runnable work) {
        if (snapshots == null) { return work; }
        var snapshot = snapshots.get();
        return () -> snapshot.accept(work);
    }

    private static final class Recording {
        private Recording() { }

        static void install(InMemoryEventTransport transport) {
            var recorder = transport.beans.getBean(RecordingSupport.RECORDER, ModuleCallRecorder.class);
            transport.deliveryExecutor = new RecordingExecutors.Adapter(recorder, transport.executor);
            transport.snapshots = () -> {
                var snapshot = recorder.capture();
                return work -> {
                    try (var ignored = snapshot.setThreadLocals()) { work.run(); }
                };
            };
        }
    }

    private Envelope roundTrip(Envelope envelope) {
        String path = "$";
        try {
            var copy = mapper.readValue(mapper.writeValueAsString(envelope), Envelope.class);
            Class<?> type = ClassUtils.resolveClassName(copy.eventType(), beans.getBeanClassLoader());
            Object payload = mapper.readValue(copy.payload(), type);
            Object original = mapper.readValue(copy.payload(), Object.class);
            Object restored = new JsonMapperSerializer(mapper).tree(payload, type);
            path = ByValueJson.diff(original, restored, "$");
            if (path == null) { return copy; }
        } catch (RuntimeException failure) {
            // Jackson messages can contain the payload. The diagnostic deliberately contains only its path.
        }
        throw new AssertionError(TopolithCode.TL0070 + ": Publisher module '" + envelope.publisherModule()
                + "', event '"
                + envelope.eventType() + "' does not survive the JSON round trip at " + path);
    }

    private void checkOpen() {
        if (closed) { throw new IllegalStateException("Event transport is closed"); }
    }

    @Override public void destroy() { close(); }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) { return; }
            closed = true;
            pending.clear();
            failed.clear();
        }
        registrations.forEach(Registration::close);
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Event transport executor did not stop");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted stopping event transport", failure);
        }
    }

    private final class Registration implements AutoCloseable {
        private final Subscription subscription;
        private final Consumer<Envelope> inbound;
        private volatile boolean active = true;

        Registration(Subscription subscription, Consumer<Envelope> inbound) {
            this.subscription = java.util.Objects.requireNonNull(subscription);
            this.inbound = java.util.Objects.requireNonNull(inbound);
        }

        void deliver(Pending item) {
            if (subscription.destination().equals(item.destination())
                    && subscription.eventType().equals(item.envelope().eventType())) {
                // D-202: a closed subscription rejects, so the item stays failed instead of being dropped.
                if (!active) { throw new IllegalStateException("Event subscription is closed"); }
                inbound.accept(roundTrip(item.envelope()));
            }
        }

        @Override public synchronized void close() {
            active = false;
            registrations.remove(this);
        }
    }
}
