package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BytecodeIndexTest {
    @TempDir
    Path temp;

    private byte[] type(String name, String dependency) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "value", "L" + dependency + ";", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private void noSpring(BytecodeIndex index, String root) {
        assertTrue(index.references(root, Set.of()).stream().noneMatch(p -> p.startsWith("org.springframework")));
    }

    @Test
    void ac_build_04_plugin_has_no_spring_dependencies() throws Exception {
        Path output = Path.of(VerifyMojo.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        BytecodeIndex index = new BytecodeIndex(output, List.of());
        assertTrue(index.local.containsKey(VerifyMojo.class.getName().replace('.', '/')));
        noSpring(index, "io.github.rey5137.topolith.maven");
    }

    @Test
    void ac_build_04_boundary_rule_rejects_a_spring_dependency() throws Exception {
        Files.write(temp.resolve("Bad.class"), type("example/Bad", "org/springframework/context/ApplicationContext"));
        BytecodeIndex index = new BytecodeIndex(temp, List.of());
        assertThrows(AssertionError.class, () -> noSpring(index, "example"));
    }

    @Test
    void ac_build_21_dependency_jar_is_cached_after_first_lookup() throws Exception {
        Path jar = temp.resolve("dependency.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String name : List.of("example/First", "example/Second")) {
                out.putNextEntry(new JarEntry(name + ".class"));
                out.write(type(name, "java/lang/String"));
                out.closeEntry();
            }
        }
        BytecodeIndex index = new BytecodeIndex(temp.resolve("classes"), List.of(jar));
        assertNull(index.get("example/Missing"));
        Files.write(jar, new byte[0]);
        assertNotNull(index.get("example/First"));
        assertNotNull(index.get("example/Second"));
        assertNull(index.get("example/OtherMissing"));
        assertEquals("example/First", index.get("example/First").name);
    }
}
