package io.github.rey5137.topolith.tooling.internal.topology;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

import static org.junit.jupiter.api.Assertions.*;

class TopologyGenerationTest {
    @TempDir Path temp;

    @Test
    void ac_topo_24_values_match_selected_topology_and_duplicate_request() throws Exception {
        module("user", "");
        api("payment");
        module("audit", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host:
                    service-id: edge
                    url: http://localhost:8083
                    port: 8083
                    modules:
                      user: {mode: internal, expose: true}
                      payment: {mode: external, service: worker}
                      audit: {mode: none, expose: true, remote: {service-id: audit-service}}
                  worker:
                    service-id: payment-service
                    modules: {payment: {mode: internal, expose: true}}
                """));
        Path properties = generateKubernetes(topology, "host");
        Path service = serviceFile("host");
        Path values = valuesFile("host");
        assertService("host", "edge", "host", 8083);
        assertFalse(Files.exists(serviceFile("worker")));
        assertFalse(Files.exists(valuesFile("worker")));
        Properties generated = load(properties);
        assertEquals(Map.of("topolith", Map.of("modules", Map.of(
                "user", Map.of("mode", generated.getProperty("topolith.modules.user.mode"),
                        "expose", Map.of("enabled", generated.getProperty("topolith.modules.user.expose.enabled"))),
                "payment", Map.of("mode", "external", "remote", Map.of("service-id", "payment-service")),
                "audit", Map.of("mode", "none")))), new Yaml().load(Files.readString(values)));
        assertEquals("payment-service", generated.getProperty("topolith.modules.payment.remote.service-id"));
        byte[] manifest = Files.readAllBytes(service);
        byte[] fragment = Files.readAllBytes(values);
        generateKubernetes(topology, "host");
        assertArrayEquals(manifest, Files.readAllBytes(service));
        assertArrayEquals(fragment, Files.readAllBytes(values));
    }

    @Test
    void ac_topo_23_quotes_every_string_for_yaml_1_1_and_keeps_ports_numeric() throws Exception {
        module("y", "");
        module("n", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host:
                    service-id: y
                    modules:
                      y: {mode: internal, expose: true}
                      n: none
                """));
        generateKubernetes(topology, "host");
        assertService("host", "y", "host", 8080);
        String service = Files.readString(serviceFile("host"));
        assertTrue(service.contains("\"name\": \"y\""), service);
        assertTrue(service.contains("\"app.kubernetes.io/name\": \"host\""), service);
        assertTrue(service.contains("\"port\": 8080"), service);
        assertTrue(service.contains("\"targetPort\": 8080"), service);
        String values = Files.readString(valuesFile("host"));
        assertEquals(Map.of("topolith", Map.of("modules", Map.of("y", Map.of("mode", "internal", "expose",
                Map.of("enabled", "true")), "n", Map.of("mode", "none")))), new Yaml().load(values));
        assertTrue(values.contains("\"y\":"), values);
        assertTrue(values.contains("\"n\":"), values);
        assertTrue(values.contains("\"mode\": \"none\""), values);
    }

    @Test
    void ac_topo_23_shared_service_uses_one_selector_and_same_default_or_explicit_port() throws Exception {
        module("user", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: internal, expose: true}}}
                  replica:
                    service-id: host
                    port: 8080
                    modules: {user: {mode: internal, expose: true}}
                  isolated: {modules: {user: {mode: internal, expose: true}}}
                """));
        generateKubernetes(topology, "host");
        generateKubernetes(topology, "replica");
        generateKubernetes(topology, "isolated");
        assertService("host", "host", "host", 8080);
        assertArrayEquals(Files.readAllBytes(serviceFile("host")), Files.readAllBytes(serviceFile("replica")));
        assertService("isolated", "isolated", "isolated", 8080);
    }

    @Test
    void ac_topo_22_non_serving_selection_creates_nothing_and_removes_only_its_stale_outputs() throws Exception {
        module("user", "");
        var inactive = read("{user: {mode: none, expose: true}}");
        generateKubernetes(inactive, "host");
        assertFalse(Files.exists(serviceFile("host").getParent()));
        assertFalse(Files.exists(valuesFile("host").getParent()));

        var active = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: internal, expose: true}}}
                  peer: {modules: {user: {mode: internal, expose: true}}}
                """));
        generateKubernetes(active, "host");
        generateKubernetes(active, "peer");
        var unexposed = read("{user: internal}");
        generateKubernetes(unexposed, "host");
        generateKubernetes(unexposed, "host");
        assertFalse(Files.exists(serviceFile("host")));
        assertFalse(Files.exists(valuesFile("host")));
        assertTrue(Files.isRegularFile(serviceFile("peer")));
        assertTrue(Files.isRegularFile(valuesFile("peer")));
    }

    @Test
    void ac_topo_25_invalid_service_name_and_selector_fail_with_tl0092() throws Exception {
        module("user", "");
        for (String id : List.of("9edge", "Edge", "edge-", "e".repeat(64))) {
            assertInvalidKubernetesName("host", id, id, "DNS-1035 label");
        }
        for (String name : List.of("-edge", "edge/replica", "edge_", "e".repeat(64))) {
            assertInvalidKubernetesName(name, "edge", name, "Kubernetes label value");
        }
        String name = "A_valid.selector-" + "9".repeat(46);
        String id = "e".repeat(63);
        generateKubernetes(TopologyFile.read(yaml(servingTopology(name, id))), name);
        assertService(name, id, name, 8080);
    }

    @Test
    void ac_topo_25_shared_service_still_requires_a_valid_deployable_label() throws Exception {
        module("user", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  worker: {modules: {user: {mode: internal, expose: true}}}
                  blue/worker: {service-id: worker, modules: {user: {mode: internal, expose: true}}}
                """));
        var failure = assertThrows(TopolithException.class, () -> generateKubernetes(topology, "blue/worker"));
        assertEquals(TopolithCode.TL0092, failure.code());
        assertTrue(failure.getMessage().contains("blue/worker"), failure::getMessage);
        assertTrue(failure.getMessage().contains("Kubernetes label value"), failure::getMessage);
        assertFalse(Files.exists(temp.resolve("topolith")));
    }

    @Test
    void ac_topo_25_incompatible_shared_ports_name_every_member_only_with_kubernetes_enabled() throws Exception {
        module("user", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host: {service-id: edge, modules: {user: {mode: internal, expose: true}}}
                  replica: {service-id: edge, port: 8081, modules: {user: {mode: internal, expose: true}}}
                  standby: {service-id: edge, port: 8081, modules: {user: none}}
                """));
        var failure = assertThrows(TopolithException.class, () -> generateKubernetes(topology, "host"));
        assertEquals(TopolithCode.TL0092, failure.code());
        for (String detail : List.of("service-id 'edge'", "host=8080", "replica=8081", "standby=8081")) {
            assertTrue(failure.getMessage().contains(detail), failure::getMessage);
        }
        assertFalse(Files.exists(serviceFile("host")));
        assertFalse(Files.exists(valuesFile("host")));
        assertTrue(Files.isRegularFile(generate(topology)));
    }

    @Test
    void ac_topo_25_port_mismatch_in_another_group_does_not_fail_an_unrelated_selection() throws Exception {
        module("user", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  a: {service-id: x, modules: {user: {mode: internal, expose: true}}}
                  b: {service-id: x, port: 9090, modules: {user: {mode: internal, expose: true}}}
                  c: {modules: {user: {mode: internal, expose: true}}}
                  d: {modules: {user: internal}}
                """));
        generateKubernetes(topology, "c");
        assertService("c", "c", "c", 8080);
        Files.createDirectories(serviceFile("d").getParent());
        Files.createDirectories(valuesFile("d").getParent());
        Files.writeString(serviceFile("d"), "stale");
        Files.writeString(valuesFile("d"), "stale");
        generateKubernetes(topology, "d");
        assertFalse(Files.exists(serviceFile("d")));
        assertFalse(Files.exists(valuesFile("d")));
        var failure = assertThrows(TopolithException.class, () -> generateKubernetes(topology, "a"));
        assertEquals(TopolithCode.TL0092, failure.code());
        assertTrue(failure.getMessage().contains("a=8080") && failure.getMessage().contains("b=9090"),
                failure::getMessage);
    }

    private void assertInvalidKubernetesName(String name, String id, String invalid, String rule) throws Exception {
        var topology = TopologyFile.read(yaml(servingTopology(name, id)));
        var failure = assertThrows(TopolithException.class, () -> generateKubernetes(topology, name));
        assertEquals(TopolithCode.TL0092, failure.code());
        assertTrue(failure.getMessage().contains("deployable '" + name + "'"), failure::getMessage);
        assertTrue(failure.getMessage().contains("'" + invalid + "'"), failure::getMessage);
        assertTrue(failure.getMessage().contains(rule), failure::getMessage);
        assertFalse(Files.exists(serviceFile(name)));
        assertFalse(Files.exists(valuesFile(name)));
    }

    private static String servingTopology(String name, String id) {
        return """
                version: 1
                deployables:
                  '%s': {service-id: '%s', modules: {user: {mode: internal, expose: true}}}
                """.formatted(name, id);
    }

    private void assertService(String deployable, String id, String selector, int port) throws Exception {
        assertEquals(Map.of("apiVersion", "v1", "kind", "Service", "metadata", Map.of("name", id),
                "spec", Map.of("selector", Map.of("app.kubernetes.io/name", selector),
                        "ports", List.of(Map.of("name", "http", "protocol", "TCP", "port", port, "targetPort", port)))),
                new Yaml().load(Files.readString(serviceFile(deployable))));
    }

    @Test
    void ac_topo_18_none_generation_emits_only_mode_with_implementation_descriptor_present() throws Exception {
        module("user", "");
        Properties properties = load(generate(read(
                "{user: {mode: none, expose: true, remote: {url: http://localhost:8090}}}")));
        assertEquals(java.util.Set.of("topolith.modules.user.mode", "topolith.topology.deployable",
                "topolith.topology.sha256"), properties.stringPropertyNames());
        assertEquals("none", properties.getProperty("topolith.modules.user.mode"));
    }

    @Test
    void ac_topo_07_failed_publication_removes_temporary_file() throws Exception {
        TopologyFile topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host: {modules: {}}
                """));
        Path output = temp.resolve("output");
        Path resource = output.resolve("META-INF/topolith/topology.properties");
        Files.createDirectories(resource);
        Files.writeString(resource.resolve("keep"), "blocked");
        assertThrows(IOException.class,
                () -> TopologyGeneration.write(topology, "host", ClassPathModel.read(List.of()), output));
        try (var files = Files.list(resource.getParent())) {
            assertEquals(List.of(resource), files.toList());
        }
        assertEquals("blocked", Files.readString(resource.resolve("keep")));
    }

    @Test
    void ac_topo_07_selected_properties_metadata_and_duplicate_request_are_repeatable() throws Exception {
        Path file = yaml("""
                version: 1
                deployables:
                  host:
                    url: http://host
                    service-id: host-location
                    port: 9090
                    modules:
                      user: {mode: internal, expose: false}
                      payment: {mode: external, service: worker}
                      order: {mode: external, service: order-worker}
                      disabled: {mode: none, expose: true, remote: {url: http://unused}}
                  worker:
                    modules:
                      payment: {mode: internal, expose: true}
                      other: internal
                  order-worker:
                    url: '${ORDER_URL}'
                    modules:
                      order: {mode: internal, expose: true}
                """);
        module("user", "");
        for (String id : List.of("payment", "order", "disabled")) api(id);
        var topology = TopologyFile.read(file);
        Path output = generate(topology);
        byte[] first = Files.readAllBytes(output);
        var properties = load(output);
        assertEquals(9, properties.size());
        assertEquals("internal", properties.getProperty("topolith.modules.user.mode"));
        assertEquals("false", properties.getProperty("topolith.modules.user.expose.enabled"));
        assertEquals("external", properties.getProperty("topolith.modules.payment.mode"));
        assertEquals("worker", properties.getProperty("topolith.modules.payment.remote.service-id"));
        assertEquals("${ORDER_URL}", properties.getProperty("topolith.modules.order.remote.url"));
        assertEquals("none", properties.getProperty("topolith.modules.disabled.mode"));
        assertEquals("host", properties.getProperty("topolith.topology.deployable"));
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))),
                properties.getProperty("topolith.topology.sha256"));
        assertArrayEquals(first, Files.readAllBytes(generate(topology)));
        List<String> lines = Files.readAllLines(output);
        assertEquals(lines.stream().sorted().toList(), lines);
        assertTrue(lines.stream().noneMatch(line -> line.startsWith("#") || line.startsWith("!")));
        assertTrue(properties.stringPropertyNames().stream().noneMatch(key -> key.contains("other")));
        assertEquals(List.of("topolith.modules.disabled.mode"), properties.stringPropertyNames().stream()
                .filter(key -> key.startsWith("topolith.modules.disabled.")).toList());
    }

    @Test
    void ac_topo_07_properties_escaping_round_trips_unicode_and_control_characters() throws Exception {
        Path file = yaml("""
                version: 1
                deployables:
                  host:
                    modules:
                      user:
                        mode: external
                        remote:
                          url: " leading\\tvalue\\n\\r\\f\\\\:=#! 名 "
                """);
        api("user");
        var topology = TopologyFile.read(file);
        var properties = load(generate(topology));
        topology.resolvedProperties("host").forEach((key, value) -> assertEquals(value, properties.getProperty(key)));
        assertEquals(4, properties.size());
    }

    @Test
    void ac_topo_08_standalone_host_lists_module_and_api_only_discoveries() throws Exception {
        module("user", "");
        api("payment");
        var failure = invalid("{}", TopolithCode.TL0086);
        assertEquals(2, failure.diagnostics().size());
        assertTrue(failure.getMessage().contains("user"));
        assertTrue(failure.getMessage().contains("payment"));
        assertFalse(Files.exists(resource()));
    }

    @Test
    void ac_topo_08_explicit_none_satisfies_both_descriptor_discoveries() throws Exception {
        module("user", "");
        api("payment");
        assertTrue(Files.isRegularFile(generate(read("{user: none, payment: none}"))));
    }

    @Test
    void ac_topo_09_unknown_module_fails_in_every_mode() throws Exception {
        for (Mode mode : Mode.values()) {
            var failure = invalid("{unknown: " + mode.id() + "}", TopolithCode.TL0087);
            assertTrue(failure.getMessage().contains("unknown"));
            assertTrue(failure.getMessage().contains("descriptor"));
        }
        assertFalse(Files.exists(resource()));
    }

    @Test
    void ac_topo_09_api_only_requires_implementation_for_internal_and_loopback() throws Exception {
        api("user");
        for (String mode : List.of("internal", "loopback")) {
            var failure = invalid("{user: " + mode + "}", TopolithCode.TL0087);
            assertTrue(failure.getMessage().contains("implementation artifact"));
        }
        for (String mode : List.of("external", "none")) {
            assertTrue(Files.isRegularFile(generate(read("{user: " + mode + "}"))));
        }
    }

    @Test
    void ac_topo_10_internal_requires_none_names_both_modules_and_deployable() throws Exception {
        module("user", "payment");
        module("payment", "");
        var failure = invalid("{user: internal, payment: none}", TopolithCode.TL0089);
        assertTrue(failure.getMessage().contains("module 'user'"));
        assertTrue(failure.getMessage().contains("requires module 'payment'"));
        assertFalse(Files.exists(resource()));
    }

    @Test
    void ac_topo_10_required_internal_or_external_passes() throws Exception {
        module("user", "payment");
        module("payment", "");
        for (String mode : List.of("internal", "external")) {
            assertTrue(Files.isRegularFile(generate(read("{user: internal, payment: " + mode + "}"))));
        }
        assertTrue(Files.isRegularFile(generate(read("{user: loopback, payment: none}"))));
    }

    @Test
    void ac_topo_08_09_10_reports_all_selected_class_path_violations() throws Exception {
        module("user", "payment");
        module("payment", "");
        api("unlisted");
        var failure = invalid("{user: internal, payment: none, missing: none}", TopolithCode.TL0086);
        assertEquals(List.of(TopolithCode.TL0086, TopolithCode.TL0087, TopolithCode.TL0089),
                failure.diagnostics().stream().map(diagnostic -> diagnostic.code()).toList());
    }

    @Test
    void ac_topo_11_other_deployables_need_no_build_output() throws Exception {
        module("user", "");
        var topology = TopologyFile.read(yaml("""
                version: 1
                deployables:
                  host: {modules: {user: internal}}
                  worker: {modules: {payment: internal}}
                """));
        assertTrue(Files.isRegularFile(generate(topology)));
    }

    @Test
    void ac_topo_11_invalid_other_deployables_fail_file_checks_before_emission() throws Exception {
        for (String modules : List.of("{payment: {mode: invalid}}", "{payment: {mode: external, service: absent}}")) {
            Path file = yaml("version: 1\ndeployables:\n  host: {modules: {}}\n  worker: {modules: " + modules + "}\n");
            var failure = assertThrows(TopolithException.class, () -> generate(TopologyFile.read(file)));
            assertEquals(modules.contains("invalid") ? TopolithCode.TL0085 : TopolithCode.TL0088, failure.code());
            assertTrue(failure.getMessage().contains("worker"));
            assertFalse(Files.exists(resource()));
        }
    }

    private TopolithException invalid(String modules, TopolithCode code) throws Exception {
        var topology = read(modules);
        var failure = assertThrows(TopolithException.class, () -> generate(topology));
        assertEquals(code, failure.code());
        for (var diagnostic : failure.diagnostics()) {
            assertTrue(diagnostic.description().contains(topology.file().toString()));
            assertTrue(diagnostic.description().contains("deployable 'host'"));
            assertFalse(diagnostic.action().isBlank());
        }
        return failure;
    }

    private TopologyFile read(String modules) throws Exception {
        return TopologyFile.read(yaml("version: 1\ndeployables:\n  host: {modules: " + modules + "}\n"));
    }

    private Path yaml(String contents) throws Exception {
        return Files.writeString(temp.resolve("topology.yml"), contents);
    }

    private void module(String id, String requires) throws Exception {
        descriptor("modules", id, "format-version=1\napi-version=1\nid=" + id + "\npackage=example." + id
                + "\nrequires=" + requires + "\n");
    }

    private void api(String id) throws Exception {
        descriptor("apis", id, "format-version=1\napi-version=1\nid=" + id + "\napi-packages=example.contract\n");
    }

    private Path descriptor(String kind, String id, String contents) throws Exception {
        Path file = temp.resolve("classes/META-INF/topolith/" + kind + "/" + id + ".properties");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, contents);
    }

    private Path generate(TopologyFile topology) throws Exception {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        return TopologyGeneration.write(topology, "host", ClassPathModel.read(List.of(classes)),
                temp.resolve("output"));
    }

    private Path resource() { return temp.resolve("output/META-INF/topolith/topology.properties"); }

    private Path generateKubernetes(TopologyFile topology, String deployable) throws Exception {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        return TopologyGeneration.write(topology, deployable, ClassPathModel.read(List.of(classes)),
                temp.resolve("output"), temp.resolve("topolith"));
    }

    private Path serviceFile(String deployable) {
        return temp.resolve("topolith/kubernetes/" + deployable + "-service.yaml");
    }

    private Path valuesFile(String deployable) {
        return temp.resolve("topolith/helm/" + deployable + "-values.yaml");
    }

    private Properties load(Path file) throws Exception {
        var properties = new Properties();
        try (var in = Files.newInputStream(file)) { properties.load(in); }
        return properties;
    }
}
