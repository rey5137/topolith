package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.FaultSequences;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.Received;
import io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.Stub;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.order.OrderController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.http.server.PathContainer;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M9.5: the gateway routes of a started host (R-AUD-03). The mobile gateway at {@code /api/mobile} serves loopback
 * module order (its own audience routes at {@code /mobile/order}) and external module user; stock is none.
 */
@ExtendWith(OutputCaptureExtension.class)
class GatewayRoutesTest {
    private static final String USER = "topolith.modules.user.";
    private static final String FAULT = "topolith.modules.order.loopback.";

    @TempDir
    Path root;

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
    }

    @Test
    void ac_aud_11_a_loopback_route_replaces_the_client_prefix_with_the_source_prefix() throws Exception {
        serve(context -> {
            int port = port(context);
            HttpResponse<String> item = send(port, at(port, "/api/mobile/order/items/7?q=a%20b"));
            assertEquals(200, item.statusCode());
            assertEquals("order 7 q=a b at /mobile/order/items/7", item.body());
            HttpResponse<String> echo = send(port, at(port, "/api/mobile/order/echo").header("X-Trace", "t1")
                    .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("hi")));
            assertEquals(201, echo.statusCode());
            assertEquals("t1", echo.headers().firstValue("X-Echo").orElse(null));
            assertEquals("HI", echo.body());
        }, "topolith.modules.user.remote.url=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_11_a_route_strips_its_prefix_as_matched_and_keeps_the_rest_raw() throws Exception {
        serve(context -> {
            int port = port(context);
            for (String client : List.of("/api/mobile/%6Frder", "/api/mobile;v=1/order", "/api/mobile/order;x=2")) {
                HttpResponse<String> item = send(port, at(port, client + "/items/a%20b"));
                assertEquals(200, item.statusCode(), client);
                assertEquals("order a b q= at /mobile/order/items/a%20b", item.body(), client);
            }
        }, "topolith.modules.user.remote.url=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_11_the_prefix_is_removed_segment_by_segment() {
        PathContainer prefix = PathContainer.parsePath("/api/mobile/order");
        assertEquals("", HttpGatewayTarget.rest(PathContainer.parsePath("/api/mobile/order"), prefix));
        assertEquals("/", HttpGatewayTarget.rest(PathContainer.parsePath("/api/mobile/order/"), prefix));
        assertEquals("/a%2Fb;c=d", HttpGatewayTarget.rest(PathContainer.parsePath("/api/m%6Fbile;v=1/order/a%2Fb;c=d"),
                prefix));
        assertEquals("/other/x", HttpGatewayTarget.rest(PathContainer.parsePath("/other/x"), prefix));
        assertEquals("/x", HttpGatewayTarget.rest(PathContainer.parsePath("/x"), PathContainer.parsePath("")));
    }

    @Test
    void ac_aud_11_a_loopback_route_keeps_the_context_path_and_a_module_client_prefix() throws Exception {
        serve(context -> {
            int port = port(context);
            HttpResponse<String> item = send(port, at(port, "/ctx/orders/items/3"));
            assertEquals("order 3 q= at /ctx/mobile/order/items/3", item.body());
            assertEquals(404, send(port, at(port, "/ctx/api/mobile/order/items/3")).statusCode());
        }, "topolith.modules.user.remote.url=http://127.0.0.1:1", "server.servlet.context-path=/ctx",
                "topolith.audiences.mobile.gateway.modules.order.path=/orders");
    }

    @Test
    void ac_aud_11_a_loopback_route_fails_with_the_module_faults() throws Exception {
        String url = "topolith.modules.user.remote.url=http://127.0.0.1:1";
        serve(context -> assertFault(context, 502, false), url, FAULT + "fault.rate=1");
        serve(context -> assertFault(context, 503, false), url, FAULT + "fault.rate=1",
                FAULT + "fault.kind=unavailable");
        serve(context -> assertFault(context, 504, true), url, FAULT + "fault.rate=1", FAULT + "fault.kind=timeout",
                FAULT + "latency=50ms");
        serve(context -> {
            int port = port(context);
            long start = System.nanoTime();
            assertEquals(200, send(port, at(port, "/api/mobile/order/items/1")).statusCode());
            assertTrue((System.nanoTime() - start) / 1_000_000 >= 300, "waited the latency");
        }, url, FAULT + "latency=300ms");
    }

    @Test
    void ac_aud_11_a_loopback_route_draws_from_the_module_fault_sequence_the_test_listener_restarts()
            throws Exception {
        serve(context -> {
            int port = port(context);
            List<Integer> first = new ArrayList<>();
            List<Integer> second = new ArrayList<>();
            for (List<Integer> statuses : List.of(first, second)) {
                context.getBean(FaultSequences.class).restart();
                for (int i = 0; i < 12; i++) {
                    statuses.add(send(port, at(port, "/api/mobile/order/items/1")).statusCode());
                }
            }
            assertEquals(first, second);
            assertTrue(first.contains(200) && first.contains(502), first.toString());
        }, "topolith.modules.user.remote.url=http://127.0.0.1:1", FAULT + "fault.rate=0.5", FAULT + "fault.seed=7");
    }

    private static void assertFault(AssertableWebApplicationContext context, int status, boolean ran)
            throws Exception {
        int port = port(context);
        int before = OrderController.CALLS.get();
        assertEquals(status, send(port, at(port, "/api/mobile/order/items/1")).statusCode());
        assertEquals(ran ? before + 1 : before, OrderController.CALLS.get(), "the provider ran");
    }

    @Test
    void ac_aud_11_an_external_route_sends_to_the_fixed_url_and_relays_the_answer() throws Exception {
        try (Stub stub = new Stub(exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/moved")) {
                exchange.getResponseHeaders().add("Location", "/elsewhere");
                return 302;
            }
            return 200;
        })) {
            serve(context -> {
                int port = port(context);
                HttpResponse<String> answer = send(port, at(port, "/api/mobile/user/profile?x=1&y=%2F")
                        .header("X-Trace", "t2").POST(HttpRequest.BodyPublishers.ofString("body")));
                assertEquals(200, answer.statusCode());
                assertEquals("yes", answer.headers().firstValue("X-Stub").orElse(null));
                assertEquals("stub /base/mobile/user/profile", answer.body());
                assertEquals(new Received("POST", "/base/mobile/user/profile?x=1&y=%2F", "t2", "body"),
                        stub.received.get(0));
                HttpResponse<String> moved = send(port, at(port, "/api/mobile/user/moved"));
                assertEquals(302, moved.statusCode());
                assertEquals("/elsewhere", moved.headers().firstValue("Location").orElse(null));
                assertEquals(2, stub.received.size());
            }, USER + "remote.url=" + stub.url() + "/base/");
        }
    }

    @Test
    void ac_aud_11_an_external_route_uses_the_module_timeouts() throws Exception {
        try (Stub stub = new Stub(exchange -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 200;
        })) {
            serve(context -> {
                int port = port(context);
                long start = System.nanoTime();
                assertEquals(504, send(port, at(port, "/api/mobile/user/slow")).statusCode());
                assertTrue((System.nanoTime() - start) / 1_000_000 < 1800, "the read timeout applied");
            }, USER + "remote.url=" + stub.url(), USER + "remote.read-timeout=300ms");
        }
        serve(context -> assertEquals(502, send(port(context), at(port(context), "/api/mobile/user/x")).statusCode()),
                USER + "remote.url=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_11_an_external_route_resolves_a_service_id_through_load_balancer() throws Exception {
        try (Stub stub = new Stub(exchange -> 200)) {
            serve(context -> {
                int port = port(context);
                assertEquals("stub /mobile/user/profile", send(port, at(port, "/api/mobile/user/profile")).body());
                assertEquals("/mobile/user/profile", stub.received.get(0).uri());
            }, USER + "remote.service-id=user-service",
                    "spring.cloud.discovery.client.simple.instances.user-service[0].uri=" + stub.url());
        }
        serve(context -> assertEquals(503, send(port(context), at(port(context), "/api/mobile/user/x")).statusCode()),
                USER + "remote.service-id=absent-service");
    }

    @Test
    void ac_aud_11_a_none_module_is_logged_and_listed_but_has_no_route(CapturedOutput output) throws Exception {
        serve(context -> {
            int port = port(context);
            assertEquals(404, send(port, at(port, "/api/mobile/stock/x")).statusCode());
            assertTrue(output.getOut().contains("Gateway audience 'mobile' does not serve module 'stock' at "
                    + "/api/mobile/stock: the module's mode is none."), output.getOut());
            assertEquals(new GatewayRoute("mobile", "stock", Mode.NONE, "/api/mobile/stock", "/mobile/stock"),
                    context.getBean(GatewayTargets.class).routes().get(1));
            List<String> predicates = new ArrayList<>();
            context.getBean(TopolithGatewayRoutes.class).accept(new RouterFunctions.Visitor() {
                @Override
                public void route(RequestPredicate predicate, HandlerFunction<?> handler) {
                    predicates.add(predicate.toString());
                }

                @Override
                public void startNested(RequestPredicate predicate) {
                }

                @Override
                public void endNested(RequestPredicate predicate) {
                }

                @Override
                public void resources(java.util.function.Function<org.springframework.web.servlet.function
                        .ServerRequest, java.util.Optional<org.springframework.core.io.Resource>> lookup) {
                }

                @Override
                public void attributes(java.util.Map<String, Object> attributes) {
                }

                @Override
                public void unknown(org.springframework.web.servlet.function.RouterFunction<?> routerFunction) {
                }
            });
            assertEquals(2, predicates.size(), predicates.toString());
            assertTrue(predicates.stream().anyMatch(p -> p.contains("/api/mobile/order/**")), predicates.toString());
            assertTrue(predicates.stream().anyMatch(p -> p.contains("/api/mobile/user/**")), predicates.toString());
            assertFalse(predicates.stream().anyMatch(p -> p.contains("stock")), predicates.toString());
        }, USER + "remote.url=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_13_gateway_targets_take_no_contract_retry_or_breaker() throws Exception {
        try (Stub stub = new Stub(exchange -> 503)) {
            serve(context -> {
                int port = port(context);
                for (int i = 0; i < 8; i++) {
                    assertEquals(503, send(port, at(port, "/api/mobile/user/x")).statusCode());
                }
                assertEquals(8, stub.received.size(), "one provider call per request, none refused");
            }, USER + "remote.url=" + stub.url(), USER + "remote.retry.max-attempts=3",
                    USER + "remote.circuit-breaker.enabled=true",
                    USER + "remote.circuit-breaker.minimum-number-of-calls=2");
        }
    }

    private void serve(ContextConsumer<AssertableWebApplicationContext> check, String... properties)
            throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.order.mode=loopback", "topolith.modules.user.mode=external",
                            "topolith.modules.stock.mode=none", "topolith.modules.ledger.mode=none",
                            "topolith.audiences.mobile.path=/mobile", "topolith.audiences.mobile.gateway.enabled=true",
                            "topolith.audiences.mobile.gateway.path=/api/mobile")
                    .withPropertyValues(properties).run(context -> {
                        assertNull(context.getStartupFailure());
                        check.accept(context);
                    });
        }
    }
}
