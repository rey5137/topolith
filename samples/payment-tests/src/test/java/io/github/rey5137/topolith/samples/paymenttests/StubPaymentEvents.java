package io.github.rey5137.topolith.samples.paymenttests;

import io.github.rey5137.topolith.spring.test.StubEventTransport;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** D-201: HTTP-only tests do not exercise event delivery. */
@TestConfiguration(proxyBeanMethods = false)
public class StubPaymentEvents {
    // snippet:start stub-payment-events
    @Bean
    StubEventTransport mockedPaymentEvents() {
        return new StubEventTransport();
    }
    // snippet:end stub-payment-events
}
