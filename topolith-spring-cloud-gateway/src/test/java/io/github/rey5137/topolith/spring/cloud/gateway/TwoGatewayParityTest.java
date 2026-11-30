package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.caffeine.Bucket4jCaffeine;
import io.github.bucket4j.distributed.proxy.AsyncProxyManager;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.AudienceRequestMatcher;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.dual.DualAudienceController;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import io.github.rey5137.topolith.spring.test.TopolithPlacementTest;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
import org.springframework.cloud.gateway.server.mvc.filter.Bucket4jFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.FormFilter;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TwoGatewayParityTest extends TopolithPlacementTest {
    private static final Map<Boolean, Map<Mode, List<String>>> SEEN = new TreeMap<>();
    @TempDir Path root;

    TwoGatewayParityTest() { super("order"); }

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
        String packageName = DualAudienceController.class.getPackageName();
        try (var out = Files.newBufferedWriter(root.resolve("META-INF/topolith/modules/order.properties"))) {
            Descriptors.write(ModuleDescriptor.builder("order").packageName(packageName)
                    .apiPackages(List.of(packageName + ".api")).apiVersion("1.0.0")
                    .audiences(Set.of("mobile", "partner")).build(), out);
        }
        Path relative = Path.of(DualAudienceController.class.getName().replace('.', '/') + ".class");
        Path source = Path.of(DualAudienceController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Files.createDirectories(root.resolve(relative).getParent());
        Files.copy(source.resolve(relative), root.resolve(relative));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_aud_14_two_gateways_isolate_their_routes_filters_and_security_but_share_host_settings(boolean form)
            throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            withPlacement(new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class, Shared.class, Security.class)
                    .withPropertyValues(properties(form))).run(context -> {
                        assertNull(context.getStartupFailure());
                        var server = (TomcatWebServer) context.getSourceApplicationContext(
                                AnnotationConfigServletWebServerApplicationContext.class).getWebServer();
                        assertEquals(1, Arrays.stream(server.getTomcat().getServer().findServices())
                                .mapToInt(service -> service.findConnectors().length).sum());
                        assertEquals(1, context.getBeansOfType(AsyncProxyManager.class).size());
                        assertEquals(1, context.getBeansOfType(FilterRegistrationBean.class).values().stream()
                                .filter(bean -> bean.getFilter() instanceof ForwardedHeaderFilter).count());
                        assertEquals(form ? 1 : 0, context.getBeansOfType(FormFilter.class).size());
                        List<String> bodies = new ArrayList<>();
                        State state = context.getBean(State.class);
                        for (String audience : List.of("mobile", "partner")) {
                            String client = client(audience);
                            String source = "/" + audience + "/order/inspect";
                            state.decisions.clear();
                            HttpResponse<String> response = exchange(context, client, audience, audience, true);
                            assertEquals(200, response.statusCode(), response.body());
                            assertEquals(audience, response.headers().firstValue("X-Gateway").orElseThrow());
                            assertEquals("https", response.headers().firstValue("X-Ingress-Scheme").orElseThrow());
                            assertEquals("public.example",
                                    response.headers().firstValue("X-Ingress-Host").orElseThrow());
                            assertTrue(response.body().startsWith(source + "|" + audience + "|"), response.body());
                            assertTrue(response.body().contains("one"), response.body());
                            assertTrue(response.body().endsWith("|null"), "SCG's X-Forwarded filter is disabled");
                            if (!form) {
                                assertEquals(source + "|" + audience + "|one||null", response.body());
                            }
                            assertEquals(List.of(audience + ":" + client, audience + ":" + source), state.decisions);
                            bodies.add(response.body());

                            state.decisions.clear();
                            String other = audience.equals("mobile") ? "partner" : "mobile";
                            assertEquals(403, exchange(context, client, other, "denied", false).statusCode());
                            assertEquals(List.of(audience + ":" + client), state.decisions,
                                    "the other audience's credential cannot authorize this chain");
                        }
                        assertEquals(404, exchange(context, "/app/purchases/inspect", "mobile", "wrong-path", false)
                                .statusCode());
                        assertEquals(404, exchange(context, "/partners/orders/inspect", "partner", "wrong-path", false)
                                .statusCode());
                        assertEquals(404, exchange(context, "/mobile/order/inspect", "mobile", "direct", false)
                                .statusCode());
                        assertEquals(404, exchange(context, "/partner/order/inspect", "partner", "direct", false)
                                .statusCode());

                        // Both routes spend the same two-token bucket, rather than one bucket per audience.
                        for (int status : List.of(200, 429)) {
                            for (String audience : List.of("mobile", "partner")) {
                                assertEquals(status, exchange(context, client(audience), audience, "shared", false)
                                        .statusCode());
                            }
                        }
                        SEEN.computeIfAbsent(form, ignored -> new EnumMap<>(Mode.class)).put(placement(), bodies);
                    });
        }
    }

    @AfterAll
    static void ac_aud_14_both_gateways_obey_the_same_process_settings_in_both_placements() {
        assertEquals(Set.of(false, true), SEEN.keySet());
        SEEN.values().forEach(variants -> {
            assertEquals(EnumSet.of(Mode.INTERNAL, Mode.LOOPBACK), variants.keySet());
            assertEquals(variants.get(Mode.LOOPBACK), variants.get(Mode.INTERNAL));
        });
        for (int gateway = 0; gateway < 2; gateway++) {
            assertNotEquals(SEEN.get(false).get(Mode.INTERNAL).get(gateway),
                    SEEN.get(true).get(Mode.INTERNAL).get(gateway),
                    "the process-wide form setting changes the observable form handling of each gateway");
        }
    }

    private static String client(String audience) {
        return audience.equals("mobile") ? "/app/orders/inspect" : "/partners/purchases/inspect";
    }

    private static HttpResponse<String> exchange(AssertableWebApplicationContext context, String path,
            String credentialAudience, String budget, boolean form) throws Exception {
        var request = at(port(context), path).header("X-Mobile", credentialAudience.equals("mobile") ? "mobile" : "no")
                .header("X-Partner", credentialAudience.equals("partner") ? "partner" : "no")
                .header("X-Budget", budget).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "public.example");
        if (form) {
            request.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("value=one&extra=two"));
        }
        return send(port(context), request);
    }

    private static String[] properties(boolean form) {
        List<String> values = new ArrayList<>(List.of("server.port=0", "server.forward-headers-strategy=framework",
                "spring.liquibase.enabled=false", "topolith.modules.user.mode=none",
                "topolith.modules.stock.mode=none",
                "topolith.modules.ledger.mode=none", "spring.cloud.gateway.server.webmvc.x-forwarded.enabled=false",
                "spring.cloud.gateway.server.webmvc.form-filter.enabled=" + form));
        for (String audience : List.of("mobile", "partner")) {
            String prefix = "topolith.audiences." + audience;
            values.add(prefix + ".path=/" + audience);
            values.add(prefix + ".gateway.enabled=true");
            values.add(prefix + ".gateway.path=" + (audience.equals("mobile") ? "/app" : "/partners"));
            values.add(prefix + ".gateway.modules.order.path="
                    + (audience.equals("mobile") ? "/app/orders" : "/partners/purchases"));
            values.add(prefix + ".gateway.filters[0]=SharedLimit");
            values.add(prefix + ".gateway.filters[1]=AddRequestHeader=X-Audience," + audience);
            values.add(prefix + ".gateway.filters[2]=SetResponseHeader=X-Gateway," + audience);
            values.add(prefix + ".gateway.filters[3]=Ingress");
        }
        return values.toArray(String[]::new);
    }

    @Configuration(proxyBeanMethods = false)
    static class Shared {
        @Bean
        SimpleFilterSupplier twoGatewayFilters() { return new SimpleFilterSupplier(Filters.class); }

        @Bean
        AsyncProxyManager<String> buckets() {
            return Bucket4jCaffeine.<String>builderFor(Caffeine.newBuilder()).build().asAsync();
        }
    }

    public static class Filters {
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> ingress() {
            return (request, next) -> {
                String scheme = request.servletRequest().getScheme();
                String host = request.servletRequest().getServerName();
                ServerResponse response = next.handle(request);
                response.headers().set("X-Ingress-Scheme", scheme);
                response.headers().set("X-Ingress-Host", host);
                return response;
            };
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> sharedLimit() {
            return Bucket4jFilterFunctions.rateLimit(2, Duration.ofHours(1), request -> request.headers()
                    .firstHeader("X-Budget"));
        }
    }

    static class State {
        final List<String> decisions = new CopyOnWriteArrayList<>();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class Security {
        @Bean
        State state() { return new State(); }

        @Bean
        @Order(1)
        SecurityFilterChain mobileChain(HttpSecurity http, State state,
                @Qualifier("topolithAudienceRequestMatcher.mobile") AudienceRequestMatcher matcher) throws Exception {
            return chain(http, state, matcher, "mobile", "/app/");
        }

        @Bean
        @Order(2)
        SecurityFilterChain partnerChain(HttpSecurity http, State state,
                @Qualifier("topolithAudienceRequestMatcher.partner") AudienceRequestMatcher matcher) throws Exception {
            return chain(http, state, matcher, "partner", "/partners/");
        }

        private SecurityFilterChain chain(HttpSecurity http, State state, AudienceRequestMatcher matcher,
                String audience, String client) throws Exception {
            String header = audience.equals("mobile") ? "X-Mobile" : "X-Partner";
            return http.securityMatcher(request -> matcher.matches(request)
                            || request.getRequestURI().startsWith(client))
                    .csrf(csrf -> csrf.disable()).requestCache(cache -> cache.disable())
                    .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, request) -> {
                        state.decisions.add(audience + ":" + request.getRequest().getRequestURI());
                        return new AuthorizationDecision(audience.equals(request.getRequest().getHeader(header)));
                    })).build();
        }

        @Bean
        FilterRegistrationBean<Filter> securityFilter(@Qualifier("springSecurityFilterChain") Filter chain) {
            var registration = new FilterRegistrationBean<>(chain);
            registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
            registration.setOrder(-100);
            return registration;
        }
    }
}
