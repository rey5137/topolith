package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.caffeine.Bucket4jCaffeine;
import io.github.bucket4j.distributed.proxy.AsyncProxyManager;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import io.github.rey5137.topolith.spring.test.TopolithPlacementTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
import org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.Bucket4jFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.FilterDiscoverer;
import org.springframework.cloud.gateway.server.mvc.filter.LoadBalancerFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class BuiltinFilterParityTest extends TopolithPlacementTest {
    private static final String FILTERS = "topolith.audiences.mobile.gateway.modules.order.filters";
    private static final Map<String, Map<Mode, Snapshot>> SEEN = new LinkedHashMap<>();
    private static final Map<String, Set<String>> FAMILIES = Map.ofEntries(
            Map.entry("request-header", Set.of("addRequestHeader", "addRequestHeadersIfNotPresent",
                    "mapRequestHeader", "removeRequestHeader", "setRequestHeader")),
            Map.entry("response-header", Set.of("addResponseHeader", "dedupeResponseHeader", "removeResponseHeader",
                    "rewriteResponseHeader", "setResponseHeader")),
            Map.entry("parameter", Set.of("addRequestParameter", "removeRequestParameter", "rewriteRequestParameter")),
            Map.entry("path", Set.of("prefixPath", "rewritePath", "setPath", "stripContextPath", "stripPrefix")),
            Map.entry("request-body", Set.of("adaptCachedBody", "modifyRequestBody")),
            Map.entry("response-body", Set.of("modifyResponseBody", "removeJsonAttributesResponseBody")),
            Map.entry("redirect-status", Set.of("redirectTo", "setStatus")),
            Map.entry("limits", Set.of("requestHeaderSize", "requestSize")),
            Map.entry("location", Set.of("rewriteLocationResponseHeader")),
            Map.entry("retry", Set.of("retry")),
            Map.entry("circuit-breaker", Set.of("circuitBreaker", "fallbackHeaders")),
            Map.entry("rate-limiter", Set.of("rateLimit")),
            Map.entry("cache", Set.of("localResponseCache")),
            Map.entry("routing", Set.of("routeId", "uri", "requestHeaderToRequestUri", "lb")),
            Map.entry("host", Set.of("preserveHost", "preserveHostHeader", "setRequestHostHeader")));

    @TempDir Path root;

    BuiltinFilterParityTest() { super("order"); }

    @BeforeEach
    void descriptors() throws Exception { GatewayFixtures.descriptors(root); }

    record Case(String name, String family, String path, List<String> filters, String contentType, String input,
            int status, String body, Map<String, String> headers) {
        @Override public String toString() { return name; }
    }

    private static Case get(String name, String family, String path, int status, String body,
            Map<String, String> headers, String... filters) {
        return new Case(name, family, path, List.of(filters), null, null, status, body, headers);
    }

    static Stream<Case> cases() {
        return Stream.of(
                get("request-headers", "request-header", "/parity", 200, "payload",
                        Map.of("X-Seen-Trace", "set", "X-Seen-Added", "added", "X-Seen-Mapped", "client",
                                "X-Seen-Optional", "yes", "X-Seen-Drop", ""),
                        "MapRequestHeader=X-Trace, X-Mapped", "SetRequestHeader=X-Trace, set",
                        "AddRequestHeader=X-Added, added", "AddRequestHeadersIfNotPresent=X-Optional:yes",
                        "RemoveRequestHeader=X-Drop"),
                get("response-headers", "response-header", "/parity", 200, "payload",
                        Map.of("X-Duplicate", "a", "X-Rewrite", "rewritten", "X-Remove", ""),
                        "RemoveResponseHeader=X-Remove", "RewriteResponseHeader=X-Rewrite, replaced, rewritten",
                        "SetResponseHeader=X-Rewrite, replaced", "DedupeResponseHeader=X-Duplicate, RETAIN_UNIQUE",
                        "AddResponseHeader=X-Duplicate, a"),
                get("parameters", "parameter", "/parity?drop=1&keep=2", 200, "payload",
                        Map.of("X-Query", "keep=2&added=3"),
                        "RemoveRequestParameter=drop", "AddRequestParameter=added, 3"),
                get("set-path", "path", "/start", 200, "payload", Map.of("X-Path", "/mobile/order/parity"),
                        "SetPath=/parity"),
                get("rewrite-path", "path", "/start", 200, "payload", Map.of("X-Path", "/mobile/order/parity"),
                        "RewritePath=/api/mobile/order/start, /parity"),
                get("prefix-strip", "path", "/parity", 200, "payload", Map.of("X-Path", "/mobile/order/parity"),
                        "PrefixPath=/discard", "StripPrefix=1", "StripContextPath"),
                new Case("request-body", "request-body", "/parity", List.of("AdaptCachedBody", "WrapBody"),
                        "text/plain", "hello", 200, "hello wrapped", Map.of()),
                get("response-body", "response-body", "/parity", 200, "<payload>", Map.of(), "Angle"),
                get("json-body", "response-body", "/parity/json", 200, "{\"visible\":true}", Map.of(), "RemoveJson"),
                get("status", "redirect-status", "/parity", 202, "payload", Map.of(), "SetStatus=202"),
                get("redirect", "redirect-status", "/parity", 307, "",
                        Map.of("Location", "https://example.org/replaced"),
                        "RedirectTo=307, https://example.org/replaced"),
                get("header-limit", "limits", "/parity", 431,
                        errorBody(431, "Request Header Fields Too Large"), Map.of(), "RequestHeaderSize=1KB"),
                new Case("body-limit", "limits", "/parity", List.of("RequestSize=4B"), "text/plain", "too long",
                        413, errorBody(413, "Content Too Large"), Map.of()),
                get("location", "location", "/parity", 200, "payload",
                        Map.of("Location", "http://public.example/resource"), "RewriteLocation"),
                get("retry", "retry", "/parity/retry", 200, "3", Map.of(), "Retry=3"),
                get("circuit-breaker", "circuit-breaker", "/parity", 200, "payload", Map.of(),
                        "CircuitBreaker=parity", "FallbackHeaders"),
                get("rate-limiter", "rate-limiter", "/parity", 200, "payload",
                        Map.of("X-RateLimit-Remaining", "0"), "Limit"),
                get("cache", "cache", "/parity/count", 200, "1", Map.of(), "LocalResponseCache"),
                get("load-balancer", "routing", "/parity", 200, "payload", Map.of(), "Balance"),
                get("preserve-host", "host", "/parity/host", 200, "localhost:{port}", Map.of(),
                        "PreserveHostHeader"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void ac_aud_20_builtin_filter_families_have_equal_observable_output(Case sample) throws Exception {
        serve(sample.filters(), context -> {
            int port = port(context);
            var request = request(port, "/api/mobile/order" + sample.path())
                    .header("X-Trace", "client").header("X-Drop", "drop");
            if (sample.name().equals("header-limit")) { request.header("X-Large", "x".repeat(2048)); }
            if (sample.input() != null) {
                request.header("Content-Type", sample.contentType())
                        .POST(HttpRequest.BodyPublishers.ofString(sample.input()));
            }
            var response = send(port, request);
            assertEquals(sample.status(), response.statusCode(), sample.name());
            assertEquals(sample.body(), normalize(response.body(), port), sample.name());
            sample.headers().forEach((name, expected) -> assertEquals(expected,
                    normalize(String.join(",", response.headers().allValues(name)), port),
                    sample.name() + ": " + name));
            compare(sample.name(), response, port);
            if (sample.family().equals("circuit-breaker")) {
                var registry = context.getBean(io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry.class);
                assertEquals(1, registry.circuitBreaker("parity").getMetrics().getNumberOfSuccessfulCalls());
            }
            if (sample.family().equals("rate-limiter")) {
                var limited = send(port, request(port, "/api/mobile/order/parity"));
                assertEquals(429, limited.statusCode());
                compare("rate-limiter-rejected", limited, port);
            }
            if (sample.family().equals("cache")) {
                var cached = send(port, request(port, "/api/mobile/order/parity/count"));
                assertEquals("1", cached.body());
                compare("cache-hit", cached, port);
            }
        }, "spring.cloud.discovery.client.simple.instances.parity[0].uri=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_20_form_rewrite_pins_scg_equality_including_its_last_field_loss() throws Exception {
        for (boolean formFilter : List.of(true, false)) {
            serve(List.of("RewriteForm"), context -> {
                int port = port(context);
                var response = send(port, request(port, "/api/mobile/order/inspect?q=a")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("f=1")));
                assertEquals(200, response.statusCode());
                // SCG 5.1.0 FormFilter loses the final field after ModifyRequestBody in both placements.
                assertEquals(formFilter ? "POST /mobile/order/inspect?q=a trace=null params={q=[a]} body=&f="
                        : "POST /mobile/order/inspect?q=a trace=null params={f=[9], q=[a]} body=", response.body());
                compare("form-" + formFilter, response, port);
            }, "spring.cloud.gateway.server.webmvc.form-filter.enabled=" + formFilter);
        }
    }

    @Test
    void ac_aud_20_set_request_host_header_pins_the_documented_jdk_difference() throws Exception {
        serve(List.of("SetRequestHostHeader=custom.example"), context -> {
            int port = port(context);
            var response = send(port, request(port, "/api/mobile/order/parity/host"));
            assertEquals(200, response.statusCode());
            // D-162: JDK RestClient drops a custom Host; the internal servlet forward can retain it.
            assertEquals(placement() == Mode.INTERNAL ? "custom.example" : "localhost:" + port, response.body());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"Uri=http://127.0.0.1:1/elsewhere", "RequestHeaderToRequestUri=X-Url"})
    void ac_aud_20_target_selectors_fail_with_tl0058_internal_and_are_noops_over_http(String filter) throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            if (placement() == Mode.INTERNAL) {
                new WebApplicationContextRunner().withClassLoader(loader)
                        .withUserConfiguration(GatewayHost.class).withPropertyValues(properties(List.of(filter)))
                        .withPropertyValues("topolith.modules.order.mode=internal")
                        .run(context -> fails(context.getStartupFailure(), TopolithCode.TL0058, filter, "internal"));
            } else {
                serve(List.of(filter), context -> {
                    int port = port(context);
                    var response = send(port, request(port, "/api/mobile/order/parity")
                            .header("X-Url", "http://127.0.0.1:1/elsewhere"));
                    // Uri is also a no-op on HTTP routes: Topolith's declared target determines the hop (D-159).
                    assertEquals(200, response.statusCode());
                    assertEquals("payload", response.body());
                });
            }
        }
    }

    @Test
    void ac_aud_20_the_d155_discovery_audit_has_no_uncovered_builtin_family() throws Exception {
        serve(List.of(), context -> {
            var discoverer = context.getBean(org.springframework.cloud.gateway.server.mvc.filter
                    .FilterBeanFactoryDiscoverer.class);
            discoverer.discover();
            var defaults = new FilterDiscoverer();
            defaults.discover();
            Set<String> operations = new TreeSet<>();
            for (var source : List.of(discoverer.getOperations(), defaults.getOperations())) {
                source.forEach((name, methods) -> methods.forEach(method -> {
                    if (method.getMethod().getDeclaringClass().getProtectionDomain().getCodeSource().getLocation()
                            .equals(FilterDiscoverer.class.getProtectionDomain().getCodeSource().getLocation())) {
                        operations.add(name);
                    }
                }));
            }
            assertTrue(operations.size() > 30, "the D-155 discovery audit must find real built-ins");
            var uncovered = new TreeSet<>(operations);
            FAMILIES.values().forEach(uncovered::removeAll);
            assertEquals(Set.of(), uncovered, "unclassified SCG built-ins");
            var exercised = new TreeSet<>(cases().map(Case::family).toList());
            assertEquals(FAMILIES.keySet(), exercised, "each classified family needs an observable scenario");
        });
    }

    record Snapshot(int status, String body, Map<String, List<String>> headers) { }

    private static String normalize(String value, int port) {
        return value.replace(":" + port, ":{port}")
                .replaceAll("\"timestamp\":\"[^\"]+\"", "\"timestamp\":\"{timestamp}\"");
    }

    private static String errorBody(int status, String error) {
        return "{\"timestamp\":\"{timestamp}\",\"status\":" + status + ",\"error\":\"" + error
                + "\",\"path\":\"/api/mobile/order/parity\"}";
    }

    private static HttpRequest.Builder request(int port, String path) {
        return HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + path));
    }

    private void compare(String name, HttpResponse<String> response, int port) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        response.headers().map().forEach((key, values) -> {
            if (key.startsWith("x-") || key.equals("location") || key.equals("content-type")) {
                headers.put(key, values.stream().map(value -> normalize(value, port)).toList());
            }
        });
        var variants = SEEN.computeIfAbsent(name, ignored -> new EnumMap<>(Mode.class));
        variants.put(placement(), new Snapshot(response.statusCode(), normalize(response.body(), port), headers));
        if (variants.size() == 2) { assertEquals(variants.get(Mode.LOOPBACK), variants.get(Mode.INTERNAL), name); }
    }

    @AfterAll
    static void ac_aud_20_every_comparison_ran_in_both_placements() {
        assertEquals(cases().count() + 4, SEEN.size());
        SEEN.forEach((name, variants) -> assertEquals(Set.of(Mode.INTERNAL, Mode.LOOPBACK), variants.keySet(), name));
    }

    private static String[] properties(List<String> filters) {
        var properties = new ArrayList<>(List.of("server.port=0", "spring.liquibase.enabled=false",
                "topolith.modules.user.mode=none", "topolith.modules.stock.mode=none",
                "topolith.modules.ledger.mode=none",
                "topolith.audiences.mobile.path=/mobile", "topolith.audiences.mobile.gateway.enabled=true",
                "topolith.audiences.mobile.gateway.path=/api/mobile"));
        for (int i = 0; i < filters.size(); i++) { properties.add(FILTERS + "[" + i + "]=" + filters.get(i)); }
        return properties.toArray(String[]::new);
    }

    private void serve(List<String> filters, ContextConsumer<AssertableWebApplicationContext> check,
            String... extra) throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            withPlacement(new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class,
                            InternalTargetTest.FilterConfiguration.class, Configuration.class)
                    .withPropertyValues(properties(filters)).withPropertyValues(extra)).run(context -> {
                        assertNull(context.getStartupFailure());
                        check.accept(context);
                    });
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class Configuration {
        @Bean
        SimpleFilterSupplier parityFilters() { return new SimpleFilterSupplier(Filters.class); }

        @Bean
        AsyncProxyManager<String> buckets() {
            return Bucket4jCaffeine.<String>builderFor(Caffeine.newBuilder()).build().asAsync();
        }
    }

    public static class Filters {
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> balance() {
            return LoadBalancerFilterFunctions.lb("parity");
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> rewriteLocation() {
            return (request, next) -> AfterFilterFunctions.rewriteLocationResponseHeader(config -> config
                    .setStripVersion("ALWAYS_STRIP").setHostValue("public.example"))
                    .apply(request, next.handle(request));
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> limit() {
            return Bucket4jFilterFunctions.rateLimit(1, Duration.ofHours(1), request -> "parity");
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> removeJson() {
            return (request, next) -> AfterFilterFunctions.removeJsonAttributesResponseBody(List.of("secret"), true)
                    .apply(request, next.handle(request));
        }
    }
}
