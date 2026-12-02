package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import static org.junit.jupiter.api.Assertions.*;

class EventContextTest {
    static class Carrier implements ContextCarrier {
        String value;
        boolean fail;
        @Override public String name() { return "request"; }
        @Override public String current() { return value; }
        @Override public Scope open(String next) {
            if (fail) { throw new IllegalStateException("rejected"); }
            String previous = value;
            value = next;
            return () -> value = previous;
        }
    }

    static class Tenant implements TenantContext {
        String value;
        Request request;
        @Override public String current() { return value; }
        @Override public Scope open(Request next) {
            request = next;
            String previous = value;
            value = next.tenant();
            return () -> value = previous;
        }
    }

    private ContextPropagation propagation(Tenant tenant, Carrier carrier) {
        var beans = new DefaultListableBeanFactory();
        if (tenant != null) { beans.registerSingleton("tenant", tenant); }
        return new ContextPropagation(List.of("trace"), tenant == null ? 0 : 1, true,
                beans.getBeanProvider(TenantContext.class), carrier == null ? List.of() : List.of(carrier));
    }

    @Test
    void ac_evt_32_restores_d90_context_and_clears_absent_values_then_restores_consumer_thread() throws Exception {
        var tenant = new Tenant();
        tenant.value = "consumer";
        var carrier = new Carrier();
        carrier.value = "consumer";
        MDC.put("trace", "consumer");
        try {
            var context = propagation(tenant, carrier);
            try (var ignored = EventContext.open(context, Map.of("topolith-mdc-TRACE", "request%20trace",
                    "Topolith-Tenant", "tenant%2Fone", "Topolith-Context-request", "request%20one"), "listener")) {
                assertEquals("request trace", MDC.get("trace"));
                assertEquals("tenant/one", tenant.current());
                assertEquals("listener", tenant.request.moduleId());
                assertNull(tenant.request.principal());
                assertEquals("request one", carrier.current());
                try (var empty = EventContext.open(context, Map.of(), "second")) {
                    assertNull(MDC.get("trace"));
                    assertNull(tenant.current());
                    assertNull(carrier.current());
                }
                assertEquals("request trace", MDC.get("trace"));
            }
            assertEquals("consumer", MDC.get("trace"));
            assertEquals("consumer", tenant.current());
            assertEquals("consumer", carrier.current());
            assertNull(EventContext.module());
        } finally { MDC.remove("trace"); }
    }

    @Test
    void ac_evt_32_failed_open_restores_every_previously_opened_scope_without_logging_values() {
        var tenant = new Tenant();
        tenant.value = "consumer";
        var carrier = new Carrier();
        carrier.fail = true;
        MDC.put("trace", "consumer");
        try {
            assertThrows(IllegalStateException.class, () -> EventContext.open(propagation(tenant, carrier),
                    Map.of("Topolith-Mdc-trace", "incoming", "Topolith-Tenant", "incoming"), "listener"));
            assertEquals("consumer", MDC.get("trace"));
            assertEquals("consumer", tenant.current());
            assertNull(EventContext.module());
        } finally { MDC.remove("trace"); }
    }

    @Test
    void ac_evt_32_bad_encoding_and_missing_tenant_provider_restore_consumer_context() {
        MDC.put("trace", "consumer");
        try {
            var context = propagation(null, null);
            assertThrows(IllegalArgumentException.class,
                    () -> EventContext.open(context, Map.of("Topolith-Mdc-trace", "%ZZ"), "listener"));
            assertEquals("consumer", MDC.get("trace"));
            var failure = assertThrows(TopolithException.class, () -> EventContext.open(context,
                    Map.of("Topolith-Tenant", "private-value"), "listener"));
            assertTrue(failure.getMessage().startsWith("TL0039"));
            assertFalse(failure.getMessage().contains("private-value"));
            assertEquals("consumer", MDC.get("trace"));
            assertNull(EventContext.module());
        } finally { MDC.remove("trace"); }
    }
}
