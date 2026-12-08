package io.github.rey5137.topolith.samples.payment;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;

// snippet:start payment-properties
/** Binds payment settings, including defaults from {@code config/modules/payment.yml}. */
@ConfigurationProperties(prefix = "payment")
public class PaymentProperties {
    private BigDecimal maxAmount;

    public BigDecimal getMaxAmount() {
        return maxAmount;
    }

    public void setMaxAmount(BigDecimal maxAmount) {
        this.maxAmount = maxAmount;
    }
}
// snippet:end payment-properties
