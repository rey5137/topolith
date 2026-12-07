package io.github.rey5137.topolith.samples.hosts.hybrid;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.tooling.internal.topology.TopologyFile;
import io.github.rey5137.topolith.tooling.internal.topology.TopologyGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class HybridKubernetesOutputTest {
    @TempDir Path temp;

    @Test
    void ac_topo_26_sample_deployables_generate_services_and_values_matching_hybrid_discovery() throws Exception {
        var topology = TopologyFile.read(Path.of("../../topology.yml"));
        var yaml = new Yaml();
        for (String name : List.of("monolith", "hybrid", "payment-service")) {
            var modules = (name.equals("payment-service") ? List.of("payment") : List.of("payment", "user"))
                    .stream().map(id -> ModuleDescriptor.builder(id).packageName("example." + id)
                            .apiVersion("1").build()).toList();
            var classPath = new ClassPathModel(modules, List.of(), List.of(), List.of(), List.of(), List.of());
            Path output = temp.resolve("topolith");
            TopologyGeneration.write(topology, name, classPath, temp.resolve(name), output);

            Map<?, ?> service = yaml.load(Files.readString(output.resolve("kubernetes/" + name + "-service.yaml")));
            String expectedService = name.equals("payment-service") ? HybridConsulPaymentTest.SERVICE_ID : name;
            assertEquals("Service", service.get("kind"));
            assertEquals(Map.of("name", expectedService), service.get("metadata"));
            var spec = assertInstanceOf(Map.class, service.get("spec"));
            assertEquals(Map.of("app.kubernetes.io/name", name), spec.get("selector"));
            int port = name.equals("payment-service") ? 8081 : 8080;
            assertEquals(List.of(Map.of("name", "http", "protocol", "TCP", "port", port, "targetPort", port)),
                    spec.get("ports"));

            Map<?, ?> fragment = yaml.load(Files.readString(output.resolve("helm/" + name + "-values.yaml")));
            var topolith = assertInstanceOf(Map.class, fragment.get("topolith"));
            var values = assertInstanceOf(Map.class, topolith.get("modules"));
            assertEquals(topology.deployable(name).modules().keySet(), values.keySet());
            var payment = assertInstanceOf(Map.class, values.get("payment"));
            if (name.equals("hybrid")) {
                assertEquals(Map.of("mode", "external", "remote", Map.of("url", "http://localhost:8081")), payment);
            } else {
                assertEquals("internal", payment.get("mode"));
            }
        }
    }
}
