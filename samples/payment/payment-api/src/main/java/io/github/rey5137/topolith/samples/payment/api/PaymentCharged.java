package io.github.rey5137.topolith.samples.payment.api;

import java.math.BigDecimal;

import io.github.rey5137.topolith.annotation.TopolithEvent;

// snippet:start payment-charged
/** A successful charge, identified by payment id so consumers can tolerate duplicate delivery. */
@TopolithEvent
public record PaymentCharged(String id, String reference, BigDecimal amount, String tenant) {
}
// snippet:end payment-charged
