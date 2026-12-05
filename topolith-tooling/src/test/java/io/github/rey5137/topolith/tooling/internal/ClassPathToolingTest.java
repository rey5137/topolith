package io.github.rey5137.topolith.tooling.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import io.github.rey5137.topolith.tooling.ExtractionReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

class ClassPathToolingTest {
    @TempDir Path temp;

    private byte[] type(String name, int version) {
        var writer = new ClassWriter(0);
        writer.visit(version, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private void entry(JarOutputStream jar, String name, byte[] bytes) throws Exception {
        jar.putNextEntry(new JarEntry(name));
        jar.write(bytes);
        jar.closeEntry();
    }

    @Test
    void ac_rep_01_migrations_are_only_supported_db_resources() throws Exception {
        Path path = temp.resolve("dependency.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(path))) {
            entry(jar, "META-INF/foo.xsd", new byte[]{(byte) 0xff});
            entry(jar, "org/lib/schema-h2.sql", "create table ignored (id int);".getBytes());
            entry(jar, "db/migration/V1__x.sql", "create table included (id int);".getBytes());
            entry(jar, "META-INF/db/hidden.sql", new byte[]{(byte) 0xff});
            entry(jar, "db/ignored.txt", "databaseChangeLog".getBytes());
        }
        var migrations = ClassPathModel.read(List.of(path)).migrations();
        assertEquals(1, migrations.size());
        assertEquals("db/migration/V1__x.sql", migrations.getFirst().path());
        assertNull(migrations.getFirst().moduleId());
    }

    @Test
    void ac_rep_01_db_extensions_and_module_attribution_are_explicit() throws Exception {
        for (String extension : List.of("sql", "xml", "yaml", "yml", "json")) {
            Path file = temp.resolve("db/modules/payment/nested/change." + extension);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "migration");
        }
        var migrations = ClassPathModel.read(List.of(temp)).migrations();
        assertEquals(5, migrations.size());
        assertTrue(migrations.stream().allMatch(m -> "payment".equals(m.moduleId())));
    }

    @Test
    void ac_rep_01_multi_release_and_module_info_are_not_extra_classes() throws Exception {
        Path path = temp.resolve("multi-release.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(path))) {
            entry(jar, "example/X.class", type("example/X", Opcodes.V21));
            entry(jar, "META-INF/versions/17/example/X.class", type("example/X", Opcodes.V17));
            entry(jar, "module-info.class", new byte[]{0});
        }
        var model = ClassPathModel.read(List.of(path));
        assertEquals(1, model.classes().size());
        assertEquals("example/X", model.classes().getFirst().name());
    }

    @Test
    void ac_rep_01_dependency_bytes_are_lazy_and_unsupported_classes_are_skipped() throws Exception {
        Path host = temp.resolve("host");
        Files.createDirectories(host.resolve("example/payment"));
        Files.write(host.resolve("example/payment/Payment.class"), type("example/payment/Payment", Opcodes.V21));
        Files.write(host.resolve("Unsupported.class"), type("Unsupported", 100));
        Path jarPath = temp.resolve("dependency.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            entry(jar, "example/module/Owned.class", type("example/module/Owned", Opcodes.V21));
            entry(jar, "example/module/sub/Nested.class", type("example/module/sub/Nested", Opcodes.V21));
            entry(jar, "example/moduleExtra/Foreign.class", type("example/moduleExtra/Foreign", 100));
            entry(jar, "example/Dependency.class", type("example/Dependency", Opcodes.V21));
            entry(jar, "example/Unsupported.class", type("example/Unsupported", 100));
            entry(jar, "META-INF/topolith/modules/module.properties",
                    "format-version=1\nid=module\npackage=example.module\napi-version=1\n".getBytes());
        }
        var model = ClassPathModel.read(List.of(host, jarPath));
        var index = new CallSiteIndex(model);
        assertEquals(3, index.classes().size());
        assertEquals(1, index.skippedClasses());
        assertTrue(index.lookup("example/Dependency").isPresent());
        assertEquals(3, index.classes().size());
        assertEquals(1, index.skippedClasses());
        assertTrue(index.lookup("example/Unsupported").isEmpty());
        assertEquals(2, index.skippedClasses());
        assertTrue(index.lookup("example/Unsupported").isEmpty());
        assertEquals(2, index.skippedClasses());
        assertTrue(index.lookup("missing/Type").isEmpty());
        Files.delete(jarPath);
        assertThrows(java.io.IOException.class, () -> model.classes().stream()
                .filter(c -> c.name().equals("example/Dependency")).findFirst().orElseThrow().bytes());
        Path descriptor = host.resolve("META-INF/topolith/modules/payment.properties");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "format-version=1\nid=payment\npackage=example.payment\napi-version=1\n");
        var report = ExtractionReport.analyze(List.of(host), "payment", ExtractionReport.Options.defaults());
        assertEquals(1, report.inputs().skippedClasses());
    }
}
