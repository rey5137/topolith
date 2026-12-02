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
     * Starts one subscription during lifecycle start. The consumer calls {@code inbound} on its own threads and
     * acknowledges only when it returns, after the inbound transaction commits. An exception requires redelivery.
     * The returned handle stops delivery, has an idempotent {@code close}, and is closed on application stop.
     */
    AutoCloseable subscribe(Subscription subscription, Consumer<Envelope> inbound);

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
