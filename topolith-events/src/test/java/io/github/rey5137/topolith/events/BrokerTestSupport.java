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
        @Override public AutoCloseable subscribe(Subscription subscription, Consumer<Envelope> inbound) {
            subscriptions.add(subscription);
            return delegate.subscribe(subscription, envelope -> {
                inbound.accept(envelope);
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                afterInbound.run();
                returned.incrementAndGet();
            });
        }
    }

    private BrokerTestSupport() { }
}
