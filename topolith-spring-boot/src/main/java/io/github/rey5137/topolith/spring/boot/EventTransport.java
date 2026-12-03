package io.github.rey5137.topolith.spring.boot;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Incubating;

/** The broker boundary for mode-aware events (R-EVT-04, D-190). */
@Incubating
public interface EventTransport {
    /** Broker family carrying this destination: kafka, amqp or in-memory (D-200). */
    String broker(String destination);

    /**
     * Called after commit, outside a transaction, concurrently and again on resubmission. Complete in bounded time
     * once the broker accepts; a thrown exception or failed stage leaves the publication failed.
     */
    CompletionStage<Void> send(String destination, Envelope envelope);

    /** Read once at startup, before subscribing; must not contact the broker. */
    boolean supportsInbound();

    /**
     * Starts every subscription of the host at once (D-202): called once at lifecycle start, only when the map is
     * non-empty. The map is unmodifiable and iterates in descriptor crossing order. Start delivery only inside this
     * call, once every callback is registered. Each callback runs on the transport's threads; acknowledge a record
     * only when its callback returns, after the inbound transaction commits. An exception requires redelivery. A
     * record whose type has no callback on a shared destination may be acknowledged and skipped (D-196). The
     * returned handle is closed on application stop; its idempotent {@code close} stops all consumption before it
     * releases the callbacks, and never acknowledges a record that arrives once closing has begun. A transport that
     * cannot consume throws {@link UnsupportedOperationException}; the host then reports TL0077 for each subscription.
     */
    AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions);

    /** Payload JSON and encoded D-90 headers captured at publication, suitable for persistent publication storage. */
    @Incubating
    record Envelope(String eventType, String publisherModule, String payload, Map<String, String> headers) {
        public Envelope {
            Objects.requireNonNull(eventType);
            Objects.requireNonNull(publisherModule);
            Objects.requireNonNull(payload);
            headers = Map.copyOf(headers);
        }
    }

    /** One descriptor event type and listening module; the destination defaults to the event's binary class name. */
    @Incubating
    record Subscription(String eventType, String destination, String listeningModule, String application) {
        public Subscription {
            Objects.requireNonNull(eventType);
            Objects.requireNonNull(destination);
            Objects.requireNonNull(listeningModule);
            Objects.requireNonNull(application);
        }

        public String consumerGroup() { return application + "." + listeningModule; }
    }
}
