package io.github.rey5137.topolith.tooling.internal.topology;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

import static org.junit.jupiter.api.Assertions.*;

class TopologyFileTest {
    @TempDir
    Path temp;

    @Test
    void ac_topo_01_reads_version_deployables_and_optional_metadata() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    service-id: host-service
                    url: ${HOST_URL}
                    port: 8080
                    modules:
                      user: {mode: internal, expose: true}
                      payment: {mode: external, remote: {url: '${PAYMENT_URL}'}}
                      order: {mode: external, remote: {service-id: order-service}}
                  worker:
                    modules: {}
                """);
        assertEquals(1, topology.version());
        var host = topology.deployable("host");
        assertEquals("host-service", host.serviceId());
        assertEquals("${HOST_URL}", host.url());
        assertEquals(8080, host.port());
        assertEquals(new TopologyFile.Module(Mode.INTERNAL, true, null, null), host.modules().get("user"));
        assertEquals(new TopologyFile.Remote("${PAYMENT_URL}", null), host.modules().get("payment").remote());
        assertEquals(new TopologyFile.Remote(null, "order-service"), host.modules().get("order").remote());
        var worker = topology.deployable("worker");
        assertEquals("worker", worker.serviceId());
        assertNull(worker.url());
        assertNull(worker.port());
        assertTrue(worker.modules().isEmpty());
    }

    @Test
    void ac_topo_01_shorthand_matches_maps_and_uses_core_mode_parsing() throws Exception {
        for (Mode mode : Mode.values()) {
            var topology = read(topology("{short: ' " + mode.name() + " ', full: {mode: " + mode.id() + "}}"));
            var modules = topology.deployable("host").modules();
            assertEquals(modules.get("full"), modules.get("short"));
            assertEquals(mode, modules.get("short").mode());
        }
    }

    @Test
    void ac_topo_01_keeps_service_and_optional_false_exposure_in_the_model() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, expose: false, service: user-service}}}
                  user-service: {modules: {user: {mode: internal, expose: true}}}
                """);
        assertEquals(new TopologyFile.Module(Mode.EXTERNAL, false, "user-service", null),
                topology.deployable("host").modules().get("user"));
    }

    @Test
    void ac_topo_01_model_maps_are_immutable_and_repeat_reads_match() throws Exception {
        Path file = write(topology("{user: internal}"));
        var topology = TopologyFile.read(file);
        assertEquals(topology, TopologyFile.read(file));
        assertThrows(UnsupportedOperationException.class, () -> topology.deployables().clear());
        assertThrows(UnsupportedOperationException.class, () -> topology.deployable("host").modules().clear());
    }

    @Test
    void ac_topo_04_unreadable_and_malformed_yaml_fail_with_a_fix() throws Exception {
        assertInvalid(temp.resolve("missing.yml"));
        assertInvalid(temp);
        for (String yaml : List.of("version: [", "version: 1\ndeployables: {host: [}",
                "version: 1\ndeployables: {}\n---\nversion: 1", "!!java.net.URL ['http://localhost']")) {
            assertInvalid(write(yaml));
        }
    }

    @Test
    void ac_topo_04_requires_version_one_and_root_maps() throws Exception {
        for (String yaml : List.of("", "[]", "null", "deployables: {}", "version: null\ndeployables: {}",
                "version: 2\ndeployables: {}", "version: '1'\ndeployables: {}", "version: 1.0\ndeployables: {}",
                "version: 1", "version: 1\ndeployables: []", "version: 1\ndeployables: null")) {
            assertInvalid(write(yaml));
        }
        assertTrue(read("version: 1\ndeployables: {}").deployables().isEmpty());
    }

    @Test
    void ac_topo_04_unknown_keys_fail_at_every_schema_level() throws Exception {
        assertInvalid(write("version: 1\ndeployables: {}\ntimeout: 10"), "timeout");
        assertInvalid(write("version: 1\ndeployables: {host: {modules: {}, retries: 2}}"), "host", "retries");
        assertInvalid(write(topology("{user: {mode: external, timeout: 10}}")), "host", "user", "timeout");
        assertInvalid(write(topology("{user: {mode: external, remote: {url: '${USER_URL}', retries: 2}}}")),
                "host", "user", "remote", "retries");
        assertInvalid(write("version: 1\ndeployables: {}\n1: value"), "unknown key");
    }

    @Test
    void ac_topo_04_duplicate_keys_fail_at_every_schema_level() throws Exception {
        for (String yaml : List.of(
                "version: 1\nversion: 1\ndeployables: {}",
                "version: 1\ndeployables: {}\ndeployables: {}",
                "version: 1\ndeployables: {host: {modules: {}}, host: {modules: {}}}",
                "version: 1\ndeployables: {host: {modules: {}, modules: {}}}",
                "version: 1\ndeployables: {host: {modules: {}, service-id: a, service-id: b}}",
                topology("{user: internal, user: internal}"),
                topology("{user: {mode: internal, mode: external}}"),
                topology("{user: {mode: external, remote: {url: a, url: b}}}"))) {
            assertInvalid(write(yaml), "duplicate");
        }
        assertInvalid(write(topology("{user: {mode: internal, mode: none}}")), "host", "user");
        assertInvalid(write(topology("{user: internal, user: none}")), "host", "user");
    }

    @Test
    void ac_topo_04_rejects_single_merge_keys_before_yaml_flattening() throws Exception {
        assertInvalid(write("<<: {version: 1, deployables: {}}"), "root:", "YAML merge key '<<'");
        assertInvalid(write(topology("{user: {<<: {mode: none}, mode: internal}}")),
                "root.deployables.host.modules.user:", "YAML merge key '<<'");
    }

    @Test
    void ac_topo_04_rejects_nested_merge_keys_in_sequence_item_mappings() throws Exception {
        assertInvalid(write(topology("{user: [{<<: {mode: none}}]}")),
                "root.deployables.host.modules.user:", "YAML merge key '<<'");
    }

    @Test
    void ac_topo_04_rejects_merge_keys_in_nested_mappings_used_as_keys() throws Exception {
        assertInvalid(write(topology("{? {<<: {module: user}} : internal}")),
                "root.deployables.host.modules.[key]:", "YAML merge key '<<'");
    }

    @Test
    void ac_topo_01_accepts_anchors_and_aliases_without_merge_keys() throws Exception {
        var topology = read(topology("{user: &served {mode: internal, expose: true}, payment: *served}"));
        var modules = topology.deployable("host").modules();
        assertEquals(new TopologyFile.Module(Mode.INTERNAL, true, null, null), modules.get("user"));
        assertEquals(modules.get("user"), modules.get("payment"));
    }

    @Test
    void ac_topo_04_deployable_and_module_maps_and_ids_are_checked() throws Exception {
        for (String deployables : List.of("{host: null}", "{host: []}", "{host: {}}",
                "{host: {modules: null}}", "{host: {modules: []}}", "{1: {modules: {}}}",
                "{'': {modules: {}}}", "{null: {modules: {}}}")) {
            assertInvalid(write("version: 1\ndeployables: " + deployables));
        }
        for (String modules : List.of("{1: internal}", "{'': internal}", "{null: internal}", "{user: null}",
                "{user: []}", "{user: false}", "{user: 1}")) {
            assertInvalid(write(topology(modules)), "host");
        }
    }

    @Test
    void ac_topo_04_missing_and_invalid_modes_fail_with_module_context() throws Exception {
        for (String module : List.of("{}", "{expose: true}", "{mode: null}", "{mode: true}", "{mode: 1}",
                "{mode: []}", "{mode: ''}", "{mode: unknown}", "unknown")) {
            assertInvalid(write(topology("{user: " + module + "}")), "host", "user", "mode");
        }
    }

    @Test
    void ac_topo_04_expose_must_be_boolean() throws Exception {
        for (String value : List.of("null", "'true'", "1", "[]", "{}")) {
            assertInvalid(write(topology("{user: {mode: internal, expose: " + value + "}}")),
                    "host", "user", "expose");
        }
    }

    @Test
    void ac_topo_04_optional_metadata_and_locations_have_schema_types() throws Exception {
        for (String value : List.of("null", "true", "1", "[]", "{}", "''")) {
            for (String key : List.of("url", "service-id")) {
                assertInvalid(write("version: 1\ndeployables: {host: {modules: {}, " + key + ": " + value + "}}"),
                        "host", key);
                assertInvalid(write(topology("{user: {mode: external, remote: {" + key + ": " + value + "}}}")),
                        "host", "user", key);
            }
            assertInvalid(write(topology("{user: {mode: external, service: " + value + "}}")),
                    "host", "user", "service");
        }
        for (String value : List.of("null", "true", "'8080'", "1.5", "[]", "{}")) {
            assertInvalid(write("version: 1\ndeployables: {host: {modules: {}, port: " + value + "}}"),
                    "host", "port");
        }
    }

    @Test
    void ac_topo_04_port_must_be_in_range() throws Exception {
        String topology = "version: 1\ndeployables: {host: {modules: {}, port: %s}}";
        for (String port : List.of("-1", "0", "65536", "2147483648", "9223372036854775808")) {
            assertInvalid(write(topology.formatted(port)), "host", "port must be between 1 and 65535");
        }
        for (int port : List.of(1, 65535)) {
            assertEquals(port, read(topology.formatted(port)).deployable("host").port());
        }
    }

    @Test
    void ac_topo_04_remote_requires_a_mapping_and_location() throws Exception {
        for (String remote : List.of("null", "'service'", "[]", "{}")) {
            assertInvalid(write(topology("{user: {mode: external, remote: " + remote + "}}")),
                    "host", "user", "remote");
        }
    }

    @Test
    void ac_topo_04_conflicting_location_forms_fail() throws Exception {
        assertInvalid(write(topology("{user: {mode: external, service: worker, remote: {url: '${USER_URL}'}}}")),
                "host", "user", "service", "remote");
        assertInvalid(write(topology("{user: {mode: external, remote: {url: '${USER_URL}', service-id: worker}}}")),
                "host", "user", "url", "service-id");
        assertInvalid(write(topology("{user: {mode: none, service: null, remote: null}}")),
                "host", "user", "service", "remote");
    }

    @Test
    void ac_topo_04_schema_validation_covers_unselected_deployables() throws Exception {
        assertInvalid(write("""
                version: 1
                deployables:
                  host: {modules: {user: internal}}
                  worker: {modules: {payment: {mode: invalid}}}
                """), "worker", "payment", "mode");
    }

    @Test
    void ac_topo_04_selected_deployable_must_exist() throws Exception {
        Path file = write(topology("{user: internal}"));
        var topology = TopologyFile.read(file);
        var failure = assertThrows(TopolithException.class, () -> topology.deployable("missing"));
        assertDiagnostic(file, failure, "missing");
        assertEquals(Mode.INTERNAL, topology.deployable("host").modules().get("user").mode());
    }

    @Test
    void ac_topo_04_duplicate_merge_keys_fail_with_a_fix() throws Exception {
        assertInvalid(write(topology("{user: {<<: {mode: internal}, <<: {mode: none}}}")),
                "duplicate", "host", "user");
    }

    @Test
    void ac_topo_04_yaml_scalar_construction_failures_are_coded() throws Exception {
        assertInvalid(write("version: !!int nope\ndeployables: {}"), "cannot read valid YAML");
    }

    private String topology(String modules) {
        return "version: 1\ndeployables: {host: {modules: " + modules + "}}";
    }

    private Path write(String yaml) throws Exception {
        return Files.writeString(temp.resolve("topology.yml"), yaml);
    }

    private TopologyFile read(String yaml) throws Exception {
        return TopologyFile.read(write(yaml));
    }

    private void assertInvalid(Path file, String... details) {
        var failure = assertThrows(TopolithException.class, () -> TopologyFile.read(file));
        assertDiagnostic(file, failure, details);
    }

    private void assertDiagnostic(Path file, TopolithException failure, String... details) {
        assertEquals(TopolithCode.TL0085, failure.code());
        assertTrue(failure.getMessage().startsWith("TL0085:"), failure.getMessage());
        assertTrue(failure.getMessage().contains(file.toString()), failure.getMessage());
        assertFalse(failure.diagnostics().getFirst().action().isBlank());
        for (String detail : details) assertTrue(failure.getMessage().contains(detail), failure.getMessage());
    }
}
