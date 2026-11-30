package io.github.rey5137.topolith.spring.boot;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.fixture.host.Hosts.Host;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

class AudienceStatusTest {
    @TempDir
    Path root;

    @Test
    void ac_aud_25_sources_are_reported_without_gateway_module() throws Exception {
        Path descriptor = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "format-version=1\nid=sample\npackage=example.sample\n"
                + "api-version=1.0.0\naudiences=mobile\n");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=none",
                            "topolith.audiences.mobile.path=/source",
                            "management.endpoints.web.exposure.include=topolith").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(Map.of("mobile", Map.of("path", "/source")),
                                context.getBean(TopolithEndpoint.class).modules().get("audiences"));
                    });
        }
    }

    @Test
    void ac_aud_25_targets_filters_and_unserved_modules() {
        List<GatewayRoute> routes = List.of(route("local", Mode.INTERNAL), route("loop", Mode.LOOPBACK),
                route("remote", Mode.EXTERNAL), route("service", Mode.EXTERNAL), route("absent", Mode.NONE));
        GatewayTargets targets = new GatewayTargets() {
            public List<GatewayRoute> routes() {
                return routes;
            }

            public HttpTarget http(GatewayRoute route) {
                assertEquals(Mode.EXTERNAL, route.mode(), "loopback details must never be read");
                return new HttpTarget(() -> URI.create(route.module().equals("service")
                        ? "lb://user-service" : "https://user:password@example.test/base"), null);
            }
        };
        var table = AudienceStatus.describe(Map.of("mobile", "/source"), routes, targets,
                route -> route.served() ? List.of("addRequestHeader", "setResponseHeader") : List.of());
        Map<?, ?> audience = (Map<?, ?>) table.get("mobile");
        Map<?, ?> modules = (Map<?, ?>) audience.get("modules");
        assertEquals("/source", audience.get("path"));
        assertEquals(Map.of("served", true, "clientPrefix", "/client/remote", "sourcePrefix", "/source/remote",
                "target", "https://example.test/base", "filters", List.of("addRequestHeader", "setResponseHeader")),
                modules.get("remote"));
        assertEquals("in-process", ((Map<?, ?>) modules.get("local")).get("target"));
        assertEquals("loopback", ((Map<?, ?>) modules.get("loop")).get("target"));
        assertEquals("lb://user-service", ((Map<?, ?>) modules.get("service")).get("target"));
        assertEquals(false, ((Map<?, ?>) modules.get("absent")).get("served"));
        assertEquals("not served", ((Map<?, ?>) modules.get("absent")).get("target"));
    }

    @Test
    void ac_aud_25_url_credentials_are_removed_without_changing_queries_or_fragments() {
        Map<String, String> urls = Map.of(
                "https://admin:p@ss@example.test/base", "https://example.test/base",
                "https://example.test?mail=a@b.test", "https://example.test?mail=a@b.test",
                "https://example.test#mail=a@b.test", "https://example.test#mail=a@b.test");
        GatewayRoute route = route("remote", Mode.EXTERNAL);
        urls.forEach((input, expected) -> {
            GatewayTargets targets = new GatewayTargets() {
                public List<GatewayRoute> routes() { return List.of(route); }
                public HttpTarget http(GatewayRoute ignored) {
                    return new HttpTarget(() -> URI.create(input), null);
                }
            };
            var table = AudienceStatus.describe(Map.of("mobile", "/source"), List.of(route), targets, null);
            Map<?, ?> audience = (Map<?, ?>) table.get("mobile");
            Map<?, ?> modules = (Map<?, ?>) audience.get("modules");
            assertEquals(expected, ((Map<?, ?>) modules.get("remote")).get("target"), input);
        });
    }

    private static GatewayRoute route(String module, Mode mode) {
        return new GatewayRoute("mobile", module, mode, "/client/" + module, "/source/" + module);
    }
}
