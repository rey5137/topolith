package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.tools.ToolProvider;
import java.util.List;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.cloud.gateway.server.mvc.config.NormalizedOperationMethod;
import org.springframework.cloud.gateway.server.mvc.filter.FilterBeanFactoryDiscoverer;
import org.springframework.cloud.gateway.server.mvc.filter.FilterDiscoverer;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.cloud.gateway.server.mvc.invoke.reflect.OperationMethod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M9.5: gateway keys, their startup failures and what an enabled gateway registers (R-AUD-03). */
class GatewayStartupTest {
    private static final String MOBILE = "topolith.audiences.mobile.";
    private static final String GATEWAY = MOBILE + "gateway.";
    private static final String SCG_MVC = "org.springframework.cloud.gateway.server.mvc.";
    private static final String SCG_JAR = "spring-cloud-gateway-server-webmvc-";
    private static final String MODULE_CLASSES = "topolith-spring-cloud-gateway/target/classes/";
    /** order loopback, user external, stock none and ledger none, with mobile and partner listed. */
    private static final String[] TOPOLOGY = {"spring.liquibase.enabled=false",
            "topolith.modules.order.mode=loopback", "topolith.modules.user.mode=external",
            "topolith.modules.user.remote.url=http://127.0.0.1:1", "topolith.modules.stock.mode=none",
            "topolith.modules.ledger.mode=none", MOBILE + "path=/mobile", "topolith.audiences.partner.path=/partner"};

    @TempDir
    Path root;

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
    }

    @Test
    void ac_aud_16_unknown_and_wrong_arity_filters_fail_even_for_internal_routes() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            GATEWAY + "modules.order.filters[0]=Missing=one", "topolith.modules.order.mode=internal")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "audience 'mobile'", "module 'order'", GATEWAY + "modules.order.filters", "Missing=one"));
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            GATEWAY + "filters[0]=StripPrefix=1, 2")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "audience 'mobile'", GATEWAY + "filters", "StripPrefix=1, 2", "-parameters"));
        }
    }

    @Test
    void ac_aud_16_builtin_operation_groups_follow_scg_precedence() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        var discoverer = context.getBean(FilterBeanFactoryDiscoverer.class);
                        discoverer.discover();
                        var defaults = new FilterDiscoverer();
                        defaults.discover();
                        Map<String, Map<java.lang.reflect.Method, OperationMethod>> groups = new LinkedHashMap<>();
                        for (var source : List.of(discoverer.getOperations(), defaults.getOperations())) {
                            source.forEach((name, operations) -> operations.forEach(op -> {
                                var method = op.getMethod();
                                if (method.getDeclaringClass().getProtectionDomain().getCodeSource().getLocation()
                                        .equals(FilterDiscoverer.class.getProtectionDomain()
                                                .getCodeSource().getLocation())) {
                                    String key = name + "/" + method.getParameterCount();
                                    groups.computeIfAbsent(key, ignored -> new LinkedHashMap<>()).put(method, op);
                                }
                            }));
                        }
                        assertTrue(groups.size() > 10, "built-in discovery must not be empty");
                        var duplicates = new ArrayList<String>();
                        groups.forEach((key, methods) -> {
                            var candidates = methods.values().stream()
                                    .map(op -> new NormalizedOperationMethod(op, Map.of()))
                                    .sorted(java.util.Comparator.comparing(NormalizedOperationMethod::isConfigurable))
                                    .toList();
                            assertSame(candidates.get(0), ShortcutFilters.select(candidates), key);
                            if (candidates.size() > 1) {
                                duplicates.add(key + "=" + methods.keySet());
                            }
                        });
                        assertTrue(duplicates.stream().anyMatch(group -> group.startsWith("retry/1=")),
                                "the known Retry overloads must exercise built-in precedence");
                    });
        }
    }

    @Test
    void ac_aud_16_missing_parameter_names_reports_compiler_hint() throws Exception {
        Path source = root.resolve("NoParameterNames.java");
        Files.writeString(source, """
                import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
                import org.springframework.web.servlet.function.HandlerFilterFunction;
                import org.springframework.web.servlet.function.ServerResponse;
                public class NoParameterNames {
                    @Shortcut
                    public static HandlerFilterFunction<ServerResponse, ServerResponse> nameless(String a, String b) {
                        return (request, next) -> next.handle(request);
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath",
                System.getProperty("java.class.path"), "-d", root.toString(), source.toString()));
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            Class<?> fixture = loader.loadClass("NoParameterNames");
            assertFalse(fixture.getDeclaredMethod("nameless", String.class, String.class)
                    .getParameters()[0].isNamePresent());
            server().withClassLoader(loader)
                    .withInitializer(context -> ((AnnotationConfigServletWebServerApplicationContext) context)
                            .registerBean("namelessFilters", SimpleFilterSupplier.class,
                                    () -> new SimpleFilterSupplier(fixture)))
                    .withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            GATEWAY + "filters[0]=Nameless=a, b")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "Nameless=a, b", "Compile multi-argument adopter filters with -parameters"));
        }
    }

    @Test
    void ac_aud_16_audience_filters_resolve_even_when_every_declaring_module_is_none() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            "topolith.modules.order.mode=none", "topolith.modules.user.mode=none",
                            GATEWAY + "filters[0]=NoSuchFilter")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "audience 'mobile'", GATEWAY + "filters", "NoSuchFilter"));
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class CountingConfiguration {
        @org.springframework.context.annotation.Bean
        org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier counting() {
            return new org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier(Counting.class);
        }
    }

    public static class Counting {
        static final java.util.concurrent.atomic.AtomicInteger BUILT = new java.util.concurrent.atomic.AtomicInteger();

        @org.springframework.cloud.gateway.server.mvc.common.Shortcut
        public static org.springframework.web.servlet.function.HandlerFilterFunction<
                org.springframework.web.servlet.function.ServerResponse,
                org.springframework.web.servlet.function.ServerResponse> counted(String value) {
            BUILT.incrementAndGet();
            return (request, next) -> next.handle(request);
        }
    }

    @Test
    void ac_aud_16_a_none_audience_checks_its_filters_without_building_them() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            Counting.BUILT.set(0);
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class, CountingConfiguration.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile", "topolith.modules.order.mode=none",
                            "topolith.modules.user.mode=none", GATEWAY + "filters[0]=Counted=one")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(0, Counting.BUILT.get(), "a route that is never served builds no filter");
                    });
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class, CountingConfiguration.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile", "topolith.modules.order.mode=none",
                            "topolith.modules.user.mode=none", GATEWAY + "filters[0]=Counted")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "Counted", GATEWAY + "filters"));
        }
    }

    @Test
    void ac_aud_16_regex_with_literal_comma_is_split_by_scg() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            GATEWAY + "filters[0]=RewritePath=/items/[0-9]{2,3}, /items/7")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "RewritePath=/items/[0-9]{2,3}, /items/7"));
        }
    }

    @Test
    void ac_aud_16_null_result_and_invocation_failure_report_tl0057() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            for (String name : List.of("MissingResult", "Broken")) {
                server().withClassLoader(loader)
                        .withUserConfiguration(GatewayHost.class, GatewayRoutesTest.FilterConfiguration.class)
                        .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "enabled=true",
                                GATEWAY + "path=/api/mobile", GATEWAY + "filters[0]=" + name)
                        .run(context -> {
                            if (name.equals("Broken")) {
                                GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                                        name, "filter construction failed");
                            } else {
                                GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057, name,
                                        "Operation method returned null", "filters[0]", "YAML list");
                            }
                        });
            }
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class CollisionConfiguration {
        @org.springframework.context.annotation.Bean
        org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier collision() {
            return new org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier(Collision.class);
        }
    }

    public static class Collision {
        @org.springframework.cloud.gateway.server.mvc.common.Shortcut
        public static org.springframework.web.servlet.function.HandlerFilterFunction<
                org.springframework.web.servlet.function.ServerResponse,
                org.springframework.web.servlet.function.ServerResponse> mark(String value) {
            return (request, next) -> next.handle(request);
        }
    }

    @Test
    void ac_aud_16_ambiguous_adopter_shortcuts_fail_with_candidates() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class,
                    GatewayRoutesTest.FilterConfiguration.class, CollisionConfiguration.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile", GATEWAY + "filters[0]=Mark=one")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0057,
                            "Mark=one", "GatewayRoutesTest$TestFilters", "GatewayStartupTest$Collision"));
        }
    }

    @Test
    void ac_aud_12_invalid_gateway_and_module_paths_fail() throws Exception {
        fails(TopolithCode.TL0053, "gateway.path", GATEWAY + "enabled=true", GATEWAY + "path=relative");
        fails(TopolithCode.TL0053, "gateway.path", GATEWAY + "enabled=true", GATEWAY + "path=/api/*");
        fails(TopolithCode.TL0053, "gateway.path", GATEWAY + "enabled=true", GATEWAY + "path= ");
        fails(TopolithCode.TL0053, "gateway.modules.user.path", GATEWAY + "enabled=true",
                GATEWAY + "path=/api/mobile", GATEWAY + "modules.user.path=/u/{id}");
    }

    @Test
    void ac_aud_12_overlapping_client_prefixes_fail() throws Exception {
        // with each other, across audiences
        fails(TopolithCode.TL0053, "module 'user' overlaps that of audience 'partner', module 'ledger'",
                GATEWAY + "enabled=true",
                GATEWAY + "path=/api/mobile", GATEWAY + "modules.user.path=/api/shared",
                "topolith.modules.ledger.mode=external", "topolith.modules.ledger.remote.url=http://127.0.0.1:1",
                "topolith.audiences.partner.gateway.enabled=true",
                "topolith.audiences.partner.gateway.modules.ledger.path=/api/shared/ledger");
        // with the source prefix this host maps for a loopback module: the default gateway path is the audience's
        fails(TopolithCode.TL0053, "overlaps source path '/mobile/order'", GATEWAY + "enabled=true");
        // with a module's /<id> contract prefix
        fails(TopolithCode.TL0053, "contract prefix of module 'user'", GATEWAY + "enabled=true",
                GATEWAY + "path=/");
        fails(TopolithCode.TL0053, "contract prefix of module 'stock'", GATEWAY + "enabled=true",
                GATEWAY + "path=/api/mobile", GATEWAY + "modules.user.path=/stock/user");
    }

    @Test
    void ac_aud_12_stray_gateway_module_keys_fail() throws Exception {
        fails(TopolithCode.TL0055, "'absent' is not in the topology", GATEWAY + "enabled=true",
                GATEWAY + "path=/api/mobile", GATEWAY + "modules.absent.path=/api/absent");
        fails(TopolithCode.TL0055, "'stock' has mode none", GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                GATEWAY + "modules.stock.path=/api/stock");
        fails(TopolithCode.TL0055, "'stock' has mode none", GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                GATEWAY + "modules.stock.filters[0]=Uri=http://example.org");
        fails(TopolithCode.TL0055, "'ledger' does not declare audience 'mobile'", GATEWAY + "enabled=true",
                GATEWAY + "path=/api/mobile", GATEWAY + "modules.ledger.filters=X",
                "topolith.modules.ledger.mode=external", "topolith.modules.ledger.remote.url=http://127.0.0.1:1");
    }

    @Test
    void ac_aud_12_client_prefixes_default_to_the_gateway_path_and_the_module_id() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile/", GATEWAY + "modules.user.path=/u/")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(List.of(
                                new GatewayRoute("mobile", "order", Mode.LOOPBACK, "/api/mobile/order",
                                        "/mobile/order"),
                                new GatewayRoute("mobile", "stock", Mode.NONE, "/api/mobile/stock", "/mobile/stock"),
                                new GatewayRoute("mobile", "user", Mode.EXTERNAL, "/u", "/mobile/user")),
                                context.getBean(GatewayTargets.class).routes());
                        assertEquals(1, context.getBeansOfType(TopolithGatewayRoutes.class).size());
                    });
        }
    }

    @Test
    void ac_aud_11_a_host_without_an_enabled_gateway_registers_nothing_of_it() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(GATEWAY + "path=/api/mobile").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertFalse(context.containsBean("topolithGatewayTargets"));
                        assertEquals(0, context.getBeansOfType(GatewayTargets.class).size());
                        assertEquals(0, context.getBeansOfType(TopolithGatewayRoutes.class).size());
                        assertEquals(0, context.getBeansOfType(HttpGatewayTarget.class).size());
                    });
        }
    }

    @Test
    void ac_aud_13_a_gateway_without_scg_server_mvc_fails_naming_it() throws Exception {
        dependencyFails(new FilteredClassLoader(SCG_MVC), "spring-cloud-starter-gateway-server-webmvc is not on the "
                + "classpath", new String[] {SCG_JAR});
    }

    @Test
    void ac_aud_13_a_gateway_without_the_gateway_module_fails_naming_it() throws Exception {
        dependencyFails(new FilteredClassLoader(TopolithGatewayAutoConfiguration.class),
                "topolith-spring-cloud-gateway is not on the classpath", new String[] {MODULE_CLASSES});
    }

    @Test
    void ac_aud_13_a_gateway_without_boot_http_client_support_fails_naming_it() throws Exception {
        dependencyFails(new FilteredClassLoader(HttpClientSettings.class),
                "spring-boot-http-client (spring-boot-starter-restclient brings it) is not on the classpath",
                new String[0]);
    }

    @Test
    void ac_aud_13_a_gateway_with_scg_server_mvc_switched_off_fails() throws Exception {
        String off = "spring.cloud.gateway.server.webmvc.enabled=false";
        dependencyFails(getClass().getClassLoader(), "Spring Cloud Gateway Server MVC is disabled by " + off,
                new String[0], off);
    }

    @Test
    void ac_aud_13_a_gateway_in_a_non_web_host_fails_naming_spring_mvc() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues(EXTERNAL_ONLY).withPropertyValues(GATEWAY + "enabled=true",
                            GATEWAY + "path=/api/mobile")
                    .run(context -> assertEquals(1, GatewayFixtures.fails(context.getStartupFailure(),
                            TopolithCode.TL0056, "not a servlet web application and a Topolith gateway needs Spring "
                                    + "MVC").diagnostics().size()));
        }
    }

    @Test
    void ac_aud_13_a_reactive_gateway_host_fails() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            reactiveFails(loader);
            // listing the audience without a gateway is no reason to fail
            new ReactiveWebApplicationContextRunner().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues(EXTERNAL_ONLY)
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_aud_13_a_reactive_gateway_host_fails_with_tl0028_even_without_scg_server_mvc() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, new FilteredClassLoader(SCG_MVC), SCG_JAR)) {
            reactiveFails(loader);
        }
    }

    private static final String[] EXTERNAL_ONLY = {"spring.liquibase.enabled=false", "topolith.modules.order.mode=none",
            "topolith.modules.user.mode=external", "topolith.modules.user.remote.url=http://127.0.0.1:1",
            "topolith.modules.stock.mode=none", "topolith.modules.ledger.mode=none", MOBILE + "path=/mobile"};

    private static void reactiveFails(ClassLoader loader) {
        new ReactiveWebApplicationContextRunner().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                .withPropertyValues(EXTERNAL_ONLY)
                .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile")
                .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0028,
                        "the gateway is enabled for audience(s) [mobile]"));
    }

    /** A servlet gateway host on {@code parent} fails with exactly one TL0056 containing {@code text}. */
    private void dependencyFails(ClassLoader parent, String text, String[] hidden, String... properties)
            throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, parent, hidden)) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile")
                    .withPropertyValues(properties)
                    .run(context -> assertEquals(1, GatewayFixtures.fails(context.getStartupFailure(),
                            TopolithCode.TL0056, text).diagnostics().size()));
        }
    }

    @Test
    void ac_aud_17_a_built_in_filter_that_picks_the_target_url_fails_on_every_served_route() throws Exception {
        for (String filter : List.of("Uri=http://example.org", "RequestHeaderToRequestUri=X-Url")) {
            try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
                for (String mode : List.of("internal", "loopback")) {
                    server().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                            .withPropertyValues(TOPOLOGY)
                            .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                                    GATEWAY + "modules.order.filters[0]=" + filter,
                                    "topolith.modules.order.mode=" + mode)
                            .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0058,
                                    GATEWAY + "modules.order.filters", filter, "route to module 'order'"));
                }
                server().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                        .withPropertyValues(TOPOLOGY)
                        .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                                GATEWAY + "modules.user.filters[0]=" + filter)
                        .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0058,
                                GATEWAY + "modules.user.filters", filter, "route to module 'user'"));
            }
        }
    }

    @Test
    void ac_aud_19_security_dispatcher_types_without_forward_fail_with_an_internal_route() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            "topolith.modules.order.mode=internal",
                            "spring.security.filter.dispatcher-types=request,error")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0059,
                            "spring.security.filter.dispatcher-types", "excludes FORWARD", "mobile/order"));
            for (String passing : List.of("topolith.modules.order.mode=internal",
                    "spring.security.filter.dispatcher-types=request, FORWARD")) {
                server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                        .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile", passing,
                                "topolith.modules.order.mode=internal")
                        .run(context -> assertNull(context.getStartupFailure(), passing));
            }
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            "spring.security.filter.dispatcher-types=request,error")
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_aud_27_an_internal_gateway_route_to_an_async_audience_handler_fails() throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            "topolith.modules.stock.mode=internal")
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), TopolithCode.TL0062,
                            "StockController#later()", "DeferredResult", "/api/mobile/stock", "stock"));
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile",
                            "topolith.modules.stock.mode=loopback")
                    .run(context -> assertNull(context.getStartupFailure()));
            server().withClassLoader(loader).withUserConfiguration(GatewayHost.class).withPropertyValues(TOPOLOGY)
                    .withPropertyValues("topolith.modules.stock.mode=internal")
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    private static WebApplicationContextRunner server() {
        return new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                .withPropertyValues("server.port=0");
    }

    private void fails(TopolithCode code, String text, String... properties) throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(GatewayHost.class)
                    .withPropertyValues(TOPOLOGY).withPropertyValues(properties)
                    .run(context -> GatewayFixtures.fails(context.getStartupFailure(), code, text));
        }
    }
}
