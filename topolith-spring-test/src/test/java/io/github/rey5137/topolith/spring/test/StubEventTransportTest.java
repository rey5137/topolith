package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StubEventTransportTest {
    private static final Envelope ENVELOPE = new Envelope("payment.api.Charged", "payment", "{}", Map.of());

    @Test
    void d201_stub_records_sends_and_subscriptions_read_only_and_never_delivers() throws Exception {
        assertTrue(StubEventTransport.class.isAnnotationPresent(Incubating.class));
        var stub = new StubEventTransport();
        assertEquals("stub", stub.broker("any"));
        assertTrue(stub.supportsInbound());
        var subscription = new Subscription("payment.api.Charged", "charges", "user", "host");
        Consumer<Envelope> inbound = envelope -> fail("a stub never delivers");
        var handle = stub.subscribe(Map.of(subscription, inbound));
        assertTrue(stub.send("charges", ENVELOPE).toCompletableFuture().isDone());
        assertEquals(List.of(new StubEventTransport.Sent("charges", ENVELOPE)), stub.sent());
        assertEquals(List.of(subscription), stub.subscriptions());
        assertThrows(UnsupportedOperationException.class, () -> stub.sent().clear());
        assertThrows(UnsupportedOperationException.class, () -> stub.subscriptions().clear());
        handle.close();
        handle.close();
        stub.send("charges", ENVELOPE);
        assertEquals(2, stub.sent().size());
    }

    @Test
    void d201_stub_reports_its_broker_token_and_rejects_a_blank_one() {
        assertEquals("kafka", new StubEventTransport("kafka").broker("charges"));
        assertThrows(IllegalArgumentException.class, () -> new StubEventTransport(" "));
        assertThrows(NullPointerException.class, () -> new StubEventTransport(null));
        assertThrows(NullPointerException.class, () -> new StubEventTransport().send(null, ENVELOPE));
    }
}
