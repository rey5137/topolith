package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.URLClassLoader;
import java.nio.file.Path;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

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
                .withPropertyValues(EXTERNAL_ONLY).withPropertyValues(GATEWAY + "enabled=true", GATEWAY + "path=/api/mobile")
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
