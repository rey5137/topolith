package io.github.rey5137.topolith.spring.test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability;

/**
 * A test-only event transport for contexts where an event publisher or listener is mocked or absent and event
 * delivery is not under test, such as a module run as {@code external} against {@code @TopolithMock} (D-201).
 *
 * <p>It records each send and each subscription, advertises inbound support, completes sends normally and never
 * delivers anything. Having nothing to redeliver, it satisfies the startup durability check (TL0074) without a
 * persistent registry (D-203). Transport selection still applies: with several transports, name this bean in
 * {@code topolith.events.transport}. To test event delivery, use {@link InMemoryEventTransport} or a real broker.
 */
@Incubating
public final class StubEventTransport implements EventTransport, EventDeliveryDurability {
    /** One recorded send. */
    @Incubating
    public record Sent(String destination, Envelope envelope) {
        public Sent {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(envelope, "envelope");
        }
    }

    private final String broker;
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();

    /** A stub reporting the broker family token {@code stub}. */
    public StubEventTransport() { this("stub"); }

    /** A stub reporting {@code broker} as its broker family token for every destination. */
    public StubEventTransport(String broker) {
        if (Objects.requireNonNull(broker, "broker").isBlank()) {
            throw new IllegalArgumentException("broker must not be blank");
        }
        this.broker = broker;
    }

    @Override public String broker(String destination) { return broker; }
    @Override public boolean supportsInbound() { return true; }

    /** Records the send and completes it normally; nothing is delivered. */
    @Override
    public CompletionStage<Void> send(String destination, Envelope envelope) {
        sent.add(new Sent(destination, envelope));
        return CompletableFuture.completedFuture(null);
    }

    /** Records the subscriptions and returns a handle that does nothing, however often it is closed. */
    @Override
    public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
        this.subscriptions.addAll(subscriptions.keySet());
        return () -> { };
    }

    /** The sends recorded so far, in order; a read-only live view. */
    public List<Sent> sent() { return Collections.unmodifiableList(sent); }

    /** The subscriptions recorded so far, in order; a read-only live view. */
    public List<Subscription> subscriptions() { return Collections.unmodifiableList(subscriptions); }

    /** Internal: a stub never delivers, so there is nothing to make durable. */
    @Override public boolean durableOutbound() { return true; }

    /** Internal: a stub never delivers, so there is nothing to make durable. */
    @Override public boolean durableInbound() { return true; }
}
