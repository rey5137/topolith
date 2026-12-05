package io.github.rey5137.topolith.samples.hosts.hybrid;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.samples.paymenttests.AbstractPaymentTest;
import io.github.rey5137.topolith.samples.paymenttests.PaymentObservations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.kafka.KafkaContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs payment-service as its Boot fat JAR in a container and reaches it over the fixed URL (D-69). The payment module
 * is not on the test classpath at all, so the host context can hold no trace of it (INV-2).
 */
@Import(PaymentObservations.class)
// snippet:start hybrid-payment-test
@SpringBootTest(classes = HybridApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class HybridPaymentTest extends AbstractPaymentTest {
    private static final String PAYMENT_PACKAGE = "io.github.rey5137.topolith.samples.payment.";
    private static final int PAYMENT_PORT = PaymentServiceContainers.freePort();

    private static Network network;
    private static KafkaContainer kafka;
    private static GenericContainer<?> paymentService;

    @Autowired
    ConfigurableApplicationContext context;

    @DynamicPropertySource
    static void paymentServiceUrl(DynamicPropertyRegistry registry) {
        if (paymentService == null) {
            network = Network.newNetwork();
            kafka = PaymentServiceContainers.kafka(network);
            kafka.start();
            paymentService = PaymentServiceContainers.paymentService(PAYMENT_PORT, network);
            paymentService.start();
        }
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("topolith.modules.payment.remote.url", () -> "http://localhost:" + PAYMENT_PORT);
    }
// snippet:end hybrid-payment-test

    @Override
    protected Mode paymentMode() {
        return Mode.EXTERNAL;
    }

    @AfterAll
    static void stopPaymentService() {
        if (paymentService != null) {
            paymentService.stop();
            paymentService = null;
        }
        if (kafka != null) {
            kafka.stop();
            kafka = null;
        }
        if (network != null) {
            network.close();
            network = null;
        }
    }

    @Test
    void ac_rep_30_external_mode_enables_call_recording() {
        assertEquals("true", environment.getProperty("topolith.test.record-calls"));
        assertEquals(Mode.EXTERNAL, paymentMode());
    }

    @AfterAll
    static void verifyRecordedCalls() throws Exception {
        java.nio.file.Path file = java.nio.file.Path.of(
                "target/topolith/calls/" + HybridPaymentTest.class.getName() + ".jsonl");
        assertTrue(!java.nio.file.Files.exists(file) || java.nio.file.Files.size(file) == 0, file.toString());
    }

    @Test
    void ac_test_07_fixed_url_reaches_the_payment_service_container() {
        assertTrue(paymentService.isRunning(), "payment-service container");
        assertEquals(PAYMENT_PORT, paymentService.getMappedPort(PaymentServiceContainers.PAYMENT_PORT));
        assertEquals("http://localhost:" + PAYMENT_PORT,
                environment.getProperty("topolith.modules.payment.remote.url"));
        assertEquals(200, PaymentServiceContainers.status(
                "http://localhost:" + PAYMENT_PORT + "/payment/.topolith/handshake"));
    }

    @Test
    void external_payment_leaves_no_payment_module_bean_in_the_host_context() {
        ConfigurableListableBeanFactory factory = context.getBeanFactory();
        for (String name : factory.getBeanDefinitionNames()) {
            Class<?> type = factory.getType(name, false);
            if (type != null) {
                assertTrue(!type.getName().startsWith(PAYMENT_PACKAGE)
                                || type.getName().startsWith(PAYMENT_PACKAGE + "api."),
                        "payment module bean '" + name + "' (" + type.getName() + ")");
            }
        }
        // The only payment-shaped bean is the contract client the framework builds from the descriptor.
        assertEquals(1, factory.getBeanNamesForType(io.github.rey5137.topolith.samples.payment.api.PaymentApi.class)
                .length);
        // The module JAR is not a test dependency, so even its classes are unloadable (D-67, D-69).
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("io.github.rey5137.topolith.samples.payment.PaymentConfiguration"));
    }
}
