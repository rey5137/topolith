package io.github.rey5137.topolith.samples.paymenttests;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** D-201: HTTP-only tests do not exercise event delivery. */
@TestConfiguration(proxyBeanMethods = false)
public class StubPaymentEvents {
    // snippet:start stub-payment-events
    @Bean
    EventTransport mockedPaymentEvents() {
        return new EventTransport() {
            @Override
            public String broker(String destination) { return "stub"; }

            @Override
            public boolean supportsInbound() { return true; }

            @Override
            public CompletionStage<Void> send(String destination, Envelope envelope) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
                return () -> { };
            }
        };
    }
    // snippet:end stub-payment-events
}
