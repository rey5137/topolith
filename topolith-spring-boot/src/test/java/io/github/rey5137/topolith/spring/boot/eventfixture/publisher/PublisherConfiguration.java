package io.github.rey5137.topolith.spring.boot.eventfixture.publisher;

import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api.Created;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;

@AutoConfiguration
public class PublisherConfiguration {
    @Bean
    public SameModule sameModule() { return new SameModule(); }

    public static class SameModule {
        private final AtomicReference<Created> received = new AtomicReference<>();
        @EventListener
        public void receive(Created event) { received.set(event); }
        public Created received() { return received.get(); }
    }
}
