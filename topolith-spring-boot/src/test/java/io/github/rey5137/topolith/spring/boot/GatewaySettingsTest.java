package io.github.rey5137.topolith.spring.boot;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.fixture.host.Hosts.Host;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The gateway keys without topolith-spring-cloud-gateway and SCG Server MVC on the class path (R-AUD-03); the checks
 * that need both present are in that module's tests.
 */
class GatewaySettingsTest {
    @TempDir
    Path root;

    @BeforeEach
    void descriptor() throws Exception {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName("example.sample")
                    .apiVersion("1.0.0").audiences(Set.of("mobile")).build(), out);
        }
    }

    @Test
    void ac_aud_15_indexed_filter_lists_keep_shortcut_arguments_and_none_has_no_filters() {
        var module = ModuleDescriptor.builder("sample").packageName("example.sample").apiVersion("1.0.0")
                .audiences(Set.of("mobile")).build();
        var binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "topolith.audiences.mobile.gateway.enabled", "true",
                "topolith.audiences.mobile.gateway.path", "/api/mobile",
                "topolith.audiences.mobile.gateway.filters[0]", "AddRequestHeader=X-Audience, mobile",
                "topolith.audiences.mobile.gateway.modules.sample.filters[0]", "StripPrefix=1")));
        var problems = new ArrayList<Diagnostic>();
        var topology = Topology.resolve(List.of(module), List.of(), Map.of("sample", "internal"), null);
        var route = GatewaySettings.bind(binder, topology, List.of(module), Map.of("mobile", "/mobile"), problems)
                .get(0);
        assertEquals(List.of("AddRequestHeader=X-Audience, mobile"), route.audienceFilters());
        assertEquals(List.of("StripPrefix=1"), route.moduleFilters());
        assertTrue(problems.isEmpty());

        topology = Topology.resolve(List.of(module), List.of(), Map.of("sample", "none"), null);
        problems.clear();
        route = GatewaySettings.bind(binder, topology, List.of(module), Map.of("mobile", "/mobile"), problems).get(0);
        assertEquals(List.of("AddRequestHeader=X-Audience, mobile"), route.audienceFilters()); // resolved, D-167
        assertTrue(route.moduleFilters().isEmpty());
        assertEquals(TopolithCode.TL0055, problems.get(0).code());
    }

    @Test
    void ac_aud_13_an_enabled_gateway_without_the_gateway_module_fails_naming_it() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=true").run(context -> {
                TopolithException failure = LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0056,
                        "topolith-spring-cloud-gateway is not on the classpath");
                // neither is SCG Server MVC, and the host is not a web application; the gateway module's tests hide
                // each one alone
                assertEquals(3, failure.diagnostics().size(), failure.getMessage());
                assertTrue(failure.getMessage().contains("spring-cloud-starter-gateway-server-webmvc"));
                assertTrue(failure.getMessage().contains("a Topolith gateway needs Spring MVC"));
            });
        }
    }

    @Test
    void ac_aud_12_a_disabled_gateway_reads_none_of_its_keys() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=false",
                    "topolith.audiences.mobile.gateway.path=relative",
                    "topolith.audiences.mobile.gateway.modules.absent.path=/x").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(List.of(),
                                context.getBean(TopologyResolver.Resolution.class).gatewayRoutes());
                    });
        }
    }

    @Test
    void ac_aud_12_an_invalid_enabled_value_fails() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=maybe").run(context ->
                    LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0052, "gateway.enabled"));
        }
    }

    @Test
    void ac_aud_18_max_body_size_defaults_to_256_kib_binds_a_data_size_and_fails_when_invalid() {
        var module = ModuleDescriptor.builder("sample").packageName("example.sample").apiVersion("1.0.0")
                .audiences(Set.of("mobile")).build();
        var topology = Topology.resolve(List.of(module), List.of(), Map.of("sample", "internal"), null);
        Map<String, Long> expected = new java.util.LinkedHashMap<>();
        expected.put("", 256L * 1024);
        expected.put("1MB", 1024L * 1024);
        expected.put("0", 0L);
        expected.put("lots", null);
        expected.put("-1", null);
        expected.forEach((value, size) -> {
            Map<String, String> keys = new java.util.HashMap<>(Map.of("topolith.audiences.mobile.gateway.enabled",
                    "true", "topolith.audiences.mobile.gateway.path", "/api/mobile"));
            if (!value.isEmpty()) {
                keys.put("topolith.audiences.mobile.gateway.max-body-size", value);
            }
            var problems = new ArrayList<Diagnostic>();
            var route = GatewaySettings.bind(new Binder(new MapConfigurationPropertySource(keys)), topology,
                    List.of(module), Map.of("mobile", "/mobile"), problems).get(0);
            if (size == null) {
                assertEquals(TopolithCode.TL0052, problems.get(0).code(), value);
                assertTrue(problems.get(0).toString().contains("gateway.max-body-size"), problems.toString());
            } else {
                assertTrue(problems.isEmpty(), problems.toString());
                assertEquals(size, route.maxBodySize(), value);
            }
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"/a/../b", "/a//b", "/a;x", "/a%2Fb", "/a b", "/a#b",
            "/./a", "/caf\u00e9", "/a-b/c_d.e~"})
    void ac_aud_09_client_prefixes_use_the_same_literal_segment_rule(String path) {
        var module = ModuleDescriptor.builder("sample").packageName("example.sample").apiVersion("1.0.0")
                .audiences(Set.of("mobile")).build();
        var topology = Topology.resolve(List.of(module), List.of(), Map.of("sample", "internal"), null);
        boolean valid = path.equals("/a-b/c_d.e~");
        for (String key : List.of("gateway.path", "gateway.modules.sample.path")) {
            var problems = new ArrayList<Diagnostic>();
            GatewaySettings.bind(new Binder(new MapConfigurationPropertySource(Map.of(
                    "topolith.audiences.mobile.gateway.enabled", "true", "topolith.audiences.mobile." + key, path))),
                    topology, List.of(module), Map.of("mobile", "/mobile"), problems);
            if (valid) {
                assertTrue(problems.isEmpty(), problems.toString());
            } else {
                assertEquals(TopolithCode.TL0053, problems.get(0).code(), key + " " + path);
            }
        }
    }

    private ApplicationContextRunner runner(ClassLoader loader) {
        return new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=none",
                        "topolith.audiences.mobile.path=/mobile");
    }
}
