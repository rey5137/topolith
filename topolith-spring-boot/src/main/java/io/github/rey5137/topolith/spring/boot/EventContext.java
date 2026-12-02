package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.MDC;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

/** The non-HTTP provider half of D-90. Every scope restores the consumer thread, including failed deliveries. */
final class EventContext {
    private static final ThreadLocal<String> MODULE = new ThreadLocal<>();

    private EventContext() { }

    static String module() { return MODULE.get(); }

    static AutoCloseable open(ContextPropagation propagation, Map<String, String> headers, String module) {
        var previous = new LinkedHashMap<String, String>();
        var scopes = new ArrayList<AutoCloseable>();
        String previousModule = MODULE.get();
        MODULE.set(module);
        scopes.add(() -> {
            if (previousModule == null) { MODULE.remove(); } else { MODULE.set(previousModule); }
        });
        try {
            if (propagation != null) {
                scopes.add(() -> previous.forEach((key, value) -> {
                    if (value == null) { MDC.remove(key); } else { MDC.put(key, value); }
                }));
                for (String key : propagation.keys()) {
                    previous.put(key, MDC.get(key));
                    String value = header(headers, ContextPropagation.MDC_PREFIX + key);
                    if (value == null) { MDC.remove(key); } else { MDC.put(key, value); }
                }
                String tenant = header(headers, ContextPropagation.TENANT_HEADER);
                TenantContext tenants = propagation.tenantContext();
                if (tenant != null && tenants == null) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0039,
                            "Inbound event has a tenant but no TenantContext.", "Provide a TenantContext bean."));
                }
                if (tenants != null) {
                    scopes.add(tenants.open(TenantContext.Request.of(tenant, null, module)));
                }
                for (var entry : propagation.carriers().entrySet()) {
                    String name = ContextPropagation.CARRIER_PREFIX + entry.getKey();
                    scopes.add(entry.getValue().open(header(headers, name)));
                }
            }
        } catch (RuntimeException | Error failure) {
            close(scopes, failure);
            throw failure;
        }
        return () -> close(scopes, null);
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.entrySet().stream().filter(entry -> name.equalsIgnoreCase(entry.getKey()))
                .map(entry -> ContextPropagation.decode(entry.getValue())).findFirst().orElse(null);
    }

    private static void close(List<AutoCloseable> scopes, Throwable failure) {
        Throwable problem = failure;
        for (int index = scopes.size() - 1; index >= 0; index--) {
            try { scopes.get(index).close(); }
            catch (Exception | Error exception) {
                if (problem == null) { problem = exception; } else { problem.addSuppressed(exception); }
            }
        }
        if (failure == null && problem != null) {
            if (problem instanceof RuntimeException runtime) { throw runtime; }
            if (problem instanceof Error error) { throw error; }
            throw new IllegalStateException("Cannot restore event context", problem);
        }
    }
}
