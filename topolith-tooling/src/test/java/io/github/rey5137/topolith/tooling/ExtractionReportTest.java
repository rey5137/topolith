package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

class ExtractionReportTest {
    @TempDir Path temp;

    private Path directory() throws IOException {
        Path output = temp.resolve("host");
        Path resources = Path.of("src/test/resources/report-fixture");
        try (var paths = Files.walk(resources)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                Path target = output.resolve(resources.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/payment/Payment", null, "java/lang/Object", null);
        var init = writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        init.visitCode();
        init.visitTypeInsn(Opcodes.NEW, "java/lang/AssertionError");
        init.visitInsn(Opcodes.DUP);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/AssertionError", "<init>", "()V", false);
        init.visitInsn(Opcodes.ATHROW);
        init.visitMaxs(2, 0);
        init.visitEnd();
        writer.visitEnd();
        Path type = output.resolve("example/payment/Payment.class");
        Files.createDirectories(type.getParent());
        Files.write(type, writer.toByteArray());
        return output;
    }

    private Path jar(Path directory) throws IOException {
        Path jar = temp.resolve("host.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar)); var paths = Files.walk(directory)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted(java.util.Comparator.reverseOrder()).toList()) {
                output.putNextEntry(new JarEntry(directory.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, output);
                output.closeEntry();
            }
        }
        return jar;
    }

    @Test
    void ac_rep_01_reads_directory_and_jar_inputs_without_initializing_classes() throws Exception {
        Path directory = directory();
        Path jar = jar(directory);
        Path config = Path.of("src/test/resources/report-config");
        for (Path entry : List.of(directory, jar)) {
            var classpath = List.of(entry, config);
            ClassPathModel model = ClassPathModel.read(classpath);
            assertEquals("payment", model.modules().getFirst().id());
            assertEquals("example.payment", model.modules().getFirst().packageName());
            assertEquals("user", model.apis().getFirst().id());
            assertEquals("example.user.api.UserService", model.apis().getFirst().provides().iterator().next());
            assertEquals("payment", model.baselines().getFirst().moduleId());
            assertEquals(java.util.Set.of(new BoundaryBaseline.Violation("example.payment.Payment",
                    "example.user.User")), model.baselines().getFirst().violations());
            assertEquals(4, model.migrations().size());
            assertEquals("payment", model.migrations().stream().filter(m -> m.path().endsWith("V1__payment.sql"))
                    .findFirst().orElseThrow().moduleId());
            assertEquals("user", model.migrations().stream().filter(m -> m.path().endsWith("changelog.yaml"))
                    .findFirst().orElseThrow().moduleId());
            assertTrue(model.migrations().stream().filter(m -> m.path().startsWith("db/shared/"))
                    .allMatch(m -> m.moduleId() == null));
            assertTrue(model.migrations().stream().anyMatch(m -> m.text().contains("create table payment")));
            assertEquals("example/payment/Payment", model.classes().getFirst().name());
            assertTrue(model.resources().stream().anyMatch(r -> r.path().equals("config/application.properties")));
            ExtractionReport report = ExtractionReport.analyze(classpath, "payment", ExtractionReport.Options.defaults());
            assertEquals("payment", report.moduleId());
            assertEquals(1, report.reportVersion());
            assertEquals(new ExtractionReport.InputsSummary(1, 1, 1, 4, 1, 0, List.of()), report.inputs());
            assertTrue(report.findings().isEmpty());
            assertEquals(report, ExtractionReport.analyze(classpath, "payment", new ExtractionReport.Options()));
        }
        assertTrue(ExtractionReport.class.isAnnotationPresent(Incubating.class));
        Files.delete(jar);
    }

    @Test
    void ac_topo_19_options_supports_a_four_component_record_pattern() {
        Path root = temp.resolve("calls");
        var options = ExtractionReport.Options.defaults().withChattyThreshold(7).withRecordingRun(root, "run");
        assertTrue(options instanceof ExtractionReport.Options(var legacy, int threshold, var recording, var run)
                && legacy == null && threshold == 7 && root.equals(recording) && "run".equals(run));
        assertTrue(ExtractionReport.Target.class.isAnnotationPresent(Incubating.class));
    }

    @Test
    void ac_rep_01_combines_directory_and_jar_and_retains_duplicate_resources() throws Exception {
        Path directory = directory();
        Path jar = jar(directory);
        Files.delete(directory.resolve("META-INF/topolith/modules/payment.properties"));
        Files.delete(directory.resolve("example/payment/Payment.class"));
        ClassPathModel model = ClassPathModel.read(List.of(directory, jar));
        assertEquals(1, model.modules().size());
        assertEquals(1, model.apis().size());
        assertEquals(8, model.migrations().size());
        assertNotEquals(model.migrations().getFirst().source(), model.migrations().get(4).source());
        assertEquals(1, ExtractionReport.analyze(List.of(directory, jar), "payment",
                ExtractionReport.Options.defaults()).inputs().modules());
    }

    @Test
    void ac_rep_01_unknown_and_absent_implementation_carry_tl0081() throws Exception {
        Path directory = directory();
        assertCode(directory, "unknown");
        Files.delete(directory.resolve("example/payment/Payment.class"));
        assertCode(directory, "payment");
        // A package declaration alone is not an implementation.
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_INTERFACE, "example/payment/package-info", null,
                "java/lang/Object", null);
        writer.visitEnd();
        Files.write(directory.resolve("example/payment/package-info.class"), writer.toByteArray());
        assertCode(directory, "payment");
    }

    private void assertCode(Path entry, String module) {
        TopolithException failure = assertThrows(TopolithException.class, () -> ExtractionReport.analyze(
                List.of(entry), module, ExtractionReport.Options.defaults()));
        assertEquals(TopolithCode.TL0081, failure.code());
    }

    @Test
    void ac_rep_01_deduplicates_identical_descriptors_and_rejects_module_conflicts() throws Exception {
        Path directory = directory();
        Path jar = jar(directory);
        var report = ExtractionReport.analyze(List.of(directory, jar), "payment", ExtractionReport.Options.defaults());
        assertEquals(1, report.inputs().modules());
        assertEquals(1, report.inputs().apis());
        Path descriptor = directory.resolve("META-INF/topolith/modules/payment.properties");
        Files.writeString(descriptor, Files.readString(descriptor).replace("example.payment", "example.other"));
        var conflict = assertThrows(TopolithException.class, () -> ExtractionReport.analyze(List.of(directory, jar),
                "payment", ExtractionReport.Options.defaults()));
        assertEquals(TopolithCode.TL0006, conflict.code());
    }

    @Test
    void ac_rep_01_conflicting_api_descriptors_carry_tl0006() throws Exception {
        Path directory = directory();
        Path jar = jar(directory);
        Path descriptor = directory.resolve("META-INF/topolith/apis/user.properties");
        Files.writeString(descriptor, Files.readString(descriptor).replace("api-version=1", "api-version=2"));
        var conflict = assertThrows(TopolithException.class, () -> ExtractionReport.analyze(List.of(directory, jar),
                "payment", ExtractionReport.Options.defaults()));
        assertEquals(TopolithCode.TL0006, conflict.code());
    }

    @Test
    void ac_rep_01_public_surface_has_no_public_report_constructor() {
        assertEquals(0, ExtractionReport.class.getConstructors().length);
        assertEquals("io.github.rey5137.topolith.tooling.internal", ClassPathModel.class.getPackageName());
    }

    @Test
    void ac_rep_01_preserves_missing_entry_and_invalid_input_failures() throws Exception {
        assertThrows(IOException.class, () -> ClassPathModel.read(List.of(temp.resolve("missing.jar"))));
        Path directory = directory();
        Files.writeString(directory.resolve("META-INF/topolith/modules/payment.properties"), "id=payment\n");
        assertThrows(TopolithException.class, () -> ClassPathModel.read(List.of(directory)));
    }
}
