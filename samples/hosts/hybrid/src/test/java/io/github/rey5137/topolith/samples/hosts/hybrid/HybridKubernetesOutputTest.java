package io.github.rey5137.topolith.samples.hosts.hybrid;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Reads the files this module's own build writes with {@code <kubernetes>true</kubernetes>} at process-classes. */
class HybridKubernetesOutputTest {
    private static final Path OUTPUT = Path.of("target/topolith");

    @Test
    void ac_topo_26_hybrid_build_writes_service_and_values_for_the_sample_topology() throws Exception {
        var yaml = new Yaml();
        Map<?, ?> service = yaml.load(Files.readString(OUTPUT.resolve("kubernetes/hybrid-service.yaml")));
        assertEquals("Service", service.get("kind"));
        assertEquals(Map.of("name", "hybrid"), service.get("metadata"));
        var spec = assertInstanceOf(Map.class, service.get("spec"));
        assertEquals(Map.of("app.kubernetes.io/name", "hybrid"), spec.get("selector"));
        assertEquals(List.of(Map.of("name", "http", "protocol", "TCP", "port", 8080, "targetPort", 8080)),
                spec.get("ports"));

        Map<?, ?> fragment = yaml.load(Files.readString(OUTPUT.resolve("helm/hybrid-values.yaml")));
        var topolith = assertInstanceOf(Map.class, fragment.get("topolith"));
        var values = assertInstanceOf(Map.class, topolith.get("modules"));
        assertEquals(Set.of("payment", "user"), values.keySet());
        assertEquals(Map.of("mode", "external", "remote", Map.of("url", "http://localhost:8081")),
                values.get("payment"));
    }
}
