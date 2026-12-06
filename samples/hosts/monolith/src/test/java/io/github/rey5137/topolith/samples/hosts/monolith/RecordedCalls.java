package io.github.rey5137.topolith.samples.hosts.monolith;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Gives the sample assertions the exact run identity, including an explicitly supplied non-Maven run id. */
final class RecordedCalls {
    static final String RUN_ID = System.getProperty("topolith.test.record-calls.run-id", UUID.randomUUID().toString());

    private RecordedCalls() { }

    static void verify(Environment environment, Class<?> testClass, boolean expectCalls) throws Exception {
        assertTrue(environment.getProperty("topolith.test.record-calls", Boolean.class, false));
        Path file = Path.of(environment.getProperty("topolith.test.record-calls.directory", "target/topolith/calls"))
                .resolve("runs").resolve(RUN_ID).resolve(testClass.getName() + ".jsonl");
        assertTrue(Files.isRegularFile(file), file.toString());
        var mapper = JsonMapper.builder().build();
        var rows = Files.readAllLines(file).stream().map(mapper::readTree).toList();
        assertTrue(rows.size() >= 2, file.toString());
        assertEquals("header", rows.getFirst().path("type").asString());
        assertEquals(2, rows.getFirst().path("format-version").asInt());
        assertEquals(RUN_ID, rows.getFirst().path("run-id").asString());
        assertEquals(testClass.getName(), rows.getFirst().path("test-class").asString());
        assertEquals("audit", rows.getLast().path("type").asString());
        assertEquals(expectCalls, rows.stream().anyMatch(row -> "call".equals(row.path("type").asString())));
        if (!expectCalls) {
            assertEquals(2, rows.size(), file.toString());
        } else {
            for (String method : new String[] {"ac_evt_17_payment_event_marks_user_order_paid",
                    "ac_test_05_user_route_charges_payment_when_user_is_internal"}) {
                String invocation = testClass.getName() + "#" + method;
                assertTrue(rows.stream().anyMatch(row -> "call".equals(row.path("type").asString())
                        && invocation.equals(row.path("test").asString())
                        && "user".equals(row.path("caller").asString())
                        && "payment".equals(row.path("callee").asString())
                        && "io.github.rey5137.topolith.samples.payment.api.PaymentApi"
                                .equals(row.path("contract").asString())
                        && "charge".equals(row.path("method").asString())
                        && row.path("count").asLong() > 0), invocation);
            }
        }
    }
}
