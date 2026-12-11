package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

/** Inputs the report cannot read are named in {@code inputs.unreadable} instead of vanishing (D-225). */
class ExtractionReportUnreadableTest {
    @TempDir Path temp;

    private Path file(Path root, String name, String contents) throws IOException {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, contents);
    }

    private void type(Path root, String name, int major) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitEnd();
        byte[] bytes = writer.toByteArray();
        bytes[6] = (byte) (major >> 8);
        bytes[7] = (byte) major;
        Path path = root.resolve(name + ".class");
        Files.createDirectories(path.getParent());
        Files.write(path, bytes);
    }

    /** A class file cut in half: ASM throws an {@code ArrayIndexOutOfBoundsException}, not an unsupported version. */
    private void truncated(Path root, String name) throws IOException {
        type(root, name, 65);
        Path path = root.resolve(name + ".class");
        byte[] bytes = Files.readAllBytes(path);
        Files.write(path, java.util.Arrays.copyOf(bytes, bytes.length / 2));
    }

    private Path host() throws IOException {
        Path host = temp.resolve("host");
        file(host, "META-INF/topolith/modules/payment.properties",
                "format-version=1\nid=payment\npackage=example.payment\napi-version=1\n");
        type(host, "example/payment/Payment", 65);
        return host;
    }

    private ExtractionReport analyze(Path... classPath) throws IOException {
        return ExtractionReport.analyze(List.of(classPath), "payment", ExtractionReport.Options.defaults());
    }

    @Test
    void ac_rep_22_a_malformed_xml_yaml_or_json_migration_is_named_unreadable() throws Exception {
        Path host = host();
        file(host, "db/shared/broken.xml", "<databaseChangeLog><changeSet>");
        file(host, "db/shared/empty.xml", "");
        file(host, "db/modules/payment/broken.yaml", "databaseChangeLog: [unclosed\n");
        file(host, "db/shared/broken.json", "{ \"databaseChangeLog\": [ // comment\n");
        file(host, "db/shared/fine.xml", "<databaseChangeLog><changeSet><createTable tableName=\"t\"/></changeSet>"
                + "</databaseChangeLog>");
        file(host, "db/shared/fine.yaml", "databaseChangeLog: []\n");
        file(host, "db/shared/fine.sql", "create table t (id int);");
        var inputs = analyze(host).inputs();
        assertEquals(List.of("db/modules/payment/broken.yaml", "db/shared/broken.json", "db/shared/broken.xml",
                "db/shared/empty.xml"), inputs.unreadable());
        assertEquals(7, inputs.migrations());
        assertEquals(0, inputs.skippedClasses());
    }

    @Test
    void ac_rep_22_readable_inputs_leave_the_unreadable_list_empty() throws Exception {
        Path host = host();
        file(host, "db/shared/fine.yaml", "databaseChangeLog: []\n");
        assertEquals(List.of(), analyze(host).inputs().unreadable());
    }

    @Test
    void ac_rep_22_unreadable_sql_table_names_use_the_existing_migration_input_report() throws Exception {
        Path host = host();
        file(host, "db/modules/payment/V1__broken.sql", "create table café!archive (id int);");
        file(host, "db/modules/payment/V2__readable.sql", "create table café (id int);");
        file(host, "db/shared/broken.xml", "<databaseChangeLog><changeSet>");
        var inputs = analyze(host).inputs();
        assertEquals(List.of("db/modules/payment/V1__broken.sql", "db/shared/broken.xml"), inputs.unreadable());
        assertEquals(3, inputs.migrations());
    }

    @Test
    void ac_rep_22_a_host_class_asm_cannot_read_is_named_and_counted() throws Exception {
        Path host = host();
        type(host, "example/payment/Future", 99);
        var inputs = analyze(host).inputs();
        assertEquals(List.of("example.payment.Future"), inputs.unreadable());
        assertEquals(1, inputs.skippedClasses());
    }

    @Test
    void ac_rep_22_a_dependency_class_the_analysis_consults_is_named_but_an_unconsulted_one_is_not()
            throws Exception {
        Path host = host();
        file(host, "META-INF/topolith/apis/payment.properties",
                "format-version=1\nid=payment\napi-packages=example.contract\napi-version=1\n"
                        + "provides=example.contract.Pay\n");
        Path classes = temp.resolve("dependency");
        type(classes, "example/contract/Pay", 99);
        type(classes, "example/other/Other", 99);
        Path dependency = temp.resolve("dependency.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(dependency))) {
            for (String name : List.of("example/contract/Pay", "example/other/Other")) {
                jar.putNextEntry(new JarEntry(name + ".class"));
                jar.write(Files.readAllBytes(classes.resolve(name + ".class")));
                jar.closeEntry();
            }
        }
        var inputs = analyze(host, dependency).inputs();
        assertEquals(List.of("example.contract.Pay"), inputs.unreadable());
        assertEquals(1, inputs.skippedClasses());
    }

    @Test
    void ac_rep_22_a_truncated_host_class_is_named_and_counted_instead_of_aborting_the_analysis() throws Exception {
        Path host = host();
        truncated(host, "example/payment/Cut");
        var inputs = analyze(host).inputs();
        assertEquals(List.of("example.payment.Cut"), inputs.unreadable());
        assertEquals(1, inputs.skippedClasses());
    }

    @Test
    void ac_rep_22_a_truncated_dependency_class_the_analysis_consults_is_named() throws Exception {
        Path host = host();
        file(host, "META-INF/topolith/apis/payment.properties",
                "format-version=1\nid=payment\napi-packages=example.contract\napi-version=1\n"
                        + "provides=example.contract.Pay\n");
        Path classes = temp.resolve("dependency");
        truncated(classes, "example/contract/Pay");
        Path dependency = temp.resolve("dependency.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(dependency))) {
            jar.putNextEntry(new JarEntry("example/contract/Pay.class"));
            jar.write(Files.readAllBytes(classes.resolve("example/contract/Pay.class")));
            jar.closeEntry();
        }
        var inputs = analyze(host, dependency).inputs();
        assertEquals(List.of("example.contract.Pay"), inputs.unreadable());
        assertEquals(1, inputs.skippedClasses());
    }

    @Test
    void ac_rep_22_a_changelog_over_the_default_yaml_limit_is_read_not_unreadable() throws Exception {
        Path host = host();
        // a valid 4 MB JSON changelog with one inline insert: SnakeYAML's default 3 MB code-point limit rejects it
        String filler = "x".repeat(4 * 1024 * 1024);
        file(host, "db/shared/data.json", "{\"databaseChangeLog\": [{\"changeSet\": {\"id\": \"1\", "
                + "\"author\": \"example\", \"changes\": [{\"insert\": {\"tableName\": \"t\", \"columns\": "
                + "[{\"column\": {\"name\": \"v\", \"value\": \"" + filler + "\"}}]}}]}}]}");
        file(host, "db/shared/data.yaml", "databaseChangeLog:\n  - changeSet:\n      changes:\n"
                + "        - insert:\n            tableName: t\n            columns:\n"
                + "              - column: {name: v, value: \"" + filler + "\"}\n");
        var inputs = analyze(host).inputs();
        assertEquals(List.of(), inputs.unreadable());
        assertEquals(2, inputs.migrations());
    }

    @Test
    void ac_rep_22_tl0081_mentions_skipped_classes_and_caps_the_names_at_ten() throws Exception {
        Path host = temp.resolve("host");
        file(host, "META-INF/topolith/modules/payment.properties",
                "format-version=1\nid=payment\npackage=example.payment\napi-version=1\n");
        type(host, "example/payment/package-info", 65);
        for (int i = 0; i < 3; i++) type(host, "example/payment/Future" + i, 99);
        String few = assertThrows(TopolithException.class, () -> analyze(host)).getMessage();
        assertTrue(few.startsWith("TL0081"), few);
        assertTrue(few.contains("3 class(es) were skipped as unreadable (example.payment.Future0, "
                + "example.payment.Future1, example.payment.Future2)"), few);
        assertFalse(few.contains(" more"), few);
        for (int i = 3; i < 13; i++) type(host, "example/payment/Future" + i, 99);
        TopolithException many = assertThrows(TopolithException.class, () -> analyze(host));
        assertEquals(TopolithCode.TL0081, many.code());
        assertTrue(many.getMessage().contains("13 class(es) were skipped"), many.getMessage());
        // Names are sorted as text, so the first ten end at Future6 and the other three are not named.
        assertTrue(many.getMessage().contains("example.payment.Future5, example.payment.Future6 and 3 more)"),
                many.getMessage());
        assertFalse(many.getMessage().contains("Future7"), many.getMessage());
    }

    @Test
    void ac_rep_04_tl0081_without_skipped_classes_keeps_its_plain_message() throws Exception {
        Path host = host();
        String message = assertThrows(TopolithException.class,
                () -> ExtractionReport.analyze(List.of(host), "unknown", ExtractionReport.Options.defaults()))
                .getMessage();
        assertTrue(message.contains("is unknown or its implementation is absent from the host class path. "), message);
        assertFalse(message.contains("skipped"), message);
    }
}
