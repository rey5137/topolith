package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import jakarta.servlet.DispatcherType;
import io.github.rey5137.topolith.spring.cloud.gateway.BuiltinFilterParityTest.Case;
import io.github.rey5137.topolith.spring.cloud.gateway.GatewaySecurityParityTest.State;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * External placement against internal (AC-AUD-20, AC-AUD-21, AC-AUD-11): a gateway host with module {@code order}
 * external, sending to a provider host that runs it internally and lists the audience at the same path (R-AUD-03).
 * The provider has no gateway and no loopback key.
 */
class ExternalPlacementParityTest {
    @TempDir Path root;

    @BeforeEach
    void descriptors() throws Exception { GatewayFixtures.descriptors(root); }

    /** Both hosts of an external placement. */
    private interface Hosts {
        void accept(AssertableWebApplicationContext gateway, AssertableWebApplicationContext provider) throws Exception;
    }

    record Snapshot(int status, String body, Map<String, List<String>> headers) { }

    static Stream<Case> cases() {
        var chosen = List.of("request-headers", "response-headers", "set-path", "rewrite-path", "request-body",
                "response-body", "status");
        return Stream.concat(BuiltinFilterParityTest.cases().filter(sample -> chosen.contains(sample.name())),
                Stream.of(new Case("provider-4xx", "provider-status", "/missing", List.of(), null, null, 404, null,
                                Map.of()),
                        new Case("provider-5xx", "provider-status", "/parity/retry", List.of(), null, null, 503, null,
                                Map.of())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void ac_aud_20_an_external_module_gives_the_observable_output_of_an_internal_one(Case sample) throws Exception {
        var internal = new Snapshot[1];
        internal(sample.filters(), false, context -> internal[0] = snapshot(context, sample));
        var external = new Snapshot[1];
        external(sample.filters(), false, (gateway, provider) -> external[0] = snapshot(gateway, sample));
        assertEquals(sample.status(), internal[0].status(), sample.name());
        if (sample.body() != null) { assertEquals(sample.body(), internal[0].body(), sample.name()); }
        assertEquals(internal[0], external[0], sample.name());
    }

    @Test
    void ac_aud_20_the_external_hop_sends_the_provider_authority_as_host() throws Exception {
        var seen = new String[4];
        internal(List.of(), false, context -> {
            seen[0] = send(port(context), at(port(context), "/api/mobile/order/parity/host")).body();
            seen[1] = "127.0.0.1:" + port(context);
        });
        external(List.of(), false, (gateway, provider) -> {
            seen[2] = send(port(gateway), at(port(gateway), "/api/mobile/order/parity/host")).body();
            seen[3] = "127.0.0.1:" + port(provider);
        });
        // D-162: the internal forward keeps the client's Host; the JDK RestClient sends the provider's authority.
        assertEquals(seen[1], seen[0]);
        assertEquals(seen[3], seen[2]);
    }

    @Test
    void ac_aud_21_security_and_both_server_observations_match_across_the_external_hop() throws Exception {
        var internal = new ArrayList<Outcome>();
        internal(List.of(), true, context -> {
            for (String denied : List.of("neither", "target", "gateway", "failure")) {
                internal.add(outcome(denied, port(context), context.getBean(State.class), null));
            }
        });
        var external = new ArrayList<Outcome>();
        external(List.of(), true, (gateway, provider) -> {
            for (String denied : List.of("neither", "target", "gateway", "failure")) {
                external.add(outcome(denied, port(gateway), gateway.getBean(State.class),
                        provider.getBean(State.class)));
            }
        });
        assertEquals(internal.stream().map(Outcome::result).toList(), external.stream().map(Outcome::result).toList());
        // The target hop is a servlet forward inside one host, a plain request at the provider.
        assertEquals(List.of(List.of(DispatcherType.FORWARD), List.of(DispatcherType.FORWARD), List.of(),
                List.of(DispatcherType.FORWARD)), internal.stream().map(Outcome::dispatches).toList());
        assertEquals(List.of(List.of(DispatcherType.REQUEST), List.of(DispatcherType.REQUEST), List.of(),
                List.of(DispatcherType.REQUEST)), external.stream().map(Outcome::dispatches).toList());
    }

    @Test
    void ac_aud_11_a_provider_listing_the_audience_at_another_path_is_not_found() throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            runner(loader, provider(List.of("topolith.audiences.mobile.path=/elsewhere"))).run(provider -> {
                assertNull(provider.getStartupFailure());
                runner(loader, gateway(provider, List.of())).run(gateway -> {
                    assertNull(gateway.getStartupFailure());
                    var response = send(port(gateway), at(port(gateway), "/api/mobile/order/parity"));
                    // The route sends to <remote.url>/mobile/order/..., which the provider does not serve.
                    assertEquals(404, response.statusCode());
                });
            });
        }
    }

    private record Outcome(Map<String, Object> result, List<DispatcherType> dispatches) { }

    private Outcome outcome(String denied, int port, State gateway, State provider) throws Exception {
        gateway.clear();
        if (provider != null) { provider.clear(); }
        var response = send(port, at(port, "/api/mobile/order" + (denied.equals("failure") ? "/fail" : "/items/7"))
                .header("X-Gateway", denied.equals("gateway") ? "deny" : "allow")
                .header("X-Target", denied.equals("target") ? "deny" : "allow"));
        int hops = denied.equals("gateway") ? 1 : 2;
        var target = provider != null ? provider : gateway;
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (count(gateway, provider) < hops && System.nanoTime() < deadline) { Thread.sleep(10); }
        List<String> filters = new ArrayList<>(gateway.filters);
        List<String> decisions = new ArrayList<>(gateway.decisions);
        List<String> observations = new ArrayList<>(gateway.observations.stream().map(Object::toString).toList());
        if (provider != null) {
            filters.addAll(provider.filters);
            decisions.addAll(provider.decisions);
            observations.addAll(provider.observations.stream().map(Object::toString).toList());
        }
        observations.sort(null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", response.statusCode());
        result.put("filters", filters);
        result.put("decisions", decisions);
        result.put("markers", gateway.gatewayMarkers);
        result.put("observations", observations);
        return new Outcome(result, List.copyOf(target.dispatches));
    }

    private static int count(State gateway, State provider) {
        return gateway.observations.size() + (provider == null ? 0 : provider.observations.size());
    }

    private Snapshot snapshot(AssertableWebApplicationContext context, Case sample) throws Exception {
        int port = port(context);
        var request = at(port, "/api/mobile/order" + sample.path()).header("X-Trace", "client")
                .header("X-Drop", "drop");
        if (sample.input() != null) {
            request.header("Content-Type", sample.contentType())
                    .POST(HttpRequest.BodyPublishers.ofString(sample.input()));
        }
        HttpResponse<String> response = send(port, request);
        Map<String, List<String>> headers = new LinkedHashMap<>();
        response.headers().map().forEach((key, values) -> {
            if (key.startsWith("x-") || key.equals("location") || key.equals("content-type")) {
                headers.put(key, values.stream().map(value -> normalize(value, port)).toList());
            }
        });
        return new Snapshot(response.statusCode(), normalize(response.body(), port), headers);
    }

    private static String normalize(String value, int port) {
        return value.replace(":" + port, ":{port}").replaceAll("\"timestamp\":\"[^\"]+\"", "\"timestamp\":\"{timestamp}\"");
    }

    private static String[] provider(List<String> extra) {
        var properties = new ArrayList<>(List.of("server.port=0", "spring.liquibase.enabled=false",
                "topolith.modules.user.mode=none", "topolith.modules.stock.mode=none",
                "topolith.modules.ledger.mode=none", "topolith.audiences.mobile.path=/mobile",
                "topolith.modules.order.mode=internal"));
        properties.addAll(extra);
        return properties.toArray(String[]::new);
    }

    private static String[] gateway(AssertableWebApplicationContext provider, List<String> filters) {
        var properties = new ArrayList<>(List.of(BuiltinFilterParityTest.properties(filters)));
        properties.add("topolith.modules.order.mode=external");
        properties.add("topolith.modules.order.remote.url=http://127.0.0.1:" + port(provider));
        return properties.toArray(String[]::new);
    }

    private WebApplicationContextRunner runner(ClassLoader loader, String[] properties, Class<?>... extra) {
        var configurations = new ArrayList<Class<?>>(List.of(GatewayHost.class,
                InternalTargetTest.FilterConfiguration.class, BuiltinFilterParityTest.Configuration.class));
        configurations.addAll(List.of(extra));
        return new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                .withClassLoader(loader).withUserConfiguration(configurations.toArray(Class<?>[]::new))
                .withPropertyValues(properties);
    }

    private void internal(List<String> filters, boolean security, ContextConsumer<AssertableWebApplicationContext> check)
            throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            var properties = new ArrayList<>(List.of(BuiltinFilterParityTest.properties(filters)));
            properties.add("topolith.modules.order.mode=internal");
            runner(loader, properties.toArray(String[]::new), extra(security)).run(context -> {
                assertNull(context.getStartupFailure());
                check.accept(context);
            });
        }
    }

    private void external(List<String> filters, boolean security, Hosts check) throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            runner(loader, provider(List.of()), extra(security)).run(provider -> {
                assertNull(provider.getStartupFailure());
                runner(loader, gateway(provider, filters), extra(security)).run(gateway -> {
                    assertNull(gateway.getStartupFailure());
                    check.accept(gateway, provider);
                });
            });
        }
    }

    private static Class<?>[] extra(boolean security) {
        return security ? new Class<?>[] {GatewaySecurityParityTest.Security.class} : new Class<?>[0];
    }
}
