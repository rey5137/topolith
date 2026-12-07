package io.github.rey5137.topolith.tooling.internal.topology;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

import static org.junit.jupiter.api.Assertions.*;

class TopologyResolutionTest {
    @TempDir
    Path temp;

    @Test
    void ac_topo_02_service_uses_explicit_service_id_or_deployable_name() throws Exception {
        for (String metadata : List.of("service-id: user-service", "")) {
            var topology = read(withTarget("{user: {mode: internal, expose: true}}", metadata));
            assertEquals(Map.of("topolith.modules.user.mode", "external",
                            "topolith.modules.user.remote.service-id", metadata.isEmpty() ? "worker" : "user-service"),
                    topology.resolvedProperties("host"));
        }
    }

    @Test
    void ac_topo_02_service_resolution_is_independent_of_declaration_order() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  worker: {modules: {user: {mode: internal, expose: true}}}
                  host: {modules: {user: {mode: external, service: worker}}}
                  second-host: {modules: {user: {mode: external, service: worker}}}
                """);
        assertEquals(topology.resolvedProperties("host"), topology.resolvedProperties("second-host"));
        assertEquals("worker", topology.resolvedProperties("host").get("topolith.modules.user.remote.service-id"));
    }

    @Test
    void ac_topo_02_discovery_resolves_a_replica_group_serving_every_referenced_module() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    modules:
                      user: {mode: external, service: worker}
                      payment: {mode: external, service: replica}
                  worker:
                    service-id: commerce
                    modules: &served
                      user: {mode: internal, expose: true}
                      payment: {mode: internal, expose: true}
                  replica: {service-id: commerce, modules: *served}
                """);
        var properties = topology.resolvedProperties("host");
        assertEquals("commerce", properties.get("topolith.modules.user.remote.service-id"));
        assertEquals("commerce", properties.get("topolith.modules.payment.remote.service-id"));
    }

    @Test
    void ac_topo_02_unreached_discovery_ids_do_not_require_matching_modules() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    modules:
                      user: {mode: external, remote: {service-id: commerce}}
                      payment: {mode: external, remote: {url: '${PAYMENT_URL}'}}
                  worker: {service-id: commerce, modules: {user: none}}
                  replica: {service-id: commerce, modules: {payment: internal}}
                """);
        var properties = topology.resolvedProperties("host");
        assertEquals("commerce", properties.get("topolith.modules.user.remote.service-id"));
        assertEquals("${PAYMENT_URL}", properties.get("topolith.modules.payment.remote.url"));
    }

    @Test
    void ac_topo_03_target_url_takes_precedence_and_keeps_placeholders_verbatim() throws Exception {
        var topology = read(withTarget("{user: {mode: internal, expose: true}}", """
                service-id: user-service
                url: ${USER_URL:http://localhost:8080}
                port: 8080
                """));
        assertEquals(Map.of("topolith.modules.user.mode", "external",
                        "topolith.modules.user.remote.url", "${USER_URL:http://localhost:8080}"),
                topology.resolvedProperties("host"));
    }

    @Test
    void ac_topo_03_url_target_does_not_reach_a_discovery_group() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker:
                    service-id: commerce
                    url: ${USER_URL}
                    modules: {user: {mode: internal, expose: true}}
                  replica: {service-id: commerce, modules: {user: none}}
                """);
        assertEquals(Map.of("topolith.modules.user.mode", "external",
                        "topolith.modules.user.remote.url", "${USER_URL}"), topology.resolvedProperties("host"));
    }

    @Test
    void ac_topo_02_url_only_deployable_does_not_join_a_group_with_its_name() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker: {service-id: commerce, modules: {user: {mode: internal, expose: true}}}
                  commerce: {url: '${USER_URL}', modules: {user: none}}
                """);
        assertEquals("commerce", topology.resolvedProperties("host").get("topolith.modules.user.remote.service-id"));
    }

    @Test
    void ac_topo_03_explicit_outside_locations_need_no_deployable() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    modules:
                      user: {mode: external, remote: {url: '${USER_URL}'}}
                      payment: {mode: external, remote: {service-id: payment-service}}
                """);
        assertEquals(Map.of("topolith.modules.user.mode", "external",
                        "topolith.modules.user.remote.url", "${USER_URL}",
                        "topolith.modules.payment.mode", "external",
                        "topolith.modules.payment.remote.service-id", "payment-service"),
                topology.resolvedProperties("host"));
    }

    @Test
    void ac_topo_03_path_override_reads_the_requested_file() throws Exception {
        Path defaultFile = Files.writeString(temp.resolve("topology.yml"),
                withTarget("{user: {mode: internal, expose: true}}", "service-id: default-service"));
        Path overrideFile = Files.writeString(temp.resolve("override.yml"),
                withTarget("{user: {mode: internal, expose: true}}", "url: ${USER_URL}"));
        var requested = TopologyFile.read(overrideFile);
        assertEquals(overrideFile, requested.file());
        assertEquals(Map.of("topolith.modules.user.mode", "external",
                        "topolith.modules.user.remote.url", "${USER_URL}"), requested.resolvedProperties("host"));
        assertEquals("default-service", TopologyFile.read(defaultFile).resolvedProperties("host")
                .get("topolith.modules.user.remote.service-id"));
    }

    @Test
    void ac_topo_01_resolved_properties_flatten_exposure_and_include_every_mode() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    service-id: host-service
                    url: ${HOST_URL}
                    port: 8080
                    modules:
                      user: {mode: internal, expose: true}
                      payment: {mode: external, expose: false, remote: {service-id: payment-service}}
                      order: loopback
                      disabled: none
                """);
        assertEquals(Map.of("topolith.modules.user.mode", "internal",
                        "topolith.modules.user.expose.enabled", "true",
                        "topolith.modules.payment.mode", "external",
                        "topolith.modules.payment.expose.enabled", "false",
                        "topolith.modules.payment.remote.service-id", "payment-service",
                        "topolith.modules.order.mode", "loopback",
                        "topolith.modules.disabled.mode", "none"), topology.resolvedProperties("host"));
    }

    @Test
    void ac_topo_01_none_emits_only_mode_despite_exposure_and_location_settings() throws Exception {
        var topology = read("""
                version: 1
                deployables:
                  host:
                    modules:
                      user: {mode: none, expose: true, service: worker}
                      payment: {mode: none, expose: true, remote: {url: '${PAYMENT_URL}'}}
                      order: {mode: none, expose: false, remote: {service-id: order-service}}
                  worker: {modules: {user: {mode: internal, expose: true}}}
                """);
        assertEquals(Map.of("topolith.modules.user.mode", "none", "topolith.modules.payment.mode", "none",
                "topolith.modules.order.mode", "none"), topology.resolvedProperties("host"));
    }

    @Test
    void ac_topo_02_resolved_properties_are_immutable_repeatable_and_selected() throws Exception {
        Path file = Files.writeString(temp.resolve("topology.yml"),
                withTarget("{user: {mode: internal, expose: true}}", "service-id: user-service"));
        var topology = TopologyFile.read(file);
        Map<String, String> first = topology.resolvedProperties("host");
        assertEquals(first, topology.resolvedProperties("host"));
        assertEquals(first, TopologyFile.read(file).resolvedProperties("host"));
        assertThrows(UnsupportedOperationException.class, () -> first.clear());
        assertEquals(Map.of("topolith.modules.user.mode", "internal",
                "topolith.modules.user.expose.enabled", "true"), topology.resolvedProperties("worker"));
        assertNull(topology.deployable("host").modules().get("user").remote());
    }

    @Test
    void ac_topo_01_empty_module_map_yields_no_properties() throws Exception {
        assertTrue(read("version: 1\ndeployables: {host: {modules: {}}}").resolvedProperties("host").isEmpty());
    }

    @Test
    void ac_topo_04_resolved_properties_reject_an_absent_selected_deployable() throws Exception {
        var topology = read("version: 1\ndeployables: {host: {modules: {}}}");
        var failure = assertThrows(TopolithException.class, () -> topology.resolvedProperties("missing"));
        assertEquals(TopolithCode.TL0085, failure.code());
        assertTrue(failure.getMessage().contains(topology.file().toString()));
        assertTrue(failure.getMessage().contains("missing"));
        assertFalse(failure.diagnostics().getFirst().action().isBlank());
    }

    @Test
    void ac_topo_05_unknown_service_target_fails_with_caller_module_target_and_fix() throws Exception {
        assertInvalidTarget("version: 1\ndeployables: {host: {modules: {user: {mode: external, service: worker}}}}");
    }

    @Test
    void ac_topo_05_target_must_list_the_callers_module() throws Exception {
        assertInvalidTarget(withTarget("{}", ""));
        assertInvalidTarget(withTarget("{payment: {mode: internal, expose: true}}", ""));
    }

    @Test
    void ac_topo_05_external_loopback_and_none_targets_fail_even_when_exposed() throws Exception {
        for (String mode : List.of("external", "loopback", "none")) {
            assertInvalidTarget(withTarget("{user: {mode: " + mode + ", expose: true}}", ""));
        }
    }

    @Test
    void ac_topo_05_internal_target_requires_explicit_true_exposure() throws Exception {
        for (String module : List.of("internal", "{mode: internal}", "{mode: internal, expose: false}")) {
            assertInvalidTarget(withTarget("{user: " + module + "}", ""));
        }
    }

    @Test
    void ac_topo_05_mixed_discovery_group_names_every_failing_member() throws Exception {
        assertInvalidTarget("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker: {service-id: commerce, modules: {user: {mode: internal, expose: true}}}
                  missing: {service-id: commerce, modules: {}}
                  disabled: {service-id: commerce, modules: {user: none}}
                  direct:
                    service-id: commerce
                    url: ${USER_URL}
                    modules: {user: {mode: internal, expose: false}}
                """, "service target 'worker' resolves to service-id 'commerce'",
                "[missing, disabled, direct]");
    }

    @Test
    void ac_topo_05_default_deployable_name_participates_in_referenced_discovery_groups() throws Exception {
        assertInvalidTarget("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker: {service-id: commerce, modules: {user: {mode: internal, expose: true}}}
                  commerce: {modules: {user: none}}
                """, "service target 'worker' resolves to service-id 'commerce'", "[commerce]");
        assertInvalidTarget("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker: {modules: {user: {mode: internal, expose: true}}}
                  replica: {service-id: worker, modules: {user: none}}
                """, "service target 'worker' resolves to service-id 'worker'", "[replica]");
    }

    @Test
    void ac_topo_05_references_use_deployable_names_not_service_ids() throws Exception {
        assertInvalidTarget("""
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  other: {service-id: worker, modules: {user: {mode: internal, expose: true}}}
                """);
    }

    @Test
    void ac_topo_05_checks_references_in_all_deployables_including_none_callers() throws Exception {
        for (String mode : List.of("internal", "external", "loopback", "none")) {
            assertInvalidTarget("""
                    version: 1
                    deployables:
                      selected: {modules: {payment: internal}}
                      host: {modules: {user: {mode: %s, service: worker}}}
                      worker: {modules: {user: {mode: internal, expose: false}}}
                    """.formatted(mode));
        }
    }

    private String withTarget(String modules, String metadata) {
        return """
                version: 1
                deployables:
                  host: {modules: {user: {mode: external, service: worker}}}
                  worker:
                    modules: %s
                %s
                """.formatted(modules, metadata.indent(4));
    }

    private TopologyFile read(String yaml) throws Exception {
        return TopologyFile.read(Files.writeString(temp.resolve("topology.yml"), yaml));
    }

    private void assertInvalidTarget(String yaml, String... details) throws Exception {
        Path file = Files.writeString(temp.resolve("topology.yml"), yaml);
        var failure = assertThrows(TopolithException.class, () -> TopologyFile.read(file));
        assertEquals(TopolithCode.TL0088, failure.code());
        assertTrue(failure.getMessage().startsWith("TL0088:"), failure.getMessage());
        for (String detail : List.of(file.toString(), "host", "user", "worker")) {
            assertTrue(failure.getMessage().contains(detail), failure.getMessage());
        }
        for (String detail : details) assertTrue(failure.getMessage().contains(detail), failure.getMessage());
        assertFalse(failure.diagnostics().getFirst().action().isBlank());
        assertTrue(failure.diagnostics().getFirst().action().contains("mode: internal"));
        assertTrue(failure.diagnostics().getFirst().action().contains("expose: true"));
    }
}
