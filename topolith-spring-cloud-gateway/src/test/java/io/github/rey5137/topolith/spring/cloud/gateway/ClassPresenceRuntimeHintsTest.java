package io.github.rey5137.topolith.spring.cloud.gateway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

class ClassPresenceRuntimeHintsTest {
    @Test
    void ac_aot_15_gateway_has_no_class_presence_probes_requiring_type_hints() throws Exception {
        Pattern probe = Pattern.compile("(?:ClassUtils\\.isPresent|Class\\.forName)\\s*\\(");
        try (var paths = Files.walk(Path.of("src/main/java"))) {
            var sources = paths.filter(path -> path.toString().endsWith(".java")).toList();
            assertFalse(sources.isEmpty());
            for (Path source : sources) {
                assertFalse(probe.matcher(Files.readString(source)).find(),
                        source + ": register fixed probe names in GatewayRuntimeHints before adding a probe");
            }
        }
    }
}
