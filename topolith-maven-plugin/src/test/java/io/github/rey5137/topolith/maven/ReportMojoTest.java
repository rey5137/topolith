package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

class ReportMojoTest {
    @TempDir Path temp;

    private void write(String name, String contents) throws Exception {
        Path path = temp.resolve("classes").resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, contents);
    }

    private void type(String name, String fieldType) throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        if (fieldType != null) {
            writer.visitField(Opcodes.ACC_PUBLIC, "peer", "L" + fieldType + ";", null, null).visitEnd();
        }
        writer.visitEnd();
        Path path = temp.resolve("classes").resolve(name + ".class");
        Files.createDirectories(path.getParent());
        Files.write(path, writer.toByteArray());
    }

    private ReportMojo fixture(boolean blocker) throws Exception {
        write("META-INF/topolith/modules/payment.properties",
                "format-version=1\nid=payment\npackage=example.payment\napi-version=1\n");
        type("example/payment/Payment", blocker ? "example/user/User" : null);
        if (blocker) {
            write("META-INF/topolith/modules/user.properties",
                    "format-version=1\nid=user\npackage=example.user\napi-version=1\n");
            type("example/user/User", null);
            write("META-INF/topolith/baseline/payment.txt", "example.payment.Payment -> example.user.User\n");
        }
        ReportMojo mojo = new ReportMojo();
        mojo.classesDirectory = temp.resolve("classes").toFile();
        mojo.runtimeClasspathElements = List.of();
        mojo.buildDirectory = temp.resolve("target").toFile();
        mojo.module = "payment";
        return mojo;
    }

    @Test
    void ac_rep_03_unbound_goal_writes_both_reports_for_selected_module() throws Exception {
        try (var stream = ReportMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(stream);
            var xpath = XPathFactory.newInstance().newXPath();
            var goal = "/plugin/mojos/mojo[goal='report']/";
            assertEquals("", xpath.evaluate(goal + "phase", descriptor));
            assertEquals("runtime", xpath.evaluate(goal + "requiresDependencyResolution", descriptor));
        }
        fixture(false).execute();
        String md = Files.readString(temp.resolve("target/topolith/report/payment.md"));
        String json = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertTrue(md.contains("payment"));
        assertTrue(md.contains("report-version: 1"));
        assertTrue(json.contains("\"report-version\": 1"));
        assertTrue(json.contains("payment"));
    }

    @Test
    void ac_rep_04_unknown_and_absent_implementations_fail() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.module = "unknown";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0081"));
        Files.delete(temp.resolve("classes/example/payment/Payment.class"));
        mojo.module = "payment";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0081"));
        mojo.module = null;
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("topolith.module"));
    }

    @Test
    void ac_rep_05_fail_on_controls_blockers_after_writing_reports() throws Exception {
        ReportMojo mojo = fixture(true);
        mojo.execute();
        Files.delete(temp.resolve("target/topolith/report/payment.md"));
        Files.delete(temp.resolve("target/topolith/report/payment.json"));
        mojo.failOn = "blocker";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0082"));
        assertTrue(Files.exists(temp.resolve("target/topolith/report/payment.md")));
        assertTrue(Files.exists(temp.resolve("target/topolith/report/payment.json")));
        Files.delete(temp.resolve("classes/META-INF/topolith/baseline/payment.txt"));
        mojo.execute();
        mojo.failOn = "invalid";
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("none") && message.contains("blocker"));
    }

    private List<String> warnings(ReportMojo mojo) {
        List<String> warnings = new java.util.ArrayList<>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void warn(CharSequence content) { warnings.add(content.toString()); }

            @Override
            public void info(CharSequence content) { warnings.add("info: " + content); }
        });
        return warnings;
    }

    @Test
    void ac_rep_03_pom_packaging_is_skipped_and_a_missing_classes_directory_says_to_compile() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.packaging = "pom";
        mojo.classesDirectory = temp.resolve("absent").toFile();
        List<String> log = warnings(mojo);
        mojo.execute();
        assertTrue(log.stream().anyMatch(line -> line.startsWith("info: Skipping extraction report")), log.toString());
        assertFalse(Files.exists(temp.resolve("target")));
        mojo.packaging = "jar";
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("compile the host first"), message);
        assertTrue(message.contains("absent"), message);
    }

    @Test
    void ac_rep_05_unreadable_inputs_warn_under_none_and_fail_with_tl0083_under_blocker() throws Exception {
        ReportMojo mojo = fixture(false);
        write("db/shared/broken.xml", "<changelog>");
        write("db/shared/fine.yaml", "databaseChangeLog: []\n");
        type("example/payment/Future", null);
        Path future = temp.resolve("classes/example/payment/Future.class");
        byte[] bytes = Files.readAllBytes(future);
        bytes[7] = 99;
        Files.write(future, bytes);
        List<String> log = warnings(mojo);
        mojo.execute();
        assertTrue(log.stream().anyMatch(line -> line.contains("db/shared/broken.xml")
                && line.contains("example.payment.Future")), log.toString());
        assertFalse(log.stream().anyMatch(line -> line.contains("fine.yaml")), log.toString());
        Files.delete(temp.resolve("target/topolith/report/payment.json"));
        mojo.failOn = "blocker";
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0083: The report could not read 2 input(s): db/shared/broken.xml, "
                + "example.payment.Future."), message);
        assertFalse(message.contains("TL0082"), message);
        String json = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertTrue(json.contains("\"unreadable\": [\"db/shared/broken.xml\", \"example.payment.Future\"]"), json);
    }

    @Test
    void ac_rep_05_blockers_and_unreadable_inputs_fail_with_both_codes() throws Exception {
        ReportMojo mojo = fixture(true);
        write("db/shared/broken.xml", "<changelog>");
        mojo.failOn = "blocker";
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0083: "), message);
        assertTrue(message.indexOf("\nTL0082: 1 blocker(s) under fail-on=blocker. ") > 0, message);
        assertTrue(message.contains("payment.md"), message);
    }

    @Test
    void ac_rep_05_a_long_unreadable_list_is_capped_in_the_log_and_the_failure_but_not_the_report() throws Exception {
        ReportMojo mojo = fixture(false);
        for (int i = 10; i < 22; i++) write("db/shared/broken" + i + ".xml", "<changelog>");
        mojo.failOn = "blocker";
        List<String> log = warnings(mojo);
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        String json = temp.resolve("target/topolith/report/payment.json").toString();
        String tail = "broken19.xml and 2 more; see inputs.unreadable in " + json;
        assertTrue(message.contains("12 input(s): ") && message.contains(tail), message);
        assertFalse(message.contains("broken20"), message);
        assertTrue(log.stream().anyMatch(line -> line.contains(tail)), log.toString());
        String report = Files.readString(Path.of(json));
        assertTrue(report.contains("broken20.xml") && report.contains("broken21.xml"), report);
    }
}
