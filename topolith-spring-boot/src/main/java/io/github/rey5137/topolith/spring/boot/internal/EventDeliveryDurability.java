package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;

/**
 * Internal seam: what makes the selected transport's delivery durable (D-203). The Modulith adapter supplies it over
 * a validated persistent Event Publication Registry; test transports implement it and keep their own redelivery.
 */
@Incubating
public interface EventDeliveryDurability {
    /** Outbound envelopes are sent by a registry-backed externalizer, so a failed send is resubmitted. */
    boolean durableOutbound();

    /** Inbound republication is recorded in a persistent registry, so a failed after-commit listener is resubmitted. */
    boolean durableInbound();
}
