package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.AudienceRequestMatcher;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import io.github.rey5137.topolith.spring.test.TopolithPlacementTest;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewaySecurityParityTest extends TopolithPlacementTest {
    private static final Map<Mode, List<Result>> SEEN = new EnumMap<>(Mode.class);
    @TempDir Path root;

    GatewaySecurityParityTest() { super("order"); }

    @BeforeEach
    void descriptors() throws Exception { GatewayFixtures.descriptors(root); }

    @Test
    void ac_aud_21_security_and_both_server_observations_match_on_each_hop() throws Exception {
        try (var loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            withPlacement(new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class, Security.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.user.mode=none", "topolith.modules.stock.mode=none",
                            "topolith.modules.ledger.mode=none", "topolith.audiences.mobile.path=/mobile",
                            "topolith.audiences.mobile.gateway.enabled=true",
                            "topolith.audiences.mobile.gateway.path=/api/mobile")).run(context -> {
                        assertNull(context.getStartupFailure());
                        State state = context.getBean(State.class);
                        List<Result> results = new ArrayList<>();
                        for (String denied : List.of("neither", "target", "gateway", "failure")) {
                            state.clear();
                            String path = denied.equals("failure") ? "/fail" : "/items/7";
                            var response = send(port(context), at(port(context), "/api/mobile/order" + path)
                                    .header("X-Gateway", denied.equals("gateway") ? "deny" : "allow")
                                    .header("X-Target", denied.equals("target") ? "deny" : "allow"));
                            int status = denied.equals("failure") ? 500 : denied.equals("neither") ? 200 : 403;
                            assertEquals(status, response.statusCode(), denied);
                            boolean reachedTarget = !denied.equals("gateway");
                            List<String> hops = reachedTarget ? List.of("gateway", "target") : List.of("gateway");
                            assertEquals(hops, state.filters, "OncePerRequestFilter must execute on each hop");
                            assertEquals(hops.stream().map(hop -> hop + ":" + !denied.equals(hop)).toList(),
                                    state.decisions, "exactly one authorization decision per reached hop");
                            assertEquals(reachedTarget ? List.of(placement() == Mode.INTERNAL
                                    ? DispatcherType.FORWARD : DispatcherType.REQUEST) : List.of(), state.dispatches);
                            // The gateway filter's finally block and both server observations run after the
                            // response reaches the client.
                            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                            while ((state.gatewayMarkers.isEmpty() || state.observations.size() < hops.size())
                                    && System.nanoTime() < deadline) {
                                Thread.sleep(10);
                            }
                            assertEquals(List.of(true), state.gatewayMarkers,
                                    "the gateway's active once-per-request marker survives the target hop");
                            assertEquals(hops.size(), state.observations.size());
                            List<ServerObservation> observations = state.observations.stream()
                                    .sorted(Comparator.comparing(value -> value.tags().get("uri"))).toList();
                            assertTrue(observations.stream().allMatch(value ->
                                    value.name().equals("http.server.requests")
                                            && value.tags().get("status").equals("" + response.statusCode())));
                            if (reachedTarget) {
                                assertTrue(observations.stream().anyMatch(value ->
                                        value.tags().get("uri").equals("/api/mobile/order/**")),
                                        observations.toString());
                            }
                            if (denied.equals("neither")) {
                                assertTrue(observations.stream().anyMatch(value ->
                                        value.tags().get("uri").equals("/mobile/order/items/{id}")),
                                        observations.toString());
                            }
                            results.add(new Result(response.statusCode(), List.copyOf(state.decisions), observations));
                        }
                        SEEN.put(placement(), results);
                    });
        }
    }

    @AfterAll
    static void ac_aud_21_both_placements_were_compared() {
        assertEquals(EnumSet.of(Mode.INTERNAL, Mode.LOOPBACK), SEEN.keySet());
        assertEquals(SEEN.get(Mode.LOOPBACK), SEEN.get(Mode.INTERNAL));
    }

    record ServerObservation(String name, Map<String, String> tags) { }
    private record Result(int status, List<String> decisions, List<ServerObservation> observations) { }

    static class State implements ObservationHandler<ServerRequestObservationContext> {
        final List<String> filters = new CopyOnWriteArrayList<>();
        final List<String> decisions = new CopyOnWriteArrayList<>();
        final List<DispatcherType> dispatches = new CopyOnWriteArrayList<>();
        final List<Boolean> gatewayMarkers = new CopyOnWriteArrayList<>();
        final List<ServerObservation> observations = new CopyOnWriteArrayList<>();
        final OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                boolean gateway = request.getRequestURI().startsWith("/api/");
                String hop = gateway ? "gateway" : "target";
                filters.add(hop);
                request.setAttribute("parity.authorization." + hop,
                        "allow".equals(request.getHeader(gateway ? "X-Gateway" : "X-Target")));
                if (!gateway) { dispatches.add(request.getDispatcherType()); }
                try {
                    chain.doFilter(request, response);
                } finally {
                    if (gateway) {
                        gatewayMarkers.add(Boolean.TRUE.equals(
                                request.getAttribute(getAlreadyFilteredAttributeName())));
                    }
                }
            }
        };

        void clear() {
            filters.clear();
            decisions.clear();
            dispatches.clear();
            gatewayMarkers.clear();
            observations.clear();
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
            return context instanceof ServerRequestObservationContext;
        }

        @Override
        public void onStop(ServerRequestObservationContext context) {
            Map<String, String> tags = new TreeMap<>();
            context.getLowCardinalityKeyValues().forEach(value -> tags.put(value.getKey(), value.getValue()));
            observations.add(new ServerObservation(context.getName(), tags));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class Security {
        @Bean
        State state() { return new State(); }

        @Bean
        @Order(1)
        SecurityFilterChain gatewayChain(HttpSecurity http, State state) throws Exception {
            return chain(http.securityMatcher(request -> request.getRequestURI().startsWith("/api/mobile/")),
                    state, "gateway");
        }

        @Bean
        @Order(2)
        SecurityFilterChain targetChain(HttpSecurity http, State state,
                @Qualifier("topolithAudienceRequestMatcher.mobile") AudienceRequestMatcher matcher) throws Exception {
            return chain(http.securityMatcher(matcher), state, "target");
        }

        private SecurityFilterChain chain(HttpSecurity http, State state, String hop) throws Exception {
            return http.csrf(csrf -> csrf.disable()).requestCache(cache -> cache.disable())
                    .addFilterBefore(state.filter, AuthorizationFilter.class)
                    .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, request) -> {
                        boolean allowed = Boolean.TRUE.equals(
                                request.getRequest().getAttribute("parity.authorization." + hop));
                        state.decisions.add(hop + ":" + allowed);
                        return new AuthorizationDecision(allowed);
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
