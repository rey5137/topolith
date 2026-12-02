package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.core.ResolvableType;

/** The envelope is the registry payload: context survives serialization and resubmission (D-191). */
@Incubating
public final class OutboundEvent extends PayloadApplicationEvent<EventTransport.Envelope> {
    private final String destination;

    public OutboundEvent(EventTransport transport, String destination, EventTransport.Envelope envelope) {
        super(transport, envelope);
        this.destination = java.util.Objects.requireNonNull(destination);
    }

    public String destination() { return destination; }

    @Override public ResolvableType getResolvableType() {
        return ResolvableType.forClassWithGenerics(PayloadApplicationEvent.class, EventTransport.Envelope.class);
    }
}
