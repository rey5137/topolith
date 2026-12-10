package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AdoptionReportTest {
    @TempDir Path temp;

    @Test
    void ac_adopt_01_reads_effective_pom_classes_and_resources_without_loading_classes() throws IOException {
        classFile(temp, "example/payment/PaymentApplication", false);
        classFile(temp, "example/payment/api/Payment", false);
        file(temp, "application.properties", "payment.currency=USD");
        file(temp, "db/migration/V1__payment.sql", "create table payment (id int);");
        file(temp, "db/changelog/unreadable.json", "{");
        file(temp, "example/payment/Broken.class", "unreadable");

        var report = analyze(temp, "example.payment.PaymentApplication", null);

        assertTrue(AdoptionReport.class.isAnnotationPresent(Incubating.class));
        assertTrue(AdoptionPom.class.isAnnotationPresent(Incubating.class));
        assertEquals("payment", report.moduleId());
        assertEquals("example.payment.api", report.apiPackage());
        assertEquals(new AdoptionReport.InputsSummary(3, 3, 2,
                List.of("db/changelog/unreadable.json", "example.payment.Broken")), report.inputs());
        assertTrue(report.diagnostics().isEmpty());
    }

    @Test
    void ac_adopt_01_resolves_configured_boot_main_when_the_project_omits_its_output() throws IOException {
        classFile(temp, "example/payment/PaymentApplication", false);
        classFile(temp, "example/payment/api/Payment", false);
        var project = new AdoptionPom.Project("legacy-payment", "jar", true, "example.payment.PaymentApplication",
                "4.0.0", List.of(), Map.of(), List.of());
        var pom = new AdoptionPom(List.of(project), "4.0.0", List.of());

        var report = AdoptionReport.analyze(List.of(temp), pom, "payment", AdoptionReport.Options.defaults());

        assertEquals(List.of(), report.diagnostics());
        assertEquals("example.payment.api", report.apiPackage());
    }

    @Test
    void ac_adopt_01_reports_a_missing_or_ambiguous_application_root() throws IOException {
        descriptor(temp, "example.payment");
        classFile(temp, "example/payment/api/Payment", false);
        assertUnresolved(analyze(temp, null, null), "payment", "example.payment");

        Path legacy = temp.resolve("legacy");
        classFile(legacy, "example/payment/Application", true);
        classFile(legacy, "example/other/Application", true);
        assertUnresolved(analyze(legacy, null, null), "payment", "[example.other, example.payment]");
    }

    @Test
    void ac_adopt_01_reports_competing_descriptors_with_the_requested_id() throws IOException {
        Path first = temp.resolve("first");
        Path second = temp.resolve("second");
        descriptor(first, "example.payment");
        descriptor(second, "example.other");
        var report = AdoptionReport.analyze(List.of(first, second), pom(null, first), "payment",
                AdoptionReport.Options.defaults());
        assertUnresolved(report, "payment", "[example.other, example.payment]");
    }

    @Test
    void ac_adopt_01_reports_missing_and_ambiguous_api_packages_and_honors_the_override() throws IOException {
        classFile(temp, "example/payment/Application", true);
        assertUnresolved(analyze(temp, null, null), "payment", "Candidates: []", "-Dtopolith.adopt.api");

        classFile(temp, "example/payment/api/Payment", false);
        classFile(temp, "example/payment/alternate/api/Alternate", false);
        assertUnresolved(analyze(temp, null, null), "[example.payment.alternate.api, example.payment.api]");
        assertUnresolved(analyze(temp, null, "example.missing"), "example.missing", "-Dtopolith.adopt.api");

        var selected = analyze(temp, null, "example.payment.alternate.api");
        assertEquals("example.payment.alternate.api", selected.apiPackage());
        assertTrue(selected.diagnostics().isEmpty());
    }

    @Test
    void ac_adopt_02_writes_ordered_equivalent_fields_and_findings() {
        var evidence = new LinkedHashMap<String, String>();
        evidence.put("file", "application.yml");
        evidence.put("key", "payment.currency");
        var finding = new AdoptionReport.Finding("configuration", evidence, "Move the setting.", "Use module config.");
        var second = new AdoptionReport.Finding("other", Map.of(), "Another setting.", "Use runner config.");
        var step = new AdoptionReport.Step(3, "Configuration", AdoptionReport.Status.TODO, List.of(finding, second));
        var inputs = new AdoptionReport.InputsSummary(1, 2, 0, List.of("z.Broken", "a.Broken"));
        var report = new AdoptionReport("payment", "example.payment.api", inputs, List.of(), List.of(step));

        assertEquals("""
                {
                  "adopt-version": 1,
                  "module-id": "payment",
                  "api-package": "example.payment.api",
                  "inputs": {"classes": 1, "resources": 2, "migrations": 0, "unreadable": ["a.Broken", "z.Broken"]},
                  "diagnostics": [],
                  "steps": [{"step": 3, "name": "Configuration", "status": "TODO", "findings": [\
                {"kind": "configuration", "evidence": {"file": "application.yml", "key": "payment.currency"}, \
                "message": "Move the setting.", "fix": "Use module config."}, \
                {"kind": "other", "evidence": {}, "message": "Another setting.", "fix": "Use runner config."}]}]
                }
                """, ReportWriters.adoptionJson(report));
        assertInOrder(ReportWriters.adoptionMarkdown(report), "adopt-version: 1", "module-id", "api-package",
                "classes | 1", "resources | 2", "migrations | 0", "a\\.Broken", "z\\.Broken", "diagnostics | \\[\\]",
                "3. Configuration", "status | TODO", "kind | configuration", "evidence.file | application\\.yml",
                "evidence.key | payment\\.currency", "message | Move the setting", "fix | Use module config",
                "kind | other", "evidence | \\{\\}", "message | Another setting", "fix | Use runner config");
    }

    @Test
    void ac_adopt_02_uses_classpath_relative_names_and_writes_the_diagnostic_in_both_formats() throws IOException {
        Path output = temp.resolve("classes");
        classFile(output, "example/payment/Application", true);
        file(output, "db/changelog/unreadable.json", "{");
        Path jar = temp.resolve("fixture.jar");
        try (var paths = Files.walk(output); var archive = new JarOutputStream(Files.newOutputStream(jar))) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                archive.putNextEntry(new JarEntry(output.relativize(path).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(path));
                archive.closeEntry();
            }
        }
        var directory = analyze(output, null, null);
        var packaged = analyze(jar, null, null);
        assertUnresolved(directory, "payment", "Candidates: []");

        String json = ReportWriters.adoptionJson(directory);
        assertEquals(json, ReportWriters.adoptionJson(packaged));
        assertInOrder(json, "db/changelog/unreadable.json", "\"code\": \"TL0097\"", "\"message\":",
                "Candidates: []", "\"steps\": []");
        String markdown = ReportWriters.adoptionMarkdown(directory);
        assertEquals(markdown, ReportWriters.adoptionMarkdown(packaged));
        assertInOrder(markdown, "db/changelog/unreadable\\.json", "diagnostics[0].code | TL0097",
                "diagnostics[0].message", "Candidates", "No steps.");
        assertFalse(json.contains(temp.toString()));
        assertFalse(markdown.contains(temp.toString()));

        var invalidApi = analyze(output, null, output.toString());
        assertUnresolved(invalidApi, "-Dtopolith.adopt.api");
        assertFalse(ReportWriters.adoptionJson(invalidApi).contains(temp.toString()));
    }

    private static AdoptionReport analyze(Path output, String main, String api) throws IOException {
        return AdoptionReport.analyze(List.of(output), pom(main, output), "payment",
                new AdoptionReport.Options(api, null));
    }

    private static AdoptionPom pom(String main, Path output) {
        var project = new AdoptionPom.Project("legacy-payment", "jar", true, main, "4.0.0",
                List.of(), Map.of(), List.of(), output);
        return new AdoptionPom(List.of(project), "4.0.0", List.of());
    }

    private static void assertUnresolved(AdoptionReport report, String... details) {
        assertTrue(report.steps().isEmpty());
        assertEquals(1, report.diagnostics().size());
        var diagnostic = report.diagnostics().getFirst();
        assertEquals(TopolithCode.TL0097, diagnostic.code());
        String text = diagnostic.description() + " " + diagnostic.action();
        for (String detail : details) assertTrue(text.contains(detail), text);
    }

    private static void assertInOrder(String text, String... fragments) {
        int offset = 0;
        for (String fragment : fragments) {
            int index = text.indexOf(fragment, offset);
            assertTrue(index >= offset, () -> "Missing or out of order: " + fragment + "\n" + text);
            offset = index + fragment.length();
        }
    }

    private static void file(Path output, String name, String content) throws IOException {
        Path path = output.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static void descriptor(Path output, String root) throws IOException {
        file(output, "META-INF/topolith/modules/payment.properties",
                "format-version=1\nid=payment\napi-version=1.0.0\npackage=" + root + "\n");
    }

    private static void classFile(Path output, String name, boolean boot) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        if (boot) writer.visitAnnotation("Lorg/springframework/boot/autoconfigure/SpringBootApplication;", true)
                .visitEnd();
        var init = writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        init.visitCode();
        init.visitInsn(Opcodes.ACONST_NULL);
        init.visitInsn(Opcodes.ATHROW);
        init.visitMaxs(1, 0);
        init.visitEnd();
        writer.visitEnd();
        Path file = output.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }
}
