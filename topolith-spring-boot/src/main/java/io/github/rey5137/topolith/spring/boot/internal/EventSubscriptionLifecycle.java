package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;

/** Internal outbound seam; inbound starts in the batch {@code EventTransport.subscribe} call (D-202). */
@Incubating
public interface EventSubscriptionLifecycle {
    default void prepareOutputs(java.util.Collection<String> destinations) { }

    default void prepareOutput(String destination, String publisher) {
        prepareOutputs(java.util.List.of(destination));
    }

    /** Thrown from {@code subscribe} to attribute a rejected inbound to one subscription (TL0077). */
    final class ActivationFailure extends UnsupportedOperationException {
        private final Subscription subscription;

        public ActivationFailure(Subscription subscription, UnsupportedOperationException cause) {
            super("destination=" + subscription.destination() + ", group=" + subscription.consumerGroup()
                    + ": " + cause.getMessage(), cause);
            this.subscription = java.util.Objects.requireNonNull(subscription);
        }

        public Subscription subscription() { return subscription; }
    }
}
