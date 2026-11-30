package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

import jakarta.servlet.http.MappingMatch;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.AudienceRequestMatcher;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletMapping;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M9 gate: host routes under a served client prefix (AC-AUD-29, D-168), the gateway request matcher (AC-AUD-30, D-169). */
class GatewayShadowTest {
    private static final String MOBILE = "topolith.audiences.mobile.";
    private static final String GATEWAY = MOBILE + "gateway.";
    private static final String MATCHER = "topolithAudienceGatewayRequestMatcher.mobile";
    /** order internal, user external, stock and ledger none; mobile (gateway at /api/mobile) and partner listed. */
    private static final String[] TOPOLOGY = {"spring.liquibase.enabled=false",
            "topolith.modules.order.mode=internal", "topolith.modules.user.mode=external",
            "topolith.modules.user.remote.url=http://127.0.0.1:1", "topolith.modules.stock.mode=none",
            "topolith.modules.ledger.mode=none", MOBILE + "path=/mobile", "topolith.audiences.partner.path=/partner",
            GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile"};
    private static final String MOVED = GATEWAY + "modules.user.path=/u";

    @TempDir
    Path root;

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
    }

    @RestController
    static class HostUnderPrefix {
        @GetMapping("/api/mobile/order/x")
        String under() {
            return "x";
        }
    }

    @RestController
    static class HostOutside {
        @GetMapping("/elsewhere/x")
        String outside() {
            return "x";
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class HostFunction {
        @Bean
        RouterFunction<ServerResponse> hostRoutes() {
            return RouterFunctions.route().nest(request -> true, nested -> nested.GET("/u/ping",
                    request -> ServerResponse.ok().build())).build();
        }
    }

    @Test
    void ac_aud_29_a_host_request_mapping_under_a_client_prefix_fails() throws Exception {
        started(HostUnderPrefix.class, new String[0], context -> {
            GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0053, "request mapping "
                    + "/api/mobile/order/x", HostUnderPrefix.class.getName(), "gateway client prefix "
                    + "'/api/mobile/order' of audience 'mobile', module 'order'");
        });
    }

    @Test
    void ac_aud_29_host_routes_outside_every_prefix_and_audience_source_mappings_stay_green() throws Exception {
        started(HostOutside.class, new String[0], context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_29_an_unexposed_plain_module_controller_is_unmapped_so_it_cannot_lie_under_a_prefix()
            throws Exception {
        GatewayFixtures.plain(root);
        started(null, new String[] {"topolith.modules.plain.mode=internal"}, context -> {
            assertNull(context.getStartupFailure());
            var mapping = context.getBean("requestMappingHandlerMapping", org.springframework.web.servlet.mvc.method
                    .annotation.RequestMappingHandlerMapping.class);
            assertTrue(mapping.getHandlerMethods().keySet().stream().noneMatch(info -> info.toString()
                    .contains("/api/mobile/order/plain")), "D-44 leaves no mapping to shadow");
        });
    }

    @Test
    void ac_aud_29_another_router_function_or_an_scg_route_under_a_client_prefix_fails() throws Exception {
        started(HostFunction.class, new String[] {MOVED}, context -> GatewayFixtures.fails(context.getStartupFailure(),
                TopolithCode.TL0053, "RouterFunction bean 'hostRoutes' path /u/ping", "client prefix '/u'"));
        started(null, new String[] {"spring.cloud.gateway.server.webmvc.routes[0].id=mine",
                "spring.cloud.gateway.server.webmvc.routes[0].uri=http://127.0.0.1:1",
                "spring.cloud.gateway.server.webmvc.routes[0].predicates[0]=Path=/api/mobile/order/**"},
                context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0053,
                        "RouterFunction bean 'gatewayCompositeRouterFunction' path /api/mobile/order/**"));
    }

    @RestController
    static class HostPattern {
        @GetMapping("/api/mobile/{id}")
        String pattern() {
            return "x";
        }
    }

    @Test
    void ac_aud_29_a_host_pattern_that_can_match_under_a_client_prefix_fails() throws Exception {
        started(HostPattern.class, new String[] {GATEWAY + "modules.order.path=/api/mobile/order"}, context ->
                GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0053,
                        "request mapping /api/mobile/{id}", "gateway client prefix '/api/mobile/order'"));
    }

    @Test
    void ac_aud_29_an_expanded_or_map_scg_path_predicate_under_a_client_prefix_fails_once() throws Exception {
        for (String key : List.of("routes[0]", "routes-map.mine")) {
            started(null, new String[] {"spring.cloud.gateway.server.webmvc." + key + ".id=mine",
                    "spring.cloud.gateway.server.webmvc." + key + ".uri=http://127.0.0.1:1",
                    "spring.cloud.gateway.server.webmvc." + key + ".predicates[0].name=Path",
                    "spring.cloud.gateway.server.webmvc." + key + ".predicates[0].args.patterns=/api/mobile/order/**"},
                    context -> {
                        GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0053, "RouterFunction bean "
                                + "'gatewayCompositeRouterFunction' path /api/mobile/order/**", "client prefix '/api/mobile/order'");
                        String message = String.valueOf(context.getStartupFailure());
                        assertEquals(1, message.split("lies under gateway client prefix", -1).length - 1, message);
                    });
        }
    }

    @Test
    void ac_aud_30_the_matcher_covers_every_served_client_prefix_including_overrides() throws Exception {
        started(null, new String[] {MOVED}, context -> {
            assertNull(context.getStartupFailure());
            var matcher = context.getBean(MATCHER, AudienceRequestMatcher.class);
            assertEquals("mobile", matcher.audience());
            assertTrue(matcher.matches(request("", "/api/mobile/order/items/1")));
            assertTrue(matcher.matches(request("", "/u/anything")));
            assertFalse(matcher.matches(request("", "/api/mobile/stock/x")), "none module is not served");
            assertFalse(matcher.matches(request("", "/mobile/order/items/1")));
            assertFalse(context.containsBean("topolithAudienceGatewayRequestMatcher.partner"));
        });
    }

    @Test
    void ac_aud_30_the_matcher_matches_within_the_dispatcher_servlet_path() throws Exception {
        started(null, new String[] {MOVED, "spring.mvc.servlet.path=/api"}, context -> {
            assertNull(context.getStartupFailure());
            var matcher = context.getBean(MATCHER, AudienceRequestMatcher.class);
            var source = context.getBean("topolithAudienceRequestMatcher.mobile", AudienceRequestMatcher.class);
            assertTrue(source.matches(request("/api", "/api/mobile/order/items/1")));
            assertFalse(source.matches(request("/api", "/api/api/mobile/order/items/1")));
            assertTrue(matcher.matches(request("/api", "/api/api/mobile/order/items/1")));
            assertTrue(matcher.matches(request("/api", "/api/u/x")));
            assertFalse(matcher.matches(request("/api", "/api/mobile/order/items/1")));
        });
    }

    @Test
    void ac_aud_30_no_matcher_without_an_enabled_gateway_or_a_served_module() throws Exception {
        started(null, new String[] {MOVED, GATEWAY + "enabled=false"}, context -> {
            assertNull(context.getStartupFailure());
            assertFalse(context.containsBean(MATCHER));
            assertTrue(context.containsBean("topolithAudienceRequestMatcher.mobile"));
        });
        started(null, new String[] {"topolith.modules.order.mode=none", "topolith.modules.user.mode=none"}, context -> {
                    assertFalse(context.containsBean(MATCHER));
                });
    }

    private static MockHttpServletRequest request(String servletPath, String uri) {
        var request = new MockHttpServletRequest(HttpMethod.GET.name(), uri);
        request.setServletPath(servletPath);
        if (!servletPath.isEmpty()) {
            request.setHttpServletMapping(new MockHttpServletMapping(uri.substring(servletPath.length()),
                    servletPath + "/*", "dispatcherServlet", MappingMatch.PATH));
        }
        return request;
    }

    private void started(Class<?> extra, String[] more, ContextConsumer<AssertableWebApplicationContext> check)
            throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            var runner = new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withPropertyValues("server.port=0").withClassLoader(loader)
                    .withUserConfiguration(GatewayHost.class);
            if (extra != null) {
                runner = runner.withUserConfiguration(extra);
            }
            runner.withPropertyValues(TOPOLOGY).withPropertyValues(more).run(check);
        }
    }
}
