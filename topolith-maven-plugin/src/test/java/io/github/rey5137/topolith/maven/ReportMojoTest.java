package io.github.rey5137.topolith.maven;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;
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
        mojo.recordedFormat = "v1";
        mojo.recordingDirectory = temp.resolve("target/topolith/calls").toString();
        return mojo;
    }

    private String capabilities() {
        var values = new java.util.LinkedHashMap<String, Boolean>();
        RecordingFiles.CAPABILITIES.forEach(key -> values.put(key, false));
        return RecordingFiles.encode(values);
    }

    private String audit(int attributed, int late) {
        return "{\"type\":\"audit\",\"run-id\":\"run\",\"status\":\"complete\",\"policy\":\"causal\","
                + "\"capabilities\":" + capabilities() + ",\"eligible-starts\":" + (attributed + late)
                + ",\"attributed\":" + attributed + ",\"late\":" + late + ",\"unattributed\":0,\"fixture\":0,"
                + "\"autonomous\":0,\"linkage-gaps\":0,\"outstanding\":0,\"unlinked-attributed\":0,\"reasons\":[]}";
    }

    private ReportMojo recordedFixture() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingRunId = "run";
        mojo.recordingDirectory = temp.resolve("recordings").toString();
        Path run = Path.of(mojo.recordingDirectory, "runs", "run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run\"}");
        Files.writeString(run.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"run\","
                + "\"status\":\"complete\",\"coverage-scope\":\"launcher-session\",\"expected-classes\":null,"
                + "\"files\":[\"Test.jsonl\"],\"participants\":[{\"id\":\"p\",\"status\":\"complete\","
                + "\"files\":[\"Test.jsonl\"]}],\"contexts\":[]}");
        Files.writeString(run.resolve("Test.jsonl"),
                "{\"type\":\"header\",\"format-version\":2,\"run-id\":\"run\",\"test-class\":\"Test\"}\n"
                        + audit(0, 0) + "\n");
        mojo.execute();
        assertTrue(Files.readString(temp.resolve("target/topolith/report/payment.json"))
                .contains("\"coverage\": \"verified\""));
        return mojo;
    }

    @Test
    void ac_rep_36_recorded_table_changes_from_blocker_to_cost_in_both_reports() throws Exception {
        ReportMojo mojo = recordedFixture();
        assertFalse(Files.readString(temp.resolve("target/topolith/report/payment.json")).contains("SHARED_TABLE"));
        sqlSidecar(mojo);
        mojo.failOn = "blocker";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().startsWith("TL0082:"));
        assertSqlReports("BLOCKER");

        String baseline = BoundaryBaseline.resource("payment");
        write(baseline, "table payment -> ordersDb:public.orders\ntable-frozen\n");
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().startsWith("TL0082:"));
        assertSqlReports("BLOCKER");

        write(baseline, "table payment -> billingDb:public.orders\ntable-frozen\n");
        mojo.execute();
        assertSqlReports("COST");
    }

    @Test
    void ac_rep_38_rejects_a_recorded_table_baseline_from_an_unrelated_jar() throws Exception {
        ReportMojo mojo = recordedFixture();
        sqlSidecar(mojo);
        mojo.failOn = "blocker";
        Path jar = temp.resolve("unrelated.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(BoundaryBaseline.resource("payment")));
            out.write("table payment -> billingDb:public.orders\n".getBytes(StandardCharsets.UTF_8));
        }
        mojo.runtimeClasspathElements = List.of(jar.toString());

        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0030:"), message);
        assertTrue(message.contains(jar.toString()), message);
    }

    @Test
    void ac_rep_38_accepts_a_split_resource_directory_without_another_modules_descriptor() throws Exception {
        ReportMojo mojo = recordedFixture();
        sqlSidecar(mojo);
        mojo.failOn = "blocker";
        Path resources = temp.resolve("resources");
        Path baseline = resources.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "table payment -> billingDb:public.orders\n");
        Path descriptor = resources.resolve("META-INF/topolith/modules/inventory.properties");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "format-version=1\nid=inventory\npackage=example.inventory\napi-version=1\n");
        mojo.runtimeClasspathElements = List.of(resources.toString());

        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0030:"), message);
        assertTrue(message.contains(resources.toString()), message);

        Files.delete(descriptor);
        mojo.execute();
        assertSqlReports("COST");
    }

    @Test
    void ac_rep_38_rejects_two_accepted_baseline_copies_instead_of_merging_them() throws Exception {
        ReportMojo mojo = recordedFixture();
        sqlSidecar(mojo);
        mojo.failOn = "blocker";
        String resource = BoundaryBaseline.resource("payment");
        write(resource, "table-frozen\n");
        Path resources = temp.resolve("resources");
        Path duplicate = resources.resolve(resource);
        Files.createDirectories(duplicate.getParent());
        Files.writeString(duplicate, "table payment -> billingDb:public.orders\n");
        mojo.runtimeClasspathElements = List.of(resources.toString());

        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0030:"), message);
        assertTrue(message.contains(temp.resolve("classes").toString()), message);
        assertTrue(message.contains(resources.toString()), message);
    }

    @Test
    void ac_rep_38_rejects_duplicate_baselines_when_a_directory_root_is_a_symlink() throws Exception {
        ReportMojo mojo = recordedFixture();
        sqlSidecar(mojo);
        mojo.failOn = "blocker";
        String resource = BoundaryBaseline.resource("payment");
        write(resource, "table payment -> billingDb:public.orders\n");
        Path resources = temp.resolve("resources");
        Path duplicate = resources.resolve(resource);
        Files.createDirectories(duplicate.getParent());
        Files.writeString(duplicate, "table-frozen\n");
        Path link = Files.createSymbolicLink(temp.resolve("linked-resources"), resources);
        mojo.runtimeClasspathElements = List.of(link.toString());

        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0030:"), message);
        assertTrue(message.contains(temp.resolve("classes").toString()), message);
        assertTrue(message.contains(link.toString()), message);
    }

    @Test
    void ac_rep_37_report_rejects_invalid_sql_sidecars_under_both_fail_on_settings() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path sidecar = sqlSidecar(mojo);
        String valid = Files.readString(sidecar);
        for (String malformed : List.of(valid.replace("\"count\":2", "\"count\":0"),
                valid.replace("\"single-data-source\":true", "\"single-data-source\":\"true\""),
                valid.stripTrailing(),
                valid + valid.substring(valid.indexOf('\n') + 1))) {
            Files.writeString(sidecar, malformed);
            assertRecordedFailure(mojo, "TL0083");
        }
        Files.writeString(sidecar, valid.replace("\"run-id\":\"run\"", "\"run-id\":\"foreign\""));
        assertRecordedFailure(mojo, "TL0084");
        Files.writeString(sidecar, valid.replace("\"participant-id\":\"p\"", "\"participant-id\":\"foreign\""));
        assertRecordedFailure(mojo, "TL0084");
        Files.writeString(sidecar, valid);
        Files.writeString(sidecar.resolveSibling("unlisted.jsonl"), valid);
        assertRecordedFailure(mojo, "TL0084");
        Files.delete(sidecar.resolveSibling("unlisted.jsonl"));
        Files.delete(sidecar);
        assertRecordedFailure(mojo, "TL0084");
    }

    @Test
    void ac_rep_37_duplicate_sql_claim_names_its_sidecar() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path sidecar = sqlSidecar(mojo);
        Path manifest = sidecar.getParent().getParent().resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("}],\"contexts\"",
                "},{\"id\":\"q\",\"status\":\"complete\",\"files\":[],\"sql-files\":[\"sql/p.jsonl\"]}],\"contexts\""));
        assertRecordedFailure(mojo, "TL0083");
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("sql/p.jsonl"));
    }

    private Path sqlSidecar(ReportMojo mojo) throws Exception {
        Path run = Path.of(mojo.recordingDirectory, "runs", "run");
        Path manifest = run.resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("\"files\":[\"Test.jsonl\"]",
                "\"sql-files\":[\"sql/p.jsonl\"],\"files\":[\"Test.jsonl\"]"));
        Files.createDirectories(run.resolve("sql"));
        return Files.writeString(run.resolve("sql/p.jsonl"),
                SqlHitEvidence.format("run", "p", Map.of(new SqlHitEvidence.Key("payment", "billingDb",
                        "public.orders", "order", "PaymentQuery.jdbc", true), 2L)));
    }

    private void assertSqlReports(String severity) throws Exception {
        Path report = temp.resolve("target/topolith/report");
        String json = Files.readString(report.resolve("payment.json"));
        String markdown = Files.readString(report.resolve("payment.md"));
        for (String value : List.of(severity, "SHARED_TABLE", "recorded", "PaymentQuery.jdbc", "public.orders")) {
            assertTrue(json.contains(value), json);
            assertTrue(markdown.contains(value.replace(".", "\\.")), markdown);
        }
        assertTrue(json.contains("\"report-version\": 1"), json);
        assertTrue(json.contains("\"source\": \"recorded\""), json);
        assertTrue(json.contains("\"data-source\": \"billingDb\""), json);
        assertTrue(json.contains("\"count\": \"2\""), json);
        assertTrue(markdown.contains("| evidence.source | recorded |"), markdown);
        assertTrue(markdown.contains("| evidence.data-source | billingDb |"), markdown);
        assertTrue(markdown.contains("| evidence.count | 2 |"), markdown);
    }

    private void assertRecordedFailure(ReportMojo mojo, String code) throws Exception {
        for (String failOn : List.of("none", "blocker")) {
            mojo.failOn = failOn;
            String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(message.startsWith(code + ": "), message);
            for (String extension : List.of("json", "md")) {
                String output = Files.readString(temp.resolve("target/topolith/report/payment." + extension));
                assertTrue(output.contains(code), output);
                assertFalse(output.contains("\"coverage\": \"verified\""), output);
                assertFalse(output.contains(mojo.recordingDirectory), output);
            }
        }
    }

    @Test
    void ac_rep_33_goal_rejects_class_owned_context_counts_under_both_settings() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        String original = Files.readString(manifest);
        for (String audit : List.of(audit(1, 0), audit(0, 1))) {
            for (int gaps : List.of(0, 1)) {
                String context = "{\"id\":\"ctx\",\"policy\":\"causal\",\"capabilities\":" + capabilities()
                        + ",\"audit\":" + audit.replace("\"linkage-gaps\":0", "\"linkage-gaps\":" + gaps) + "}";
                Files.writeString(manifest, original.replace("\"contexts\":[]", "\"contexts\":[" + context + "]"));
                assertRecordedFailure(mojo, "TL0083");
            }
        }
    }

    @Test
    void ac_rep_33_goal_rejects_duplicate_participant_ids_under_both_settings() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        String original = Files.readString(manifest);
        for (String participant : List.of(
                "{\"id\":\"p\",\"status\":\"complete\",\"files\":[]}",
                "{\"id\":\"p\",\"status\":\"open\",\"files\":[]}",
                "{\"id\":\"p\",\"status\":\"complete\",\"files\":[\"Extra.jsonl\"]}")) {
            Files.writeString(manifest, original.replace("}],\"contexts\":[]}",
                    "}," + participant + "],\"contexts\":[]}"));
            assertRecordedFailure(mojo, "TL0083");
        }
    }

    @Test
    void ac_rep_33_goal_rejects_competing_file_claims_under_both_settings() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        String original = Files.readString(manifest);
        String duplicate = original.replace("}],\"contexts\":[]}",
                "},{\"id\":\"q\",\"status\":\"complete\",\"files\":[\"Test.jsonl\"]}],\"contexts\":[]}");
        for (String envelope : List.of(duplicate,
                duplicate.replace("}],\"contexts\":[]}",
                        "},{\"id\":\"r\",\"status\":\"open\",\"files\":[]}],\"contexts\":[]}"),
                duplicate.replaceFirst("\\[\"Test.jsonl\"\\]", "[\"Extra.jsonl\",\"Test.jsonl\"]"))) {
            Files.writeString(manifest, envelope);
            assertRecordedFailure(mojo, "TL0083");
        }
    }

    @Test
    void ac_rep_33_goal_inventory_mismatches_are_unavailable_under_both_settings() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        String maven = Files.readString(manifest).replace("launcher-session", "maven-executions");
        Files.writeString(manifest, maven.replace("\"expected-classes\":null", "\"expected-classes\":[\"Test\"]"));
        mojo.execute();
        assertTrue(Files.readString(temp.resolve("target/topolith/report/payment.json"))
                .contains("\"coverage-scope\": \"maven-executions\""));
        for (String expected : List.of("[\"Other\",\"Test\"]", "[]", "[\"Other\"]")) {
            Files.writeString(manifest, maven.replace("\"expected-classes\":null", "\"expected-classes\":" + expected));
            assertRecordedFailure(mojo, "TL0084");
            assertTrue(Files.readString(temp.resolve("target/topolith/report/payment.json"))
                    .contains("Rerun the recording."));
        }
    }

    @Test
    void ac_rep_33_goal_inventory_mismatch_with_incomplete_classes_is_unavailable() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path run = Path.of(mojo.recordingDirectory, "runs/run");
        Path manifest = run.resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("launcher-session", "maven-executions")
                .replace("\"expected-classes\":null", "\"expected-classes\":[\"Other\"]"));
        Path file = run.resolve("Test.jsonl");
        String original = Files.readString(file);
        for (String evidence : List.of(original.replaceFirst("\"run-id\":\"run\"", "\"run-id\":\"foreign\""),
                original.replace("\"status\":\"complete\"", "\"status\":\"open\""),
                original.replace("\"eligible-starts\":0", "\"eligible-starts\":1")
                        .replace("\"unattributed\":0", "\"unattributed\":1"))) {
            Files.writeString(file, evidence);
            assertRecordedFailure(mojo, "TL0084");
        }
    }

    @Test
    void ac_rep_33_goal_inventory_mismatch_does_not_hide_malformed_evidence() throws Exception {
        ReportMojo mojo = recordedFixture();
        Path run = Path.of(mojo.recordingDirectory, "runs/run");
        Path manifest = run.resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("launcher-session", "maven-executions")
                .replace("\"expected-classes\":null", "\"expected-classes\":[\"Other\"]"));
        Path file = run.resolve("Test.jsonl");
        String original = Files.readString(file);
        for (String evidence : List.of(original.substring(0, original.length() - 1),
                original.replace("\"format-version\":2", "\"format-version\":3"),
                original.replace("\"eligible-starts\":0", "\"eligible-starts\":1"))) {
            Files.writeString(file, evidence);
            assertRecordedFailure(mojo, "TL0083");
        }
        Files.writeString(file, original);
        Files.writeString(manifest, Files.readString(manifest).replace("Test.jsonl", "../Test.jsonl"));
        assertRecordedFailure(mojo, "TL0083");
    }

    @Test
    void ac_rep_32_goal_consumes_named_finalized_zero_call_run() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingRunId = "run";
        Path root = temp.resolve("recordings");
        mojo.recordingDirectory = root.toString();
        Path run = root.resolve("runs/run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run\"}");
        Files.writeString(run.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"run\","
                + "\"status\":\"complete\",\"coverage-scope\":\"launcher-session\","
                + "\"expected-classes\":null,\"files\":[],\"participants\":[{\"id\":\"p\","
                + "\"status\":\"complete\",\"files\":[]}],\"contexts\":[]}");
        mojo.execute();
        String json = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertTrue(json.contains("\"run-id\": \"run\""));
        assertTrue(json.contains("\"coverage\": \"verified\""));
        assertTrue(json.contains("\"recorded-files\": 0"));
    }

    @Test
    void ac_rep_33_v2_failures_apply_under_both_fail_on_settings() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingRunId = "run";
        Path root = temp.resolve("recordings");
        mojo.recordingDirectory = root.toString();
        Path run = root.resolve("runs/run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run\"}");
        Path manifest = run.resolve("manifest.json");
        String incomplete = "{\"format-version\":2,\"run-id\":\"run\",\"status\":\"open\","
                + "\"coverage-scope\":\"launcher-session\",\"expected-classes\":null,"
                + "\"files\":[],\"participants\":[],\"contexts\":[]}";
        for (String failOn : List.of("none", "blocker")) {
            mojo.failOn = failOn;
            Files.writeString(manifest, incomplete);
            assertTrue(assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute)
                    .getMessage().contains("TL0084"));
            String output = Files.readString(temp.resolve("target/topolith/report/payment.json"));
            assertTrue(output.contains("TL0084"));
            assertTrue(output.contains("launcher-session"));
            assertTrue(output.contains("\"status\": \"open\""));
            assertFalse(output.contains(root.toString()));
            Files.writeString(run.resolve("Test.jsonl"), "{\"type\":\"audit\",\"fixture\":2,"
                    + "\"reasons\":[{\"code\":\"class-fixture\"}]}\n");
            Files.writeString(manifest, incomplete.replace("\"files\":[]", "\"files\":[\"Test.jsonl\"]"));
            assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
            output = Files.readString(temp.resolve("target/topolith/report/payment.json"));
            assertTrue(output.contains("class-fixture"));
            assertTrue(output.contains("\"fixture\": 2"));
            Files.writeString(manifest, "{");
            assertTrue(assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute)
                    .getMessage().contains("TL0083"));
        }
    }

    @Test
    void ac_rep_32_goal_requires_explicit_run_and_does_not_read_stale_files() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingDirectory = null;
        Path stale = temp.resolve("target/topolith/calls/Test.jsonl");
        Files.createDirectories(stale.getParent());
        Files.writeString(stale, "{\n");
        mojo.execute();
        mojo.recordCalls = true;
        assertTrue(assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute)
                .getMessage().contains("TL0084"));
    }

    @Test
    void ac_rep_33_missing_selection_replaces_stale_verified_reports() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingDirectory = null;
        mojo.recordCalls = true;
        Path report = temp.resolve("target/topolith/report/payment.json");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "stale verified report");
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0084"));
        String output = Files.readString(report);
        assertTrue(output.contains("TL0084"));
        assertFalse(output.contains("stale verified"));
        assertTrue(Files.readString(report.resolveSibling("payment.md")).contains("TL0084"));
    }

    @Test
    void ac_rep_33_malformed_run_keeps_static_blocker_diagnostic() throws Exception {
        ReportMojo mojo = fixture(true);
        mojo.recordedFormat = "v2";
        mojo.failOn = "blocker";
        mojo.recordingRunId = "run";
        mojo.recordingDirectory = temp.resolve("recordings").toString();
        Path run = Path.of(mojo.recordingDirectory, "runs", "run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run\"}");
        Files.writeString(run.resolve("manifest.json"), "{");
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("TL0083"));
        assertTrue(message.contains("TL0082"), message);
    }

    @Test
    void ac_rep_33_malformed_claim_is_identified_in_failure_and_report() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.recordedFormat = "v2";
        mojo.recordingRunId = "run";
        mojo.recordingDirectory = temp.resolve("recordings").toString();
        Path run = Path.of(mojo.recordingDirectory, "runs", "run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{");
        Files.writeString(run.resolve("manifest.json"), "{}");
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("calls/runs/run/claim.json"), message);
        String json = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertTrue(json.contains("calls/runs/run/claim.json"), json);
        assertTrue(json.contains("\"unreadable\": [\"calls/runs/run/claim.json\"]"), json);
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
    void ac_topo_19_uses_target_and_shared_file_parameters() throws Exception {
        try (var stream = ReportMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(stream);
            var xpath = XPathFactory.newInstance().newXPath();
            var config = "/plugin/mojos/mojo[goal='report']/configuration/";
            assertEquals("${topolith.target}", xpath.evaluate(config + "target", descriptor));
            assertEquals("${topolith.topology.file}", xpath.evaluate(config + "topologyFile", descriptor));
        }
        var root = new MavenProject();
        root.setFile(temp.resolve("pom.xml").toFile());
        var host = new MavenProject();
        host.setFile(temp.resolve("host/pom.xml").toFile());
        var mojo = fixture(true);
        mojo.session = new MavenSession(null, null, new DefaultMavenExecutionRequest(),
                new DefaultMavenExecutionResult());
        mojo.session.setProjects(List.of(root, host));
        mojo.session.setCurrentProject(host);
        Files.writeString(temp.resolve("topology.yml"), """
                version: 1
                deployables:
                  together:
                    modules: {payment: {mode: internal}, user: {mode: internal}}
                """);
        Path json = temp.resolve("target/topolith/report/payment.json");
        Path markdown = temp.resolve("target/topolith/report/payment.md");
        mojo.execute();
        String defaultJson = Files.readString(json);
        String defaultMarkdown = Files.readString(markdown);
        assertTrue(defaultJson.contains("FROZEN_NON_API_REFERENCE"), defaultJson);
        mojo.target = "together";
        mojo.execute();
        assertFalse(Files.readString(json).contains("FROZEN_NON_API_REFERENCE"));
        mojo.topologyFile = temp.resolve("override.yml").toFile();
        Files.writeString(mojo.topologyFile.toPath(), """
                version: 1
                deployables:
                  together:
                    modules: {payment: {mode: internal}}
                """);
        mojo.execute();
        assertEquals(defaultJson, Files.readString(json));
        assertEquals(defaultMarkdown, Files.readString(markdown));
        mojo.target = null;
        mojo.topologyFile = temp.resolve("absent.yml").toFile();
        mojo.execute();
        assertEquals(defaultJson, Files.readString(json));
        assertEquals(defaultMarkdown, Files.readString(markdown));
    }

    @Test
    void ac_topo_19_target_must_run_the_selected_module_internally() throws Exception {
        var mojo = fixture(false);
        mojo.topologyFile = temp.resolve("topology.yml").toFile();
        Files.writeString(mojo.topologyFile.toPath(), """
                version: 1
                deployables:
                  absent: {modules: {}}
                  inactive: {modules: {payment: {mode: none}}}
                """);
        for (String target : List.of("absent", "inactive")) {
            mojo.target = target;
            String failure = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(failure.contains("TL0088"), failure);
            assertTrue(failure.contains("report target '" + target + "'"), failure);
            assertTrue(failure.contains("set its mode to internal"), failure);
        }
        mojo.target = "unknown";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0085"));
    }

    @Test
    void ac_topo_19_untargeted_reports_match_m13_verified_bytes() throws Exception {
        var mojo = fixture(true);
        mojo.recordedFormat = "v2";
        mojo.recordingDirectory = null;
        mojo.execute();
        for (String extension : List.of("md", "json")) {
            String name = "payment." + extension;
            // Both snapshots were rendered by the m13-verified goal from fixture(true).
            try (var expected = getClass().getResourceAsStream("/report-untargeted/" + name)) {
                assertNotNull(expected, name);
                assertArrayEquals(expected.readAllBytes(),
                        Files.readAllBytes(temp.resolve("target/topolith/report").resolve(name)), name);
            }
        }
    }

    @Test
    void ac_topo_19_invalid_targets_replace_findings_for_each_recording_selection() throws Exception {
        var mojo = fixture(true);
        write("META-INF/topolith/apis/payment.properties",
                "format-version=1\nid=payment\napi-packages=example.payment.api\napi-version=1\n"
                        + "publishes=example.payment.api.PaymentEvent\n");
        write("META-INF/topolith/apis/user.properties",
                "format-version=1\nid=user\napi-packages=example.user.api\napi-version=1\n"
                        + "listens=example.payment.api.PaymentEvent\n");
        mojo.topologyFile = temp.resolve("privateTopology.yml").toFile();
        Files.writeString(mojo.topologyFile.toPath(), """
                version: 1
                deployables:
                  together: {modules: {payment: internal, user: internal}}
                  separated: {modules: {payment: internal}}
                  inactive: {modules: {payment: none}}
                """);
        Path v1 = temp.resolve("privateRecordings-v1");
        Path v2 = temp.resolve("privateRecordings-v2");
        writeTargetRecordings(v1, v2);
        Path json = temp.resolve("target/topolith/report/payment.json");
        for (String selection : List.of("static", "v1", "v2")) {
            mojo.recordedFormat = selection.equals("v1") ? "v1" : "v2";
            mojo.recordingRunId = selection.equals("v2") ? "run" : null;
            mojo.recordingDirectory = switch (selection) {
                case "v1" -> v1.toString();
                case "v2" -> v2.toString();
                default -> null;
            };
            mojo.target = "together";
            mojo.execute();
            assertEquals(List.of(), ((Map<?, ?>) RecordingFiles.parse(Files.readString(json))).get("findings"));
            mojo.target = "separated";
            mojo.execute();
            String report = Files.readString(json);
            assertTrue(report.contains("FROZEN_NON_API_REFERENCE"), report);
            assertTrue(report.contains("EVENT_BOUNDARY"), report);
            assertEquals(!selection.equals("static"), report.contains("MEASURED_CALL_VOLUME"), report);

            String scope = selection.equals("v2") ? "launcher-session" : "unknown";
            mojo.target = "unknown";
            String status = selection.equals("v2") ? "complete" : "unknown";
            assertTargetFailure(mojo, "TL0085", "Could not select deployable 'unknown'", scope, status);
            mojo.target = "inactive";
            assertTargetFailure(mojo, "TL0088", "report target 'inactive' does not run module 'payment' internally",
                    scope, status);
        }
    }

    @Test
    void ac_topo_19_target_failure_does_not_use_scope_from_a_foreign_manifest() throws Exception {
        var mojo = fixture(true);
        recordingWithTarget(mojo);
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, """
                {"format-version":2,"run-id":"foreign","coverage-scope":"maven-executions","status":"complete"}
                """);
        mojo.target = "unknown";
        assertTargetFailure(mojo, "TL0085", "Could not select deployable 'unknown'", "unknown", "unknown");
    }

    @Test
    void ac_topo_19_target_failure_omits_paths_and_unsafe_names_from_both_reports() throws Exception {
        var mojo = fixture(true);
        recordingWithTarget(mojo);
        mojo.recordingRunId = null;
        mojo.recordingDirectory = null;
        for (String unsafe : List.of("/home/ci/deployments/privateTarget.yml", "ci\\privateTarget.yml",
                "privateTarget name")) {
            mojo.target = unsafe;
            assertTargetFailure(mojo, "TL0085", "The requested target is not a deployable in the topology file",
                    "unknown", "unknown", "privateTarget");
        }

        mojo.target = "/home/ci/deployments/privateTarget.yml";
        Files.writeString(mojo.topologyFile.toPath(), """
                version: 1
                deployables:
                  /home/ci/deployments/privateTarget.yml: {modules: {payment: none}}
                """);
        assertTargetFailure(mojo, "TL0088", "The requested target does not run module 'payment' internally",
                "unknown", "unknown", "privateTarget");
    }

    @Test
    void ac_topo_19_target_failure_ignores_manifest_scope_and_status_without_version_two() throws Exception {
        var mojo = fixture(true);
        recordingWithTarget(mojo);
        Path manifest = Path.of(mojo.recordingDirectory, "runs/run/manifest.json");
        Files.createDirectories(manifest.getParent());
        mojo.target = "unknown";
        for (String version : List.of("\"format-version\":1,", "")) {
            Files.writeString(manifest, "{" + version
                    + "\"run-id\":\"run\",\"coverage-scope\":\"launcher-session\",\"status\":\"complete\"}");
            assertTargetFailure(mojo, "TL0085", "deployable 'unknown'", "unknown", "unknown");
        }
    }

    private void assertTargetFailure(ReportMojo mojo, String code, String description, String scope, String status,
                                     String... omitted) throws Exception {
        String failure = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(failure.startsWith(code + ": "), failure);
        for (String extension : List.of("json", "md")) {
            String report = Files.readString(temp.resolve("target/topolith/report/payment." + extension));
            assertTrue(report.contains(code + ": "), report);
            assertFalse(report.contains(temp.toString()), report);
            assertFalse(report.contains("privateTopology"), report);
            assertFalse(report.contains("privateRecordings"), report);
            for (String value : omitted) {
                assertFalse(report.contains(value), report);
            }
            assertTrue(report.contains(description), report);
            if (extension.equals("json")) {
                var output = (Map<?, ?>) RecordingFiles.parse(report);
                var recording = (Map<?, ?>) output.get("recording");
                assertEquals(1L, output.get("report-version"));
                assertEquals(scope, recording.get("coverage-scope"));
                assertEquals(status, recording.get("status"));
                assertEquals(List.of(), output.get("findings"));
            } else {
                assertTrue(report.contains("report-version: 1\n"), report);
                assertTrue(report.contains("| coverage-scope | " + scope.replace("-", "\\-") + " |"), report);
                assertTrue(report.contains("| status | " + status + " |"), report);
                assertTrue(report.contains("## Findings\n\nNo findings.\n"), report);
            }
        }
    }

    private void writeTargetRecordings(Path v1, Path v2) throws Exception {
        String call = "\"test\":\"Test#run\",\"caller\":\"user\",\"callee\":\"payment\","
                + "\"contract\":\"example.Api\",\"method\":\"run\",\"count\":1,\"largest-per-root\":1,"
                + "\"in-transaction\":0,\"roots\":[{\"root\":0,\"count\":1}],\"nested\":[]";
        Files.createDirectories(v1);
        Files.writeString(v1.resolve("Test.jsonl"), "{" + call + "}\n");
        Path run = v2.resolve("runs/run");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run\"}");
        Files.writeString(run.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"run\","
                + "\"status\":\"complete\",\"coverage-scope\":\"launcher-session\",\"expected-classes\":null,"
                + "\"files\":[\"Test.jsonl\"],\"participants\":[{\"id\":\"p\",\"status\":\"complete\","
                + "\"files\":[\"Test.jsonl\"]}],\"contexts\":[]}");
        Files.writeString(run.resolve("Test.jsonl"),
                "{\"type\":\"header\",\"format-version\":2,\"run-id\":\"run\",\"test-class\":\"Test\"}\n"
                        + "{\"type\":\"call\"," + call + "}\n" + audit(1, 0) + "\n");
    }

    @Test
    void ac_topo_19_incomplete_recording_keeps_the_target_peer_placement() throws Exception {
        var mojo = fixture(true);
        recordingWithTarget(mojo);
        mojo.failOn = "blocker";
        String failure = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(failure.contains("TL0084"), failure);
        assertFalse(failure.contains("TL0082"), failure);
        String report = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertFalse(report.contains("FROZEN_NON_API_REFERENCE"), report);
    }

    private void recordingWithTarget(ReportMojo mojo) throws Exception {
        mojo.recordedFormat = "v2";
        mojo.recordingRunId = "run";
        mojo.target = "together";
        mojo.topologyFile = temp.resolve("topology.yml").toFile();
        Files.writeString(mojo.topologyFile.toPath(), """
                version: 1
                deployables:
                  together: {modules: {payment: internal, user: internal}}
                """);
    }

    @Test
    void ac_rep_04_unknown_and_absent_implementations_fail() throws Exception {
        ReportMojo mojo = fixture(false);
        mojo.module = "unknown";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("TL0081"));
        Files.delete(temp.resolve("classes/example/payment/Payment.class"));
        mojo.module = "payment";
        mojo.recordedFormat = "v1";
        mojo.recordingDirectory = temp.resolve("target/topolith/calls").toString();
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
    void ac_rep_27_bad_recording_fails_under_both_settings_with_blockers_preserved() throws Exception {
        ReportMojo mojo = fixture(true);
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        Files.writeString(calls.resolve("Test.jsonl"), "{\n");
        for (String mode : List.of("none", "blocker")) {
            mojo.failOn = mode;
            String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(message.contains("TL0083"), message);
            assertTrue(message.contains("calls/Test.jsonl"), message);
            assertEquals(mode.equals("blocker"), message.contains("TL0082"), message);
        }
    }

    @Test
    void ac_rep_27_multiple_bad_files_are_named_before_other_unreadable_inputs() throws Exception {
        ReportMojo mojo = fixture(false);
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        String valid = "{\"test\":\"Good#run\",\"caller\":\"_host\",\"callee\":\"payment\","
                + "\"contract\":\"example.Api\",\"method\":\"run\",\"count\":1,\"largest-per-root\":1,"
                + "\"in-transaction\":0,\"roots\":[{\"root\":0,\"count\":1}],\"nested\":[]}\n";
        for (int i = 0; i < 12; i++) write("aaa/Bad" + i + ".class", "broken");
        Files.writeString(calls.resolve("Good.jsonl"), valid);
        Files.writeString(calls.resolve("Bad.jsonl"), valid.replace("Good#run", "Bad#run").stripTrailing());
        Files.writeString(calls.resolve("Other.jsonl"), "{\n");
        for (String mode : List.of("none", "blocker")) {
            mojo.failOn = mode;
            String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(message.contains("calls/Bad.jsonl"), message);
            assertTrue(message.contains("calls/Other.jsonl"), message);
            assertTrue(message.contains("rerun the tests that write target/topolith/calls"), message);
        }
    }

    @Test
    void ac_rep_27_a_copied_file_fails_on_test_class_filename_mismatch() throws Exception {
        ReportMojo mojo = fixture(false);
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        String row = "{\"test\":\"Test#run\",\"caller\":\"_host\",\"callee\":\"payment\","
                + "\"contract\":\"example.Api\",\"method\":\"run\",\"count\":1,\"largest-per-root\":1,"
                + "\"in-transaction\":0,\"roots\":[{\"root\":0,\"count\":1}],\"nested\":[]}\n";
        Files.writeString(calls.resolve("Test.jsonl"), row);
        Files.writeString(calls.resolve("Copy.jsonl"), row);
        for (String mode : List.of("none", "blocker")) {
            mojo.failOn = mode;
            String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(message.contains("TL0083"), message);
            assertTrue(message.contains("calls/Copy.jsonl"), message);
            assertTrue(message.contains("test class matches its filename"), message);
        }
    }

    @Test
    void ac_rep_23_goal_reads_recorded_files_and_applies_threshold() throws Exception {
        ReportMojo mojo = fixture(false);
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        Files.writeString(calls.resolve("Test.jsonl"), "{\"test\":\"Test#run\","
                + "\"caller\":\"_host\",\"callee\":\"payment\",\"contract\":\"example.Api\","
                + "\"method\":\"run\",\"count\":2,\"largest-per-root\":2,\"in-transaction\":0,"
                + "\"roots\":[{\"root\":0,\"count\":2}],\"nested\":[]}\n");
        mojo.chattyThreshold = "1";
        mojo.execute();
        String json = Files.readString(temp.resolve("target/topolith/report/payment.json"));
        assertTrue(json.contains("CHATTY_CALL"), json);
        assertTrue(json.contains("Test#run"), json);
        mojo.failOn = "blocker";
        mojo.execute();
        assertEquals(json, Files.readString(temp.resolve("target/topolith/report/payment.json")));
        mojo.chattyThreshold = "2";
        mojo.execute();
        assertFalse(Files.readString(temp.resolve("target/topolith/report/payment.json")).contains("CHATTY_CALL"));
    }

    @Test
    void ac_rep_24_invalid_threshold_names_property_and_value() throws Exception {
        ReportMojo mojo = fixture(false);
        for (String value : List.of("-1", "abc", "+5")) {
            mojo.chattyThreshold = value;
            String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
            assertTrue(message.contains("topolith.report.chatty-threshold"), message);
            assertTrue(message.contains(value), message);
        }
    }

    @Test
    void ac_rep_22_pom_packaging_is_skipped_and_a_missing_classes_directory_says_to_compile() throws Exception {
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
    void ac_rep_27_only_a_bad_recording_does_not_name_migrations() throws Exception {
        ReportMojo mojo = fixture(true);
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        Files.writeString(calls.resolve("Test.jsonl"), "{\n");
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("rerun the tests that write target/topolith/calls"), message);
        assertFalse(message.contains("migrations"), message);
        assertFalse(message.contains("ASM"), message);
    }

    @Test
    void ac_rep_27_a_bad_recording_and_a_bad_migration_name_both_fixes() throws Exception {
        ReportMojo mojo = fixture(true);
        write("db/shared/broken.xml", "<changelog>");
        Path calls = temp.resolve("target/topolith/calls");
        Files.createDirectories(calls);
        Files.writeString(calls.resolve("Test.jsonl"), "{\n");
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.contains("calls/Test.jsonl") && message.contains("db/shared/broken.xml"), message);
        assertTrue(message.contains("malformed migrations"), message);
        assertTrue(message.contains("rerun the tests that write target/topolith/calls"), message);
    }

    @Test
    void ac_rep_22_unreadable_inputs_warn_under_none_and_fail_with_tl0083_under_blocker() throws Exception {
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
    void ac_rep_22_blockers_and_unreadable_inputs_fail_with_both_codes() throws Exception {
        ReportMojo mojo = fixture(true);
        write("db/shared/broken.xml", "<changelog>");
        mojo.failOn = "blocker";
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith("TL0083: "), message);
        assertTrue(message.indexOf("\nTL0082: 1 blocker(s) under fail-on=blocker. ") > 0, message);
        assertTrue(message.contains("payment.md"), message);
    }

    @Test
    void ac_rep_22_a_long_unreadable_list_is_capped_in_the_log_and_the_failure_but_not_the_report() throws Exception {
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
