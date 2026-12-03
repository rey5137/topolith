package io.github.rey5137.topolith.spring.boot;

import io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability;

/** A test transport whose host is assumed durable, for tests that are not about TL0074 (D-203). */
interface DurableEventTransport extends EventTransport, EventDeliveryDurability {
    @Override default boolean durableOutbound() { return true; }
    @Override default boolean durableInbound() { return true; }
}
