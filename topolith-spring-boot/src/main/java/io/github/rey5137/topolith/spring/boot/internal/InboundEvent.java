package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.context.PayloadApplicationEvent;

/** An inbound delivery belongs to one subscription, even when several modules listen to the same type. */
@Incubating
public final class InboundEvent<T> extends PayloadApplicationEvent<T> {
    private final String listeningModule;

    public InboundEvent(Object source, T payload, String listeningModule) {
        super(source, payload);
        this.listeningModule = listeningModule;
    }

    public String listeningModule() { return listeningModule; }
}
