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
}
