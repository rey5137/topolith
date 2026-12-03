package io.github.rey5137.topolith.samples.hosts.monolith;

import io.github.rey5137.topolith.spring.test.InMemoryEventTransport;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/** A broker for the monolith's loopback payment contexts. */
@TestConfiguration(proxyBeanMethods = false)
public class SampleEventTransport {
    @Bean
    InMemoryEventTransport sampleEventTransport(JsonMapper mapper) {
        return new InMemoryEventTransport(mapper);
    }
}
