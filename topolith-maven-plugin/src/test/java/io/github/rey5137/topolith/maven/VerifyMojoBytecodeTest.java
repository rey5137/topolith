package io.github.rey5137.topolith.maven;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.tooling.internal.BytecodeIndex;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class VerifyMojoBytecodeTest {
    @Test
    void ac_build_04_plugin_has_no_spring_dependencies() throws Exception {
        Path output = Path.of(VerifyMojo.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        BytecodeIndex index = new BytecodeIndex(output, List.of());
        assertTrue(index.localClasses().containsKey(VerifyMojo.class.getName().replace('.', '/')));
        assertTrue(index.references("io.github.rey5137.topolith.maven", Set.of()).stream()
                .noneMatch(p -> p.startsWith("org.springframework")));
    }

}
