package io.github.rey5137.topolith.samples.hosts.monolith;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import io.github.rey5137.topolith.samples.payment.api.PaymentCharged;
import io.github.rey5137.topolith.samples.user.PaymentReceipts;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;


import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.samples.payment.api.ChargeRequest;
import io.github.rey5137.topolith.samples.payment.api.PaymentDeclinedException;
import io.github.rey5137.topolith.samples.paymenttests.AbstractPaymentTest;
import io.github.rey5137.topolith.samples.paymenttests.PaymentObservations;
import io.github.rey5137.topolith.samples.user.UserAutoConfiguration;
import io.github.rey5137.topolith.samples.user.api.UserApi;
import io.github.rey5137.topolith.spring.test.TopolithByValue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The internal column of the payment mode matrix: payment runs in-process behind the by-value proxy (R-TEST-05). */
@Import(PaymentObservations.class)
// snippet:start monolith-payment-test
@SpringBootTest(classes = MonolithApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@TopolithByValue("payment")
class MonolithPaymentTest extends AbstractPaymentTest {
    @Override
    protected Mode paymentMode() {
        return Mode.INTERNAL;
    }
// snippet:end monolith-payment-test

    @Test
    void ac_rep_30_monolith_pauses_call_recording_until_http_attribution() {
        assertEquals("false", environment.getProperty("topolith.test.record-calls"));
        assertEquals(Mode.INTERNAL, paymentMode());
    }

    @org.junit.jupiter.api.AfterAll
    static void verifyRecordedCalls(@Autowired Environment environment) throws Exception {
        RecordedCalls.verify(environment, MonolithPaymentTest.class, true);
    }

    @DynamicPropertySource
    static void recordingRun(DynamicPropertyRegistry registry) {
        // Recording returns in M13.6 with the HTTP test-client adapters (AC-TEST-40).
        registry.add("topolith.test.record-calls", () -> "false");
        registry.add("topolith.test.record-calls.run-id", () -> RecordedCalls.RUN_ID);
    }

    @Autowired
    ApplicationContext context;

    /** Positive control for the payment host's absence check: here the same user beans really exist. */
    @Test
    void user_module_registers_its_auto_configuration_and_contract_bean() {
        assertEquals(1, context.getBeanNamesForType(UserAutoConfiguration.UserMarker.class).length);
        assertEquals(1, context.getBeanNamesForType(UserApi.class).length);
    }

    /** The proxy is really in front of payment: the caller gets a rebuilt copy of the provider's declared exception. */
    @Test
    void ac_test_14_by_value_proxy_hands_the_caller_a_copy_of_the_declared_exception() {
        ChargeRequest request = new ChargeRequest("declined-" + UUID.randomUUID(), new BigDecimal("1000000"));
        PaymentDeclinedException declined = assertThrows(PaymentDeclinedException.class,
                () -> paymentApi.charge(request));
        assertEquals(1, declined.getSuppressed().length);
        PaymentDeclinedException original = assertInstanceOf(PaymentDeclinedException.class,
                declined.getSuppressed()[0]);
        assertNotSame(original, declined);
        assertEquals(original.getMessage(), declined.getMessage());
    }
    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void ac_evt_17_duplicate_receipts_are_idempotent_and_later_payments_are_recorded() {
        PaymentReceipts receipts = new PaymentReceipts(jdbc);
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        PaymentCharged event = new PaymentCharged(first, "duplicate", BigDecimal.TEN, null);
        receipts.charged(event);
        receipts.charged(event);
        receipts.charged(new PaymentCharged(second, "later", BigDecimal.ONE, null));
        assertEquals(2, jdbc.queryForObject(
                "select count(*) from user_payment_receipt where payment_id in (?, ?)", Integer.class, first, second));
    }

    @Test
    void ac_evt_17_rollback_does_not_record_a_receipt() {
        String id = UUID.randomUUID().toString();
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            events.publishEvent(new PaymentCharged(id, "rollback", BigDecimal.TEN, null));
            status.setRollbackOnly();
        });
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertEquals(0, jdbc.queryForObject(
                        "select count(*) from user_payment_receipt where payment_id = ?", Integer.class, id)));
    }

}
