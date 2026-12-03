package io.github.rey5137.topolith.samples.user;

import io.github.rey5137.topolith.samples.payment.api.PaymentCharged;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.event.TransactionalEventListener;

/** Stores receipts independently of order creation, which may finish after the charge event arrives. */
@Configuration(proxyBeanMethods = false)
@EnableAsync(proxyTargetClass = true)
public class PaymentReceipts {
    private final JdbcTemplate jdbc;

    public PaymentReceipts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // snippet:start payment-receipt-listener
    @Async
    @TransactionalEventListener
    public void charged(PaymentCharged event) {
        try {
            jdbc.update("insert into user_payment_receipt (payment_id) values (?)", event.id());
        } catch (DuplicateKeyException ignored) {
            // Redelivery of an already recorded payment is harmless.
        }
    }
    // snippet:end payment-receipt-listener
}
