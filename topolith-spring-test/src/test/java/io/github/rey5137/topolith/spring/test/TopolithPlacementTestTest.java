package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.Mode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.*;

class TopolithPlacementTestTest extends TopolithPlacementTest {
    private static final Set<Mode> SEEN = EnumSet.noneOf(Mode.class);
    @TempDir Path root;

    TopolithPlacementTestTest() { super("placement"); }

    @Test
    void ac_test_30_ac_conf_11_one_class_loads_config_and_serves_a_plain_module_in_both_placements() throws Exception {
        // Audience validation inspects classes beside the descriptor, as it does in a module JAR (D-150).
        for (String resource : List.of("META-INF/topolith/modules/placement.properties",
                "META-INF/topolith/modules/unselected.properties", "fixture/placement/PlacementController.class")) {
            Path target = root.resolve(resource);
            Files.createDirectories(target.getParent());
            String prefix = resource.startsWith("META-INF/") ? "/placement-descriptors/" : "/";
            try (var input = getClass().getResourceAsStream(prefix + resource)) { Files.copy(input, target); }
        }
        Path config = Files.createDirectories(root.resolve("config/modules"));
        Files.writeString(config.resolve("placement.yml"), "placement: {default-limit: 42}");
        Files.writeString(config.resolve("unselected.yml"), "unselected: {default-limit: 17}");
        try (var loader = new URLClassLoader(new java.net.URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "org.springframework.cloud.gateway.server.mvc.filter.FilterDiscoverer", false, loader));
            withPlacement(new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.audiences.mobile.path=/mobile",
                            "topolith.modules.placement.mode=none", "topolith.modules.unselected.mode=none",
                            "topolith.modules.placement.remote.url=http://127.0.0.1:1",
                            "topolith.modules.placement.remote.service-id=stale"))
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        SEEN.add(placement());
                        var environment = context.getEnvironment();
                        var value = Binder.get(environment).bind("placement.default-limit", Integer.class);
                        assertEquals(42, value.orElse(null));
                        assertNull(environment.getProperty("unselected.default-limit"));
                        assertFalse(environment.getPropertySources().contains(
                                "topolith module config 'unselected' [config/modules/unselected.yml]"));
                        assertEquals(placement().id(),
                                environment.getProperty("topolith.modules.placement.mode"));
                        assertEquals("none", environment.getProperty("topolith.modules.unselected.mode"));
                        assertEquals(placement() == Mode.LOOPBACK ? "" : "http://127.0.0.1:1",
                                environment.getProperty("topolith.modules.placement.remote.url"));
                        assertEquals(placement() == Mode.LOOPBACK ? "" : "stale",
                                environment.getProperty("topolith.modules.placement.remote.service-id"));
                        int port = ((ServletWebServerApplicationContext) context.getSourceApplicationContext())
                                .getWebServer().getPort();
                        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                                    + "/mobile/placement/placement"))
                                    .timeout(Duration.ofSeconds(10)).GET().build();
                            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                            assertEquals(200, response.statusCode());
                            assertEquals("placement", response.body());
                        }
                    });
        }
    }

    @AfterAll
    static void ac_test_30_the_same_test_ran_in_each_placement() {
        assertEquals(EnumSet.of(Mode.INTERNAL, Mode.LOOPBACK), SEEN);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Host { }
}
