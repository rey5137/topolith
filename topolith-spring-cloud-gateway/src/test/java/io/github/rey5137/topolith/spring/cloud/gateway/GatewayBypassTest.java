package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.Stub;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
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
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real servlet dispatches through the source-path gate (R-AUD-06). */
@ExtendWith(OutputCaptureExtension.class)
class GatewayBypassTest {
    private static final String GATEWAY = "topolith.audiences.mobile.gateway.";
    private static final List<HttpHeaders> RETAINED_HEADERS = new CopyOnWriteArrayList<>();
    private static final List<String> SEEN = new CopyOnWriteArrayList<>();
    private static final List<String> SECURITY_SEEN = new CopyOnWriteArrayList<>();

    @TempDir
    Path root;

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
        SEEN.clear();
        RETAINED_HEADERS.clear();
        SECURITY_SEEN.clear();
    }

    @Test
    void ac_aud_22_direct_source_requests_are_404_in_both_placements() throws Exception {
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                for (String source : List.of("/mobile/order", "/mobile/order/", "/mobile/order/items/7",
                        "/m%6Fbile/order/items/7", "/mobile;v=1/order;x=2/items/7")) {
                    assertEquals(404, send(port, at(port, source)).statusCode(), source);
                    assertEquals(404, send(port, at(port, source)
                            .header(GatewayBypass.HEADER, "client-value")).statusCode(), source);
                }
                assertFalse(SEEN.stream().anyMatch(path -> path.contains("/items/7")));
            });
        }
    }

    @Test
    void ac_aud_22_internal_forward_and_keyed_loopback_succeed_repeatedly() throws Exception {
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                for (int attempt = 0; attempt < 2; attempt++) {
                    var response = send(port, at(port, "/api/mobile/order/items/7"));
                    assertEquals(200, response.statusCode());
                    assertEquals("order 7 q= at /mobile/order/items/7", response.body());
                }
                assertTrue(SEEN.contains("/mobile/order/items/7"));
            });
        }
    }

    @Test
    void ac_aud_22_a_servlet_path_leaves_gateway_routes_and_the_gate_working_in_both_placements() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                var response = send(port, at(port, "/api/gw/mobile/order/items/7"));
                assertEquals(200, response.statusCode(), mode + response.body());
                bodies.add(response.body());
                assertTrue(SEEN.stream().anyMatch(path -> path.endsWith("/mobile/order/items/7")), SEEN.toString());
                assertEquals(404, send(port, at(port, "/api/mobile/order/items/7")).statusCode());
                assertEquals(404, send(port, at(port, "/api/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, "client-value")).statusCode());
                assertEquals(200, send(port, at(port, "/api/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, key(context))).statusCode());
            }, "spring.mvc.servlet.path=/api", GATEWAY + "path=/gw/mobile");
        }
        assertEquals(2, bodies.size());
        assertEquals(bodies.get(0), bodies.get(1));
    }

    @Test
    void ac_aud_22_a_filter_rewritten_path_under_a_servlet_path_is_the_same_in_both_placements() throws Exception {
        for (String rewritten : List.of("/items/9", "/api/items/9")) {
            List<String> bodies = new CopyOnWriteArrayList<>();
            for (String mode : List.of("internal", "loopback")) {
                serve(mode, context -> {
                    int port = port(context);
                    var response = send(port, at(port, "/api/gw/mobile/order/items/7"));
                    assertEquals(200, response.statusCode(), rewritten);
                    bodies.add(response.body());
                    assertTrue(response.body().contains("order 9"), response.body());
                }, "spring.mvc.servlet.path=/api", GATEWAY + "path=/gw/mobile",
                        GATEWAY + "filters[0]=SetPath=" + rewritten);
            }
            assertEquals(bodies.get(0), bodies.get(1), rewritten);
        }
    }

    @Test
    void ac_aud_22_client_headers_are_hidden_from_scg_and_the_target() throws Exception {
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                RETAINED_HEADERS.clear();
                var response = send(port, at(port, "/api/mobile/order/items/7")
                        .header("x-topolith-loopback-key", "123").header(GatewayBypass.HEADER, "456"));
                assertEquals(200, response.statusCode());
                assertEquals("absent", response.headers().firstValue("X-Client-Key").orElse(null));
                var current = send(port, at(port, "/api/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, key(context)));
                assertEquals(200, current.statusCode());
                assertEquals("absent", current.headers().firstValue("X-Client-Key").orElse(null));
                assertFalse(RETAINED_HEADERS.isEmpty());
                RETAINED_HEADERS.forEach(headers -> assertFalse(headers.containsHeader(GatewayBypass.HEADER)));
            }, GATEWAY + "filters[0]=KeyVisibility");
        }
    }

    @Test
    void ac_aud_22_current_key_allows_a_source_request_and_is_not_exposed(CapturedOutput output) throws Exception {
        serve("loopback", context -> {
            int port = port(context);
            String key = key(context);
            var response = send(port, at(port, "/mobile/order/items/7").header(GatewayBypass.HEADER, key));
            assertEquals(200, response.statusCode());
            for (String guess : List.of(key.substring(0, key.length() - 1), key + "x",
                    "!" + key.substring(1), key.substring(0, key.length() - 1) + "!")) {
                assertEquals(404, send(port, at(port, "/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, guess)).statusCode());
            }
            assertFalse(response.body().contains(key));
            assertFalse(response.headers().toString().contains(key));
            assertFalse(output.getAll().contains(key));
        });
    }

    @Test
    void ac_aud_22_a_new_start_rejects_the_previous_starts_key() throws Exception {
        AtomicReference<String> previous = new AtomicReference<>();
        serve("loopback", context -> previous.set(key(context)));
        serve("loopback", context -> {
            String current = key(context);
            assertFalse(current.equals(previous.get()), "a context start must generate a fresh key");
            int port = port(context);
            assertEquals(404, send(port, at(port, "/mobile/order/items/7")
                    .header(GatewayBypass.HEADER, previous.get())).statusCode());
            assertEquals(200, send(port, at(port, "/mobile/order/items/7")
                    .header(GatewayBypass.HEADER, current)).statusCode());
        });
    }

    @Test
    void ac_aud_22_denied_source_requests_use_the_hosts_normal_error_body() throws Exception {
        serve("loopback", context -> {
            int port = port(context);
            var mapper = JsonMapper.builder().build();
            var missing = send(port, at(port, "/nonexistent"));
            var denied = send(port, at(port, "/mobile/order/items/7"));
            assertEquals(404, missing.statusCode());
            assertEquals(404, denied.statusCode());
            assertEquals(missing.headers().firstValue("Content-Type"), denied.headers().firstValue("Content-Type"));
            var missingBody = mapper.readTree(missing.body());
            var deniedBody = mapper.readTree(denied.body());
            assertEquals(404, deniedBody.path("status").asInt());
            assertEquals(missingBody.propertyNames(), deniedBody.propertyNames());
            assertEquals(missingBody.path("error"), deniedBody.path("error"));
            assertEquals("/mobile/order/items/7", deniedBody.path("path").asText());
        });
    }

    @Test
    void ac_aud_22_the_gate_strips_the_key_and_rejects_sources_before_boots_security_proxy() throws Exception {
        serve("loopback", context -> {
            assertEquals(-100, context.getBean(DelegatingFilterProxyRegistrationBean.class).getOrder());
            int port = port(context);
            assertEquals(200, send(port, at(port, "/api/mobile/order/items/7")
                    .header(GatewayBypass.HEADER, "client-key")).statusCode());
            assertEquals(List.of("REQUEST:/api/mobile/order/items/7", "REQUEST:/mobile/order/items/7"), SECURITY_SEEN);
            SECURITY_SEEN.clear();
            assertEquals(404, send(port, at(port, "/mobile/order/items/7")).statusCode());
            assertEquals(List.of("ERROR:/error"), SECURITY_SEEN,
                    "the denied source never reaches the security chain; only its error page does");
        }, new Class<?>[] {SecurityConfiguration.class});
    }

    @Test
    void ac_aud_22_a_failed_loopback_hides_the_live_key_from_error_security_and_the_error_page() throws Exception {
        serve("loopback", context -> {
            int port = port(context);
            var response = send(port, at(port, "/api/mobile/order/fail"));
            assertEquals(500, response.statusCode());
            assertEquals("error key absent", response.body());
            assertEquals(List.of("REQUEST:/api/mobile/order/fail", "REQUEST:/mobile/order/fail", "ERROR:/error"),
                    SECURITY_SEEN);
        }, new Class<?>[] {SecurityConfiguration.class, KeyErrorPage.class});
    }

    @Test
    void ac_aud_22_async_dispatch_hides_the_key_without_rechecking_the_source_gate() throws Exception {
        serve("loopback", context -> {
            int port = port(context);
            for (String key : List.of("client-key", key(context))) {
                SECURITY_SEEN.clear();
                var response = send(port, at(port, "/async/start").header(GatewayBypass.HEADER, key));
                assertEquals(200, response.statusCode());
                assertEquals("async key absent", response.body());
                assertEquals(List.of("REQUEST:/async/start", "ASYNC:/mobile/order/async-end"), SECURITY_SEEN);
            }
        }, new Class<?>[] {SecurityConfiguration.class, AsyncConfiguration.class});
    }

    @Test
    void ac_aud_22_the_gate_matches_source_paths_with_a_servlet_context_path() throws Exception {
        serve("loopback", context -> {
            int port = port(context);
            assertEquals(404, send(port, at(port, "/host/mobile/order/items/7")).statusCode());
            assertEquals(200, send(port, at(port, "/host/api/mobile/order/items/7")).statusCode());
        }, "server.servlet.context-path=/host");
    }

    @Test
    void ac_aud_23_a_serving_host_without_a_gateway_accepts_direct_requests() throws Exception {
        serve("internal", context -> {
            int port = port(context);
            assertEquals(200, send(port, at(port, "/mobile/order/items/7")).statusCode());
            assertFalse(context.containsBean("topolithGatewayBypass"));
            assertFalse(context.getServletContext().getFilterRegistrations().containsKey("topolithGatewayBypass"));
        }, GATEWAY + "enabled=false");
    }

    @Test
    void ac_aud_22_none_modules_install_no_gate_or_source_routes() throws Exception {
        serve("none", context -> {
            var registration = context.getBean(GatewayBypass.Registration.class);
            assertNull(registration.filter());
            assertFalse(context.getServletContext().getFilterRegistrations().containsKey("topolithGatewayBypass"));
            int port = port(context);
            assertEquals(404, send(port, at(port, "/mobile/order/items/7")).statusCode());
            assertEquals(404, send(port, at(port, "/api/mobile/order/items/7")).statusCode());
        });
    }

    @Test
    void ac_aud_23_an_external_provider_validates_the_clients_authorization_without_the_key() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> leaked = new AtomicReference<>();
        try (Stub provider = new Stub(exchange -> {
            String token = exchange.getRequestHeaders().getFirst("Authorization");
            authorization.set(token);
            leaked.set(exchange.getRequestHeaders().getFirst(GatewayBypass.HEADER));
            return "Bearer client-token".equals(token) ? 200 : 401;
        })) {
            serve("none", context -> {
                int port = port(context);
                assertEquals(401, send(port, at(port, "/api/mobile/user/items/7")).statusCode());
                assertEquals(200, send(port, at(port, "/api/mobile/user/items/7")
                        .header("Authorization", "Bearer client-token")
                        .header(GatewayBypass.HEADER, "123")).statusCode());
                assertEquals("Bearer client-token", authorization.get());
                assertNull(leaked.get());
                assertEquals("/mobile/user/items/7", provider.received.getLast().uri());
            }, "topolith.modules.user.mode=external", "topolith.modules.user.remote.url=" + provider.url());
        }
    }

    private static String key(AssertableWebApplicationContext context) {
        var registration = context.getBean(GatewayBypass.Registration.class);
        GatewayBypass bypass = registration.filter();
        assertNotNull(bypass);
        HttpHeaders headers = new HttpHeaders();
        bypass.authorize(headers);
        return headers.getFirst(GatewayBypass.HEADER);
    }

    @Configuration(proxyBeanMethods = false)
    static class CaptureConfiguration {
        @Bean
        SimpleFilterSupplier bypassTestFilters() {
            return new SimpleFilterSupplier(TestFilters.class);
        }

        @Bean
        @Order(Ordered.LOWEST_PRECEDENCE)
        HttpHeadersFilter.RequestHttpHeadersFilter retainHopHeaders() {
            return (headers, request) -> {
                RETAINED_HEADERS.add(headers);
                return headers;
            };
        }

        @Bean
        FilterRegistrationBean<Filter> keyCapture() {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>((request, response, chain) -> {
                HttpServletRequest http = (HttpServletRequest) request;
                assertKeyAbsent(http);
                SEEN.add(http.getRequestURI());
                chain.doFilter(request, response);
            });
            registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.FORWARD,
                    DispatcherType.ERROR, DispatcherType.ASYNC);
            registration.setOrder(0);
            return registration;
        }
    }

    private static void assertKeyAbsent(HttpServletRequest request) {
        assertNull(request.getHeader(GatewayBypass.HEADER));
        assertFalse(request.getHeaders(GatewayBypass.HEADER).hasMoreElements());
        assertFalse(Collections.list(request.getHeaderNames()).stream()
                .anyMatch(GatewayBypass.HEADER::equalsIgnoreCase));
        assertEquals(-1, request.getIntHeader(GatewayBypass.HEADER));
        assertEquals(-1, request.getDateHeader(GatewayBypass.HEADER));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class SecurityConfiguration {
        @Bean
        FilterRegistrationBean<Filter> aaaEarlyFilter() {
            var registration = new FilterRegistrationBean<Filter>((request, response, chain) ->
                    chain.doFilter(request, response));
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }

        @Bean
        DelegatingFilterProxyRegistrationBean securityFilter() {
            var registration = new DelegatingFilterProxyRegistrationBean("springSecurityFilterChain");
            registration.setOrder(-100);
            registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR, DispatcherType.ASYNC);
            return registration;
        }

        @Bean
        SecurityFilterChain securityChain(HttpSecurity http) throws Exception {
            Filter capture = (request, response, chain) -> {
                HttpServletRequest servlet = (HttpServletRequest) request;
                assertKeyAbsent(servlet);
                SECURITY_SEEN.add(servlet.getDispatcherType() + ":" + servlet.getRequestURI());
                chain.doFilter(request, response);
            };
            return http.csrf(csrf -> csrf.disable()).requestCache(cache -> cache.disable())
                    .addFilterBefore(capture, AuthorizationFilter.class)
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
        }
    }

    @RestController
    static class KeyErrorPage implements ErrorController {
        @RequestMapping("/error")
        ResponseEntity<String> error(HttpServletRequest request) {
            assertEquals(DispatcherType.ERROR, request.getDispatcherType());
            assertKeyAbsent(request);
            return ResponseEntity.status((int) request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE))
                    .body("error key absent");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RenamedDispatcher {
        /** Boot registers its dispatcher under a fixed name; the host renames the registration. */
        @Bean
        static org.springframework.beans.factory.config.BeanPostProcessor renameDispatcher() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof org.springframework.boot.webmvc.autoconfigure.DispatcherServletRegistrationBean
                            registration) {
                        registration.setName("renamedDispatcher");
                    }
                    return bean;
                }
            };
        }
    }

    @Test
    void ac_aud_22_a_renamed_dispatcher_servlet_keeps_the_gate_at_the_root_and_under_a_servlet_path() throws Exception {
        for (String servletPath : List.of("", "/api")) {
            serve("internal", context -> {
                int port = port(context);
                assertEquals("renamedDispatcher", context.getBean(
                        org.springframework.boot.webmvc.autoconfigure.DispatcherServletRegistrationBean.class)
                        .getServletName());
                assertEquals(404, send(port, at(port, servletPath + "/mobile/order/items/7")).statusCode(),
                        servletPath);
                assertEquals(404, send(port, at(port, servletPath + "/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, "client-value")).statusCode());
                assertEquals(200, send(port, at(port, servletPath + "/mobile/order/items/7")
                        .header(GatewayBypass.HEADER, key(context))).statusCode());
            }, new Class<?>[] {RenamedDispatcher.class},
                    servletPath.isEmpty() ? new String[0] : new String[] {"spring.mvc.servlet.path=" + servletPath});
        }
    }

    @Test
    void ac_aud_22_a_path_already_parsed_on_the_request_is_kept_and_a_path_parsed_here_is_cleared() throws Exception {
        var gate = new GatewayBypass(List.of(new GatewayRoute("mobile", "order", Mode.INTERNAL, "/api/mobile/order",
                "/mobile/order")));
        var parsed = new org.springframework.mock.web.MockHttpServletRequest("GET", "/mobile/order/x");
        var path = org.springframework.web.util.ServletRequestPathUtils.parseAndCache(parsed);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        gate.doFilter(parsed, response, (request, answer) -> {
            throw new AssertionError("the gate rejects a source path without the key");
        });
        assertEquals(404, response.getStatus());
        assertSame(path, org.springframework.web.util.ServletRequestPathUtils.getParsedRequestPath(parsed));
        var fresh = new org.springframework.mock.web.MockHttpServletRequest("GET", "/elsewhere");
        gate.doFilter(fresh, new org.springframework.mock.web.MockHttpServletResponse(), (request, answer) -> { });
        assertFalse(org.springframework.web.util.ServletRequestPathUtils.hasParsedRequestPath(fresh));
    }

    @Configuration(proxyBeanMethods = false)
    static class LegacyConfiguration {
        @Bean
        ServletRegistrationBean<HttpServlet> legacyServlet() {
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response)
                        throws java.io.IOException {
                    response.getWriter().write("legacy " + request.getRequestURI());
                }
            }, "/legacy/*");
        }
    }

    @Test
    void ac_aud_22_another_servlets_path_that_looks_like_a_source_path_is_not_gated() throws Exception {
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                var response = send(port, at(port, "/legacy/mobile/order/items/7"));
                assertEquals(200, response.statusCode(), mode);
                assertEquals("legacy /legacy/mobile/order/items/7", response.body());
                assertEquals(404, send(port, at(port, "/mobile/order/items/7")).statusCode());
            }, new Class<?>[] {LegacyConfiguration.class});
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AsyncConfiguration {
        @Bean
        ServletRegistrationBean<HttpServlet> asyncServlet() {
            var registration = new ServletRegistrationBean<HttpServlet>(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response)
                        throws java.io.IOException {
                    assertKeyAbsent(request);
                    if (request.getDispatcherType() == DispatcherType.REQUEST) {
                        request.startAsync().dispatch("/mobile/order/async-end");
                    } else {
                        assertEquals(DispatcherType.ASYNC, request.getDispatcherType());
                        response.getWriter().write("async key absent");
                    }
                }
            }, "/async/start", "/mobile/order/async-end");
            registration.setAsyncSupported(true);
            return registration;
        }
    }

    public static class TestFilters {
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> keyVisibility() {
            return (request, next) -> {
                assertKeyAbsent(request);
                var response = next.handle(request);
                assertKeyAbsent(request);
                response.headers().set("X-Client-Key", "absent");
                return response;
            };
        }

        private static void assertKeyAbsent(ServerRequest request) {
            assertNull(request.headers().firstHeader(GatewayBypass.HEADER));
            assertTrue(request.headers().header(GatewayBypass.HEADER).isEmpty());
            assertTrue(request.headers().asHttpHeaders().headerNames().stream()
                    .noneMatch(GatewayBypass.HEADER::equalsIgnoreCase));
        }
    }

    private void serve(String mode, ContextConsumer<AssertableWebApplicationContext> check, String... properties)
            throws Exception {
        serve(mode, check, new Class<?>[0], properties);
    }

    private void serve(String mode, ContextConsumer<AssertableWebApplicationContext> check,
            Class<?>[] configurations, String... properties) throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class, CaptureConfiguration.class)
                    .withUserConfiguration(configurations)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.order.mode=" + mode, "topolith.modules.user.mode=none",
                            "topolith.modules.stock.mode=none", "topolith.modules.ledger.mode=none",
                            "topolith.audiences.mobile.path=/mobile", GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile")
                    .withPropertyValues(properties).run(context -> {
                        assertNull(context.getStartupFailure());
                        check.accept(context);
                    });
        }
    }
}
