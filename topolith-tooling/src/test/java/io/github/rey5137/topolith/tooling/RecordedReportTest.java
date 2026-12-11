package io.github.rey5137.topolith.tooling;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence.Key;
import io.github.rey5137.topolith.core.internal.TableOwnership.Identity;

import io.github.rey5137.topolith.tooling.internal.CallSiteIndex;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.tooling.internal.RecordedEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RecordedReportTest {
    @TempDir Path directory;

    private String row(String caller, String callee, int count, int root, String nested) {
        return "{\"test\":\"Test#run\",\"caller\":\"" + caller + "\",\"callee\":\"" + callee
                + "\",\"contract\":\"sample.Api\",\"method\":\"call\",\"count\":" + count
                + ",\"largest-per-root\":" + count + ",\"in-transaction\":1,\"roots\":[{\"root\":" + root
                + ",\"count\":" + count + "}],\"nested\":" + nested + "}\n";
    }

    private RecordedEvidence.Result read(int threshold) throws Exception {
        var model = ClassPathModel.read(List.of());
        return RecordedEvidence.read(directory, "order", threshold, model, new CallSiteIndex(model));
    }

    private String capabilities() {
        var values = new java.util.LinkedHashMap<String, Boolean>();
        io.github.rey5137.topolith.core.internal.RecordingFiles.CAPABILITIES.forEach(key -> values.put(key, false));
        return io.github.rey5137.topolith.core.internal.RecordingFiles.encode(values);
    }

    @Test
    void ac_rep_37_ac_rep_38_aggregate_participants_and_match_resolved_names_offline() throws Exception {
        Path run = directory.resolve("runs/run-1");
        Files.createDirectories(run.resolve("sql"));
        Files.writeString(run.resolve("claim.json"), RecordingFiles.encode(RecordingFiles.claim("run-1")));
        var first = Map.of(
                hit("main", "public.orders", true), 2L,
                hit("ledger", "warehouse.accounting.orders", false), 7L,
                hit("backup", "warehouse.accounting.orders", false), 11L,
                hit("reporting", "public.orders", false), 13L,
                new Key("catalog", "ledger", "public.products", "inventory", "ProductQuery.run", true), 17L);
        Files.writeString(run.resolve("sql/a.jsonl"), SqlHitEvidence.format("run-1", "a", first));
        Files.writeString(run.resolve("sql/b.jsonl"), SqlHitEvidence.format("run-1", "b",
                Map.of(hit("main", "public.orders", false), 3L, hit("reporting", "public.orders", true), 19L)));
        var participants = List.of(
                Map.of("id", "a", "status", "complete", "files", List.of(), "sql-files", List.of("sql/a.jsonl")),
                Map.of("id", "b", "status", "complete", "files", List.of(), "sql-files", List.of("sql/b.jsonl")));
        var manifest = RecordingFiles.manifest("run-1", "complete", "launcher-session", null, List.of(),
                participants, List.of());
        manifest.put("sql-files", List.of("sql/a.jsonl", "sql/b.jsonl"));
        Files.writeString(run.resolve("manifest.json"), RecordingFiles.encode(manifest));

        Path baseline = directory.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "table-frozen\n");
        assertEquals(4, sqlFindings("order", Set.of()).size());
        assertTrue(sqlFindings("order", Set.of()).stream()
                .allMatch(finding -> finding.severity() == ExtractionReport.Severity.BLOCKER));
        Files.writeString(baseline, """
                table payment -> main:public.orders
                table payment -> ledger:warehouse.accounting.orders
                table-frozen
                """);
        var findings = sqlFindings("order", Set.of());
        assertEquals(4, findings.size());
        assertSqlFinding(findings, "main", ExtractionReport.Severity.COST, "5");
        assertSqlFinding(findings, "ledger", ExtractionReport.Severity.COST, "7");
        assertSqlFinding(findings, "backup", ExtractionReport.Severity.BLOCKER, "11");
        assertSqlFinding(findings, "reporting", ExtractionReport.Severity.BLOCKER, "32");
        assertEquals(findings, sqlFindings("payment", Set.of()));
        assertTrue(sqlFindings("payment", Set.of("order")).isEmpty());
    }

    @Test
    void ac_rep_38_matches_a_quoted_bean_and_bare_table_offline() throws Exception {
        Key quoted = hit("read:replica.\" reporting->", "public.orders", false);
        writeSqlRun("launcher-session", null, Map.of(quoted, 2L, hit("main", "orders", true), 3L));
        Path baseline = directory.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "table payment -> \"read:replica.\"\" reporting->\":public.orders\n"
                + "table payment -> main:orders\ntable-frozen\n");

        var findings = sqlFindings("order", Set.of());
        assertEquals(2, findings.size());
        assertSqlFinding(findings, quoted.dataSource(), ExtractionReport.Severity.COST, "2");
        assertSqlFinding(findings, "main", ExtractionReport.Severity.COST, "3");
    }

    @Test
    void ac_rep_38_a_pair_frozen_on_one_sole_bean_does_not_freeze_another() throws Exception {
        writeSqlRun("launcher-session", null,
                Map.of(hit("ordersDb", "public.orders", true), 2L, hit("billingDb", "public.orders", true), 3L));
        Path baseline = directory.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "table payment -> ordersDb:public.orders\ntable-frozen\n");

        var findings = sqlFindings("order", Set.of());
        assertEquals(2, findings.size());
        assertSqlFinding(findings, "ordersDb", ExtractionReport.Severity.COST, "2");
        assertSqlFinding(findings, "billingDb", ExtractionReport.Severity.BLOCKER, "3");
    }

    @ParameterizedTest
    @CsvSource({"archive..orders, archive.orders", "archive.orders, archive..orders"})
    void ac_rep_38_keeps_catalog_only_and_schema_only_hits_distinct(String frozen, String unfrozen) throws Exception {
        var catalogOnly = new Identity("main", "archive", "", "orders");
        var schemaOnly = new Identity("main", "", "archive", "orders");
        writeSqlRun("launcher-session", null,
                Map.of(hit("main", catalogOnly.resolvedName(), true), 2L,
                        hit("main", schemaOnly.resolvedName(), true), 3L));
        Path baseline = directory.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "table payment -> main:" + frozen + "\ntable-frozen\n");

        var findings = sqlFindings("order", Set.of());
        assertEquals(2, findings.size());
        var severities = new HashMap<String, ExtractionReport.Severity>();
        findings.forEach(finding -> severities.put(finding.evidence().get("table"), finding.severity()));
        assertEquals(Map.of(frozen, ExtractionReport.Severity.COST, unfrozen, ExtractionReport.Severity.BLOCKER),
                severities);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_rep_38_a_beanless_line_invalidates_the_entire_baseline(boolean single) throws Exception {
        writeSqlRun("launcher-session", null, Map.of(hit("main", "public.orders", single), 1L));
        Path baseline = directory.resolve(BoundaryBaseline.resource("payment"));
        Files.createDirectories(baseline.getParent());
        String qualified = "table payment -> main:public.orders\n";
        String beanless = "table payment -> public.other";
        String marker = "table-frozen\n";
        Files.writeString(baseline, qualified + beanless + "\n" + marker);

        var failure = assertThrows(TopolithException.class, () -> sqlFindings("order", Set.of()));
        assertEquals(TopolithCode.TL0030, failure.code());
        assertTrue(failure.getMessage().contains(baseline.getFileName().toString()), failure.getMessage());
        assertTrue(failure.getMessage().contains(beanless), failure.getMessage());

        Files.writeString(baseline, qualified + "table payment -> main:public.other\n" + marker);
        assertSqlFinding(sqlFindings("order", Set.of()), "main", ExtractionReport.Severity.COST, "1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"classes/foreign", "classes-foreign"})
    void ac_rep_38_rejects_table_pairs_from_another_modules_descriptor_root(String foreignRoot) throws Exception {
        Path classes = directory.resolve("classes");
        Path foreign = directory.resolve(foreignRoot);
        writeModuleDescriptor(classes, "alpha");
        Path foreignDescriptor = writeModuleDescriptor(foreign, "beta");
        var hit = new Key("alpha", "main", "public.orders", "beta", "Caller.run", true);
        writeSqlRun("launcher-session", null, Map.of(hit, 1L));

        var classPath = List.of(classes, foreign);
        String resource = BoundaryBaseline.resource("alpha");
        Path baseline = foreign.resolve(resource);
        assertSqlFinding(sqlFindings(directory, classPath, "beta", Set.of()), "main",
                ExtractionReport.Severity.BLOCKER, "1", hit.callSite());
        Files.createDirectories(baseline.getParent());
        Files.writeString(baseline, "fixture.alpha.Caller -> fixture.beta.Hidden\ntable alpha -> main:public.orders\n");
        var failure = assertThrows(TopolithException.class, () -> sqlFindings(directory, classPath, "beta", Set.of()));
        assertEquals(TopolithCode.TL0030, failure.code());
        assertTrue(failure.getMessage().contains(foreign + "!/" + resource), failure.getMessage());

        Files.delete(foreignDescriptor);
        assertSqlFinding(sqlFindings(directory, classPath, "beta", Set.of()), "main",
                ExtractionReport.Severity.COST, "1", hit.callSite());
    }

    private static Path writeModuleDescriptor(Path root, String id) throws Exception {
        Path descriptor = root.resolve("META-INF/topolith/modules/" + id + ".properties");
        Files.createDirectories(descriptor.getParent());
        return Files.writeString(descriptor, """
                format-version=1
                id=%s
                package=fixture.%s
                api-packages=fixture.%s.api
                api-version=1
                """.formatted(id, id, id));
    }

    @Test
    void ac_rep_37_rejects_a_malformed_module_or_owner_id() throws Exception {
        for (Key key : List.of(new Key("BAD!", "main", "orders", "order", "PaymentQuery.run", true),
                new Key("payment", "main", "orders", "BAD!", "PaymentQuery.run", true),
                new Key("payment", "main", "orders", "a".repeat(64), "PaymentQuery.run", true))) {
            Path sidecar = writeSqlRun("launcher-session", null, Map.of(key, 1L));
            assertMalformedSidecar(sidecar);
        }
    }

    @Test
    void ac_rep_37_malformed_sql_diagnostic_takes_precedence_over_a_class_inventory_mismatch() throws Exception {
        Path sidecar = writeSqlRun("maven-executions", List.of("Missing"),
                Map.of(hit("main", "public.orders", true), 1L));
        assertEquals(TopolithCode.TL0084, assertThrows(TopolithException.class,
                () -> sqlFindings("order", Set.of())).code());

        Files.writeString(sidecar, Files.readString(sidecar).replace("\"count\":1", "\"count\":0"));
        assertMalformedSidecar(sidecar);
    }

    @Test
    void ac_rep_37_malformed_sql_evidence_precedes_missing_or_extra_claimed_files() throws Exception {
        Path sidecar = writeSqlRun("launcher-session", null, Map.of(hit("main", "public.orders", true), 1L));
        Path run = sidecar.getParent().getParent();
        Path envelope = run.resolve("manifest.json");
        String original = Files.readString(envelope);
        String valid = Files.readString(sidecar);
        Path extra = run.resolve("Unclaimed.jsonl");
        Path extraSql = sidecar.getParent().resolve("extra.jsonl");

        Files.writeString(envelope, original.replace("\"files\":[]", "\"files\":[\"Missing.jsonl\"]"));
        assertMalformedBeforeInventory(sidecar, valid);
        Files.writeString(envelope, original);
        Files.createFile(extra);
        assertMalformedBeforeInventory(sidecar, valid);
        Files.delete(extra);
        Files.createFile(extraSql);
        assertMalformedBeforeInventory(sidecar, valid);
        Files.delete(extraSql);
        Files.writeString(envelope, original.replace("[\"sql/p.jsonl\"]", "[\"sql/missing.jsonl\",\"sql/p.jsonl\"]"));
        assertMalformedBeforeInventory(sidecar, valid);
    }

    private void assertMalformedBeforeInventory(Path sidecar, String valid) throws Exception {
        Files.writeString(sidecar, valid);
        assertEquals(TopolithCode.TL0084, assertThrows(TopolithException.class,
                () -> sqlFindings("order", Set.of())).code());
        Files.writeString(sidecar, valid.replace("\"count\":1", "\"count\":0"));
        assertMalformedSidecar(sidecar);
    }

    private void assertMalformedSidecar(Path sidecar) {
        var failure = assertThrows(TopolithException.class, () -> sqlFindings("order", Set.of()));
        assertEquals(TopolithCode.TL0083, failure.code());
        assertEquals("Malformed recording: calls/runs/run-1/sql/" + sidecar.getFileName(),
                failure.diagnostics().getFirst().description());
    }

    @ParameterizedTest
    @CsvSource({
            "invalid-list, TL0083, manifest.json",
            "duplicate-path, TL0083, sql/p.jsonl",
            "malformed-sidecar, TL0083, sql/p.jsonl",
            "claim-mismatch, TL0084, manifest.json",
            "invalid-directory, TL0084, sql",
            "missing-sidecar, TL0084, sql/p.jsonl",
            "extra-sidecar, TL0084, sql/extra.jsonl",
            "foreign-sidecar, TL0084, sql/p.jsonl"
    })
    void ac_rep_37_sql_diagnostics_are_identical_under_two_recording_roots(String damage, TopolithCode code,
            String path) throws Exception {
        var first = sqlFailure(directory.resolve("first"), damage);
        var second = sqlFailure(directory.resolve("second"), damage);
        assertEquals(code, first.code());
        assertEquals(first.getMessage(), second.getMessage());
        String reason = code == TopolithCode.TL0083 ? "Malformed recording" : "Incomplete or foreign recording";
        assertEquals(reason + ": calls/runs/run-1/" + path, first.diagnostics().getFirst().description());
    }

    private TopolithException sqlFailure(Path root, String damage) throws Exception {
        Path sidecar = writeSqlRun(root, "launcher-session", null, Map.of(hit("main", "public.orders", true), 1L));
        Path manifest = sidecar.getParent().getParent().resolve("manifest.json");
        String listed = "\"sql-files\":[\"sql/p.jsonl\"]";
        String envelope = Files.readString(manifest);
        switch (damage) {
            case "invalid-list" -> Files.writeString(manifest, envelope.replace(listed, "\"sql-files\":false"));
            case "duplicate-path" -> Files.writeString(manifest,
                    envelope.replace(listed, "\"sql-files\":[\"sql/p.jsonl\",\"sql/p.jsonl\"]"));
            case "malformed-sidecar" -> Files.writeString(sidecar, "{");
            case "claim-mismatch" -> Files.writeString(manifest,
                    envelope.replaceFirst(Pattern.quote(listed), "\"sql-files\":[]"));
            case "invalid-directory" -> {
                Files.delete(sidecar);
                Files.delete(sidecar.getParent());
                Files.createFile(sidecar.getParent());
            }
            case "missing-sidecar" -> Files.delete(sidecar);
            case "extra-sidecar" -> Files.createFile(sidecar.resolveSibling("extra.jsonl"));
            case "foreign-sidecar" -> Files.writeString(sidecar,
                    Files.readString(sidecar).replace("\"run-id\":\"run-1\"", "\"run-id\":\"foreign\""));
            default -> throw new IllegalArgumentException(damage);
        }
        return assertThrows(TopolithException.class, () -> sqlFindings(root, "order", Set.of()));
    }

    private Path writeSqlRun(String scope, List<String> expected, Map<Key, Long> hits) throws Exception {
        return writeSqlRun(directory, scope, expected, hits);
    }

    private static Path writeSqlRun(Path root, String scope, List<String> expected, Map<Key, Long> hits)
            throws Exception {
        Path run = root.resolve("runs/run-1");
        Files.createDirectories(run.resolve("sql"));
        Files.writeString(run.resolve("claim.json"), RecordingFiles.encode(RecordingFiles.claim("run-1")));
        String sql = "sql/p.jsonl";
        var participant = Map.of("id", "p", "status", "complete", "files", List.of(), "sql-files", List.of(sql));
        var manifest = RecordingFiles.manifest("run-1", "complete", scope, expected, List.of(),
                List.of(participant), List.of());
        manifest.put("sql-files", List.of(sql));
        Files.writeString(run.resolve("manifest.json"), RecordingFiles.encode(manifest));
        return Files.writeString(run.resolve(sql), SqlHitEvidence.format("run-1", "p", hits));
    }

    private static Key hit(String bean, String table, boolean single) {
        return new Key("payment", bean, table, "order", "PaymentQuery.run", single);
    }

    private List<ExtractionReport.Finding> sqlFindings(String module, Set<String> peers) throws Exception {
        return sqlFindings(directory, module, peers);
    }

    private static List<ExtractionReport.Finding> sqlFindings(Path root, String module, Set<String> peers)
            throws Exception {
        return sqlFindings(root, List.of(root), module, peers);
    }

    private static List<ExtractionReport.Finding> sqlFindings(Path root, List<Path> classPath, String module,
            Set<String> peers) throws Exception {
        var model = ClassPathModel.read(classPath);
        return RecordedEvidence.readRun(root, "run-1", module, 10, model, new CallSiteIndex(model), peers).findings();
    }

    private static void assertSqlFinding(List<ExtractionReport.Finding> findings, String bean,
            ExtractionReport.Severity severity, String count) {
        assertSqlFinding(findings, bean, severity, count, "PaymentQuery.run");
    }

    private static void assertSqlFinding(List<ExtractionReport.Finding> findings, String bean,
            ExtractionReport.Severity severity, String count, String callSite) {
        var finding = findings.stream().filter(row -> bean.equals(row.evidence().get("data-source")))
                .findFirst().orElseThrow();
        assertEquals(ExtractionReport.Kind.SHARED_TABLE, finding.kind());
        assertEquals(severity, finding.severity());
        assertEquals(count, finding.evidence().get("count"));
        assertEquals("recorded", finding.evidence().get("source"));
        assertEquals(callSite, finding.evidence().get("call-site"));
    }

    @Test
    void ac_rep_32_reads_only_explicit_run_files() throws Exception {
        writeClassRun(directory);
        var model = ClassPathModel.read(List.of());
        var result = RecordedEvidence.readRun(directory, "run-1", "order", 10, model, new CallSiteIndex(model));
        assertEquals(1, result.files());
        assertEquals("verified", result.recording().coverage());
        assertEquals(3L, result.recording().audit().get("attributed"));
        assertEquals("Test#run", result.findings().getFirst().evidence().get("test"));
        assertTrue(result.unreadable().isEmpty());
    }

    private Path writeClassRun(Path root) throws Exception {
        Path run = root.resolve("runs/run-1");
        Files.createDirectories(run);
        Files.writeString(run.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"run-1\"}");
        Files.writeString(run.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"run-1\","
                + "\"status\":\"complete\",\"coverage-scope\":\"launcher-session\",\"expected-classes\":null,"
                + "\"files\":[\"Test.jsonl\"],\"participants\":[{\"id\":\"p\",\"status\":\"complete\","
                + "\"files\":[\"Test.jsonl\"]}],\"contexts\":[]}");
        Files.writeString(run.resolve("Test.jsonl"),
                "{\"type\":\"header\",\"format-version\":2,\"run-id\":\"run-1\",\"test-class\":\"Test\"}\n"
                + row("order", "payment", 3, 0, "[]").replaceFirst("\\{", "{\"type\":\"call\",")
                + "{\"type\":\"audit\",\"run-id\":\"run-1\",\"status\":\"complete\",\"policy\":\"causal\","
                + "\"capabilities\":" + capabilities() + ",\"eligible-starts\":3,\"attributed\":3,"
                + "\"unattributed\":0,\"late\":0,\"fixture\":0,\"autonomous\":0,\"linkage-gaps\":0,"
                + "\"outstanding\":0,\"unlinked-attributed\":0,\"reasons\":[]}\n");
        return run;
    }

    @Test
    void ac_rep_32_context_capabilities_and_reasons_are_aggregated() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path manifest = directory.resolve("runs/run-1/manifest.json");
        String audit = "{\"eligible-starts\":2,\"attributed\":0,\"unattributed\":0,"
                + "\"late\":0,\"fixture\":2,\"autonomous\":0,\"linkage-gaps\":0,"
                + "\"outstanding\":0,\"unlinked-attributed\":0,\"reasons\":[{"
                + "\"category\":\"fixture\",\"code\":\"class-fixture\",\"count\":2}]}";
        String contexts = "[{\"id\":\"one\",\"policy\":\"causal\",\"capabilities\":"
                + capabilities().replaceFirst("false", "true") + ",\"audit\":" + audit + "},{\"id\":\"two\","
                + "\"policy\":\"exclusive-context\",\"capabilities\":" + capabilities()
                + ",\"audit\":" + audit + "}]";
        Files.writeString(manifest, Files.readString(manifest).replace("\"contexts\":[]", "\"contexts\":" + contexts));
        var model = ClassPathModel.read(List.of());
        var recording = RecordedEvidence.readRun(directory, "run-1", "order", 10, model,
                new CallSiteIndex(model)).recording();
        assertEquals("mixed", recording.policy());
        assertEquals(2, recording.contexts().size());
        assertEquals(io.github.rey5137.topolith.core.internal.RecordingFiles.CAPABILITIES.size(),
                ((java.util.Map<?, ?>) recording.contexts().getFirst().get("capabilities")).size());
        assertTrue(((java.util.Map<?, ?>) recording.contexts().getFirst().get("capabilities"))
                .containsValue(true));
        assertEquals(4L, recording.audit().get("fixture"));
        assertEquals(4L, ((java.util.Map<?, ?>) ((List<?>) recording.audit().get("reasons")).getFirst()).get("count"));
    }

    @Test
    void ac_rep_32_claim_and_manifest_provenance_are_validated() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path run = directory.resolve("runs/run-1");
        Path claim = run.resolve("claim.json");
        String original = Files.readString(claim);
        Files.writeString(claim, original.replace("run-1", "foreign"));
        assertRunFailure("TL0084");
        Files.writeString(claim, original.replace("\"format-version\":2", "\"format-version\":3"));
        assertRunFailure("TL0083");
        Files.writeString(claim, original);
        Path manifest = run.resolve("manifest.json");
        String envelope = Files.readString(manifest);
        Files.writeString(manifest, envelope.replace("run-1", "foreign"));
        assertRunFailure("TL0084");
    }

    @Test
    void ac_rep_33_missing_run_fails_with_tl0084() throws Exception {
        var model = ClassPathModel.read(List.of());
        var failure = assertThrows(io.github.rey5137.topolith.core.TopolithException.class,
                () -> RecordedEvidence.readRun(directory, "missing", "order", 10, model, new CallSiteIndex(model)));
        assertTrue(failure.getMessage().contains("TL0084"));
    }

    @Test
    void ac_rep_33_unresolved_and_incomplete_runs_fail() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path run = directory.resolve("runs/run-1");
        Path manifest = run.resolve("manifest.json");
        String original = Files.readString(manifest);
        Files.writeString(manifest, original.replace("\"status\":\"complete\"", "\"status\":\"open\""));
        assertRunFailure("TL0084");
        Files.writeString(manifest, original);
        Path file = run.resolve("Test.jsonl");
        String evidence = Files.readString(file);
        Files.writeString(file, evidence.replace("\"eligible-starts\":3", "\"eligible-starts\":4")
                .replace("\"unattributed\":0", "\"unattributed\":1"));
        assertRunFailure("TL0084");
        Files.writeString(file, evidence.replace("\"attributed\":3", "\"attributed\":4"));
        assertRunFailure("TL0083");
        Files.delete(file);
        assertRunFailure("TL0084");
    }

    @Test
    void ac_rep_34_autonomous_volume_does_not_create_test_findings() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path file = directory.resolve("runs/run-1/Test.jsonl");
        String evidence = Files.readString(file).replace("\"eligible-starts\":3", "\"eligible-starts\":4")
                .replace("\"unattributed\":0", "\"unattributed\":1")
                .replace("\"autonomous\":0", "\"autonomous\":1");
        Files.writeString(file, evidence);
        var model = ClassPathModel.read(List.of());
        var result = RecordedEvidence.readRun(directory, "run-1", "order", 10, model, new CallSiteIndex(model));
        assertEquals(1, result.findings().size());
        assertEquals(1L, result.recording().audit().get("unattributed"));
    }

    @Test
    void ac_rep_32_legacy_coverage_is_unknown() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), "");
        assertEquals("unknown", read(10).recording().coverage());
        assertNull(read(10).recording().audit());
    }

    @ParameterizedTest
    @CsvSource({
            "missing-claim, claim.json",
            "missing-manifest, manifest.json",
            "foreign-claim, claim.json",
            "foreign-manifest, manifest.json",
            "open-manifest, manifest.json",
            "open-participant, manifest.json",
            "missing-participant, manifest.json",
            "missing-class, Test.jsonl",
            "foreign-header, Test.jsonl",
            "foreign-audit, Test.jsonl",
            "open-audit, Test.jsonl",
            "extra-file, Extra.jsonl"
    })
    void ac_rep_33_class_run_diagnostics_are_identical_under_two_roots(String damage, String name)
            throws Exception {
        var first = classRunFailure(directory.resolve("first"), damage);
        var second = classRunFailure(directory.resolve("second"), damage);
        assertEquals(first.getMessage(), second.getMessage());
        assertEquals("Recording coverage unavailable: calls/runs/run-1/" + name,
                first.diagnostics().getFirst().description());
    }

    private TopolithException classRunFailure(Path root, String damage) throws Exception {
        Path run = writeClassRun(root);
        Path claim = run.resolve("claim.json");
        Path manifest = run.resolve("manifest.json");
        Path file = run.resolve("Test.jsonl");
        String envelope = Files.readString(manifest);
        String evidence = Files.readString(file);
        switch (damage) {
            case "missing-claim" -> Files.delete(claim);
            case "missing-manifest" -> Files.delete(manifest);
            case "foreign-claim" -> Files.writeString(claim, Files.readString(claim).replace("run-1", "foreign"));
            case "foreign-manifest" -> Files.writeString(manifest, envelope.replace("run-1", "foreign"));
            case "open-manifest" -> Files.writeString(manifest, envelope.replaceFirst("complete", "open"));
            case "open-participant" -> Files.writeString(manifest,
                    envelope.replace("\"id\":\"p\",\"status\":\"complete\"", "\"id\":\"p\",\"status\":\"open\""));
            case "missing-participant" -> Files.writeString(manifest, envelope.replace(
                    "[{\"id\":\"p\",\"status\":\"complete\",\"files\":[\"Test.jsonl\"]}]", "[]"));
            case "missing-class" -> Files.delete(file);
            case "foreign-header" -> Files.writeString(file, evidence.replaceFirst("run-1", "foreign"));
            case "foreign-audit" -> Files.writeString(file,
                    evidence.replace("\"audit\",\"run-id\":\"run-1\"", "\"audit\",\"run-id\":\"foreign\""));
            case "open-audit" -> Files.writeString(file,
                    evidence.replace("\"status\":\"complete\"", "\"status\":\"open\""));
            case "extra-file" -> Files.writeString(run.resolve("Extra.jsonl"), "");
            default -> throw new AssertionError(damage);
        }
        return assertRunFailure(root, "TL0084");
    }

    @Test
    void ac_rep_32_maven_inventory_must_match() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path manifest = directory.resolve("runs/run-1/manifest.json");
        String original = Files.readString(manifest);
        String maven = original.replace("launcher-session", "maven-executions")
                .replace("\"expected-classes\":null", "\"expected-classes\":[\"Test\"]");
        Files.writeString(manifest, maven);
        var model = ClassPathModel.read(List.of());
        assertEquals("maven-executions", RecordedEvidence.readRun(directory, "run-1", "order", 10,
                model, new CallSiteIndex(model)).recording().coverageScope());
        for (String expected : List.of("[\"Other\",\"Test\"]", "[]", "[\"Other\"]")) {
            Files.writeString(manifest, maven.replace("\"expected-classes\":[\"Test\"]",
                    "\"expected-classes\":" + expected));
            assertEquals("Rerun the recording.", assertRunFailure("TL0084").diagnostics().getFirst().action());
        }
    }

    @Test
    void ac_rep_33_context_audits_reject_class_owned_starts() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path run = directory.resolve("runs/run-1");
        Path manifest = run.resolve("manifest.json");
        String original = Files.readString(manifest);
        String attributed = Files.readAllLines(run.resolve("Test.jsonl")).getLast();
        String late = attributed.replace("\"attributed\":3", "\"attributed\":0")
                .replace("\"late\":0", "\"late\":3");
        for (String audit : List.of(attributed, late)) {
            for (int gaps : List.of(0, 1)) {
                String context = "{\"id\":\"ctx\",\"policy\":\"causal\",\"capabilities\":" + capabilities()
                        + ",\"audit\":" + audit.replace("\"linkage-gaps\":0", "\"linkage-gaps\":" + gaps) + "}";
                Files.writeString(manifest, original.replace("\"contexts\":[]", "\"contexts\":[" + context + "]"));
                assertRunFailure("TL0083");
            }
        }
    }

    @Test
    void ac_rep_33_duplicate_participant_ids_are_malformed() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path manifest = directory.resolve("runs/run-1/manifest.json");
        String original = Files.readString(manifest);
        for (String participant : List.of(
                "{\"id\":\"p\",\"status\":\"complete\",\"files\":[]}",
                "{\"id\":\"p\",\"status\":\"open\",\"files\":[]}",
                "{\"id\":\"p\",\"status\":\"complete\",\"files\":[\"Extra.jsonl\"]}")) {
            Files.writeString(manifest, original.replace("}],\"contexts\":[]}",
                    "}," + participant + "],\"contexts\":[]}"));
            assertRunFailure("TL0083");
        }
    }

    @Test
    void ac_rep_33_competing_class_file_claims_are_malformed() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path manifest = directory.resolve("runs/run-1/manifest.json");
        String original = Files.readString(manifest);
        String duplicate = original.replace("}],\"contexts\":[]}",
                "},{\"id\":\"q\",\"status\":\"complete\",\"files\":[\"Test.jsonl\"]}],\"contexts\":[]}");
        for (String envelope : List.of(duplicate,
                duplicate.replace("}],\"contexts\":[]}",
                        "},{\"id\":\"r\",\"status\":\"open\",\"files\":[]}],\"contexts\":[]}"),
                duplicate.replaceFirst("\\[\"Test.jsonl\"\\]", "[\"Extra.jsonl\",\"Test.jsonl\"]"))) {
            Files.writeString(manifest, envelope);
            assertRunFailure("TL0083");
        }
    }

    @Test
    void ac_rep_33_inventory_mismatch_with_incomplete_class_evidence_is_unavailable() throws Exception {
        ac_rep_32_maven_inventory_must_match();
        Path file = directory.resolve("runs/run-1/Test.jsonl");
        String original = Files.readString(file);
        for (String evidence : List.of(original.replaceFirst("run-1", "foreign"),
                original.replace("\"status\":\"complete\"", "\"status\":\"open\""),
                original.replace("\"eligible-starts\":3", "\"eligible-starts\":4")
                        .replace("\"unattributed\":0", "\"unattributed\":1"))) {
            Files.writeString(file, evidence);
            assertRunFailure("TL0084");
        }
    }

    @Test
    void ac_rep_33_inventory_mismatch_does_not_hide_malformed_evidence() throws Exception {
        ac_rep_32_maven_inventory_must_match();
        Path run = directory.resolve("runs/run-1");
        Path file = run.resolve("Test.jsonl");
        String original = Files.readString(file);
        for (String evidence : List.of(original.substring(0, original.length() - 1),
                original.replace("\"roots\":[{\"root\":0,\"count\":3}]",
                        "\"roots\":[{\"root\":0,\"count\":2}]"),
                original.replace("\"eligible-starts\":3", "\"eligible-starts\":4"))) {
            Files.writeString(file, evidence);
            assertRunFailure("TL0083");
        }
        Files.writeString(file, original);
        Path manifest = run.resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("Test.jsonl", "../Test.jsonl"));
        assertRunFailure("TL0083");
    }

    @Test
    void ac_rep_34_disjoint_class_and_context_ownership_remains_verified() throws Exception {
        ac_rep_32_context_capabilities_and_reasons_are_aggregated();
        Path run = directory.resolve("runs/run-1");
        Path manifest = run.resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace("}],\"contexts\":",
                "},{\"id\":\"q\",\"status\":\"complete\",\"files\":[]}],\"contexts\":"));
        Path file = run.resolve("Test.jsonl");
        Files.writeString(file, Files.readString(file).replace("\"eligible-starts\":3", "\"eligible-starts\":4")
                .replace("\"late\":0", "\"late\":1"));
        var model = ClassPathModel.read(List.of());
        var recording = RecordedEvidence.readRun(directory, "run-1", "order", 10, model,
                new CallSiteIndex(model)).recording();
        assertEquals("verified", recording.coverage());
        assertEquals(8L, recording.audit().get("eligible-starts"));
        assertEquals(3L, recording.audit().get("attributed"));
        assertEquals(1L, recording.audit().get("late"));
        assertEquals(4L, recording.audit().get("fixture"));
    }

    @Test
    void ac_rep_33_unregistered_participant_fails() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path manifest = directory.resolve("runs/run-1/manifest.json");
        String original = Files.readString(manifest);
        Files.writeString(manifest, original.replace(
                "[{\"id\":\"p\",\"status\":\"complete\",\"files\":[\"Test.jsonl\"]}]", "[]"));
        assertRunFailure("TL0084");
    }

    @Test
    void ac_rep_33_rejected_class_rows_fail_with_run_qualified_name() throws Exception {
        ac_rep_32_reads_only_explicit_run_files();
        Path file = directory.resolve("runs/run-1/Test.jsonl");
        Files.writeString(file, Files.readString(file).replace("\"roots\":[{\"root\":0,\"count\":3}]",
                "\"roots\":[{\"root\":0,\"count\":2}]"));
        var model = ClassPathModel.read(List.of());
        var failure = assertThrows(io.github.rey5137.topolith.core.TopolithException.class,
                () -> RecordedEvidence.readRun(directory, "run-1", "order", 10, model, new CallSiteIndex(model)));
        assertTrue(failure.getMessage().contains("TL0083"));
        assertTrue(failure.getMessage().contains("calls/runs/run-1/Test.jsonl"), failure.getMessage());
    }

    private io.github.rey5137.topolith.core.TopolithException assertRunFailure(String code) throws Exception {
        return assertRunFailure(directory, code);
    }

    private TopolithException assertRunFailure(Path root, String code) throws Exception {
        var model = ClassPathModel.read(List.of());
        var failure = assertThrows(TopolithException.class,
                () -> RecordedEvidence.readRun(root, "run-1", "order", 10, model, new CallSiteIndex(model)));
        assertEquals(code, failure.code().name(), failure.getMessage());
        return failure;
    }

    @Test
    void ac_rep_23_counts_files_tests_and_filters_boundary() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 3, 0, "[]")
                + row("other", "payment", 20, 1, "[]"));
        Files.writeString(directory.resolve("Empty.jsonl"), "");
        var result = read(10);
        assertEquals(2, result.files());
        assertEquals(1, result.tests());
        assertEquals(1, result.findings().size());
        assertEquals("Test#run", result.findings().getFirst().evidence().get("test"));
    }

    @Test
    void ac_rep_24_threshold_is_strict_and_roots_are_not_summed() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 11, 0, "[]"));
        assertEquals(1, read(10).findings().stream()
                .filter(f -> f.kind() == ExtractionReport.Kind.CHATTY_CALL).count());
        assertEquals(0, read(11).findings().stream()
                .filter(f -> f.kind() == ExtractionReport.Kind.CHATTY_CALL).count());
        assertEquals(1, read(0).findings().stream().filter(f -> f.kind() == ExtractionReport.Kind.CHATTY_CALL).count());
        String independent = row("order", "payment", 20, 0, "[]")
                .replace("\"largest-per-root\":20", "\"largest-per-root\":10")
                .replace("{\"root\":0,\"count\":20}",
                        "{\"root\":0,\"count\":10},{\"root\":1,\"count\":10}");
        Files.writeString(directory.resolve("Test.jsonl"), independent);
        assertEquals(0, read(10).findings().stream()
                .filter(f -> f.kind() == ExtractionReport.Kind.CHATTY_CALL).count());
    }

    @Test
    void ac_rep_24_boundary_callers_share_roots_but_unrelated_rows_do_not() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), row("a", "order", 6, 0, "[]")
                + row("b", "order", 5, 0, "[]") + row("c", "payment", 30, 0, "[]"));
        var chat = read(10).findings().stream().filter(f -> f.kind() == ExtractionReport.Kind.CHATTY_CALL)
                .findFirst().orElseThrow();
        assertEquals("11", chat.evidence().get("count"));
    }

    @Test
    void ac_rep_25_bounce_back_names_chain() throws Exception {
        String nested = "[{\"chain\":[\"order\",\"payment\",\"order\"],\"count\":1}]";
        Files.writeString(directory.resolve("Test.jsonl"), row("payment", "order", 1, 0, nested));
        var finding = read(10).findings().stream().filter(f -> f.kind() == ExtractionReport.Kind.BOUNCE_BACK)
                .findFirst().orElseThrow();
        assertEquals("order -> payment -> order", finding.evidence().get("chain"));
    }

    @Test
    void ac_rep_25_multi_hop_requires_a_crossing_edge() throws Exception {
        String chain = "[{\"chain\":[\"payment\",\"order\",\"user\",\"payment\"],\"count\":1}]";
        Files.writeString(directory.resolve("Test.jsonl"), row("user", "payment", 1, 0, chain));
        var finding = read(10).findings().getFirst();
        assertEquals(ExtractionReport.Kind.BOUNCE_BACK, finding.kind());
        assertEquals("payment -> order -> user -> payment", finding.evidence().get("chain"));
    }

    @Test
    void ac_topo_19_colocated_recorded_calls_do_not_add_remote_volume_chat_or_bounces() throws Exception {
        String chain = "[{\"chain\":[\"payment\",\"order\",\"payment\"],\"count\":1}]";
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 2, 0, chain));
        assertEquals(3, read(1).findings().size());
        var model = ClassPathModel.read(List.of());
        var colocated = RecordedEvidence.read(directory, "order", 1, model, new CallSiteIndex(model),
                java.util.Set.of("payment"));
        assertEquals(1, colocated.tests());
        assertTrue(colocated.unreadable().isEmpty());
        assertTrue(colocated.findings().isEmpty());
    }

    @Test
    void ac_topo_19_bounce_back_crosses_at_a_colocated_peer() throws Exception {
        String chain = "[{\"chain\":[\"payment\",\"order\",\"user\",\"order\",\"payment\"],\"count\":1}]";
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 1, 0, chain));
        var model = ClassPathModel.read(List.of());
        var recorded = RecordedEvidence.read(directory, "payment", 10, model, new CallSiteIndex(model),
                java.util.Set.of("order"));
        assertTrue(recorded.unreadable().isEmpty());
        assertEquals(List.of(ExtractionReport.Kind.BOUNCE_BACK), recorded.findings().stream()
                .map(ExtractionReport.Finding::kind).toList());
        assertEquals("payment -> order -> user -> order -> payment", recorded.findings().getFirst()
                .evidence().get("chain"));
    }

    @Test
    void ac_rep_26_unmatched_volume_names_group_and_transaction_count() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 2, 0, "[]"));
        var finding = read(10).findings().getFirst();
        assertEquals("1", finding.evidence().get("in-transaction"));
        assertEquals("not visible to bytecode", finding.evidence().get("call-site"));
        assertTrue(finding.members().isEmpty());
    }

    @Test
    void ac_rep_26_static_origins_are_grouped_and_ranked_by_test_volume() throws Exception {
        Path host = directory.resolve("host");
        for (Path source : List.of(Path.of("src/test/resources/cost-fixture"),
                Path.of("target/test-classes"))) {
            try (var paths = Files.walk(source)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    if (source.endsWith("test-classes")
                            && !source.relativize(file).startsWith("fixture/reportcosts/order")
                            && !source.relativize(file).startsWith("fixture/reportcosts/payment")) {
                        continue;
                    }
                    Path destination = host.resolve(source.relativize(file));
                    Files.createDirectories(destination.getParent());
                    Files.copy(file, destination);
                }
            }
        }
        Path calls = directory.resolve("calls");
        Files.createDirectories(calls);
        String first = row("order", "payment", 2, 0, "[]")
                .replace("sample.Api", "fixture.reportcosts.payment.api.PaymentContract")
                .replace("\"method\":\"call\"", "\"method\":\"accept\"");
        String second = row("order", "payment", 5, 1, "[]");
        Files.writeString(calls.resolve("Test.jsonl"), first + second);
        var report = ExtractionReport.analyze(List.of(host, Path.of("src/test/resources/cost-config")), "order",
                ExtractionReport.Options.defaults().withRecordedCalls(calls));
        var volume = report.findings().stream().filter(f -> f.kind() == ExtractionReport.Kind.MEASURED_CALL_VOLUME)
                .toList();
        assertEquals("5", volume.getFirst().evidence().get("count"));
        var matched = volume.getLast();
        assertTrue(matched.members().stream().anyMatch(member -> member.contains("#plain(")), matched.toString());
        assertTrue(matched.members().stream().anyMatch(member -> member.contains("#overloaded(")), matched.toString());
        assertEquals(matched.members().stream().sorted().toList(), matched.members());
        assertTrue(matched.members().stream().anyMatch(member -> member.contains("#reference(")), matched.toString());
        assertTrue(matched.members().stream().anyMatch(member -> member.contains("#txLambda(")), matched.toString());
        assertTrue(matched.members().size() > 1);
        assertTrue(matched.members().stream().noneMatch(member -> member.contains("count=")));
        Path jar = directory.resolve("host.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar)); var paths = Files.walk(host)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new java.util.jar.JarEntry(host.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        var jarReport = ExtractionReport.analyze(List.of(jar), "order",
                ExtractionReport.Options.defaults().withRecordedCalls(calls));
        assertEquals(ReportWriters.json(report), ReportWriters.json(jarReport));
        assertEquals(ReportWriters.markdown(report), ReportWriters.markdown(jarReport));
    }

    @Test
    void ac_rep_26_volume_ranks_each_test_and_breaks_ties_by_group() throws Exception {
        String a = row("alpha", "order", 2, 0, "[]");
        String b = row("beta", "order", 2, 1, "[]");
        Files.writeString(directory.resolve("Test.jsonl"), b + a);
        Files.writeString(directory.resolve("Other.jsonl"), (a.replace("count\":2", "count\":3")
                .replace("largest-per-root\":2", "largest-per-root\":3") + b)
                .replace("Test#run", "Other#run"));
        var data = read(10);
        var report = new ExtractionReport("order", new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0,
                data.unreadable(), data.files(), data.tests()), data.findings());
        var groups = report.findings().stream().filter(f -> f.kind() == ExtractionReport.Kind.MEASURED_CALL_VOLUME)
                .map(f -> f.evidence().get("test") + ":" + f.evidence().get("caller")).toList();
        assertEquals(List.of("Other#run:alpha", "Other#run:beta", "Test#run:alpha", "Test#run:beta"), groups);
    }

    @Test
    void ac_rep_28_empty_recordings_leave_scope_unmeasured() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), "");
        assertTrue(read(10).findings().isEmpty());
        assertEquals(0, read(10).tests());
        assertEquals(1, read(10).files());
        var data = read(10);
        var report = new ExtractionReport("order", new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0,
                data.unreadable(), data.files(), data.tests()), data.findings());
        assertTrue(ReportWriters.markdown(report).contains("internal"));
        assertTrue(ReportWriters.json(report).contains("internal"));
        var model = ClassPathModel.read(List.of());
        assertEquals(0, RecordedEvidence.read(directory.resolve("missing"), "order", 10,
                model, new CallSiteIndex(model)).files());
    }

    @Test
    void ac_rep_27_a_copied_file_fails_on_test_class_filename_mismatch() throws Exception {
        String value = row("order", "payment", 2, 0, "[]");
        Files.writeString(directory.resolve("Test.jsonl"), value);
        Files.writeString(directory.resolve("Copy.jsonl"), value);
        assertEquals(List.of("calls/Copy.jsonl"), read(10).unreadable());
        var parse = RecordedEvidence.class.getDeclaredMethod("parse", String.class, String.class);
        parse.setAccessible(true);
        var error = assertThrows(java.lang.reflect.InvocationTargetException.class,
                () -> parse.invoke(null, value.stripTrailing(), "Copy.jsonl"));
        assertEquals("test class must match filename", error.getCause().getMessage());
    }

    @Test
    void ac_rep_27_a_hash_in_the_method_name_is_read_and_an_empty_method_is_rejected() throws Exception {
        String row = row("order", "payment", 2, 0, "[]");
        Files.writeString(directory.resolve("Foo.jsonl"), row.replace("Test#run", "Foo#with # hash"));
        var result = read(1);
        assertEquals(List.of(), result.unreadable());
        assertEquals(1, result.tests());
        Files.writeString(directory.resolve("Foo.jsonl"), row.replace("Test#run", "Foo#"));
        assertEquals(List.of("calls/Foo.jsonl"), read(1).unreadable());
    }

    @Test
    void ac_rep_27_invalid_and_truncated_files_are_named() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), "{\n");
        Files.writeString(directory.resolve("Other.jsonl"), "{");
        assertEquals(List.of("calls/Other.jsonl", "calls/Test.jsonl"), read(10).unreadable());
    }

    @Test
    void ac_rep_27_rejects_bad_schema_and_accepts_unknown_keys() throws Exception {
        String valid = row("order", "payment", 2, 0, "[]");
        List<String> invalid = List.of("\n", "[]\n", valid.replace("\"count\":2", "\"count\":0"),
                valid.replace("\"in-transaction\":1", "\"in-transaction\":3"),
                valid.replace("\"root\":0", "\"root\":-1"), valid.replace("Test#run", "Wrong#run"),
                valid + valid, valid.replace("\"nested\":[]", "\"nested\":[{\"chain\":[\"x\"],\"count\":1}]"),
                valid.replace("\"method\":\"call\"", "\"method\":3"), "{} {}\n",
                valid.stripTrailing(), valid.replace("\"method\":\"call\",", ""),
                valid.replace("\"roots\":[{\"root\":0,\"count\":2}],", ""),
                valid.replace("\"roots\":[{\"root\":0,\"count\":2}]", "\"roots\":true"),
                valid.replace(",\"nested\":[]", ""), valid.replace("\"nested\":[]", "\"nested\":{}"),
                valid.replace("\"largest-per-root\":2", "\"largest-per-root\":1"),
                valid.replace("\"root\":0,\"count\":2", "\"root\":0,\"count\":1"),
                valid.replace("{\"root\":0,\"count\":2}",
                        "{\"root\":0,\"count\":1},{\"root\":0,\"count\":1}"),
                valid.replace("\"nested\":[]", "\"nested\":[{\"chain\":[\"bad\",\"order\",\"payment\"],\"count\":1}]"),
                valid.replace("\"nested\":[]",
                        "\"nested\":[{\"chain\":[\"payment\",\"bad\",\"payment\"],\"count\":1}]"),
                valid.replace("\"nested\":[]",
                        "\"nested\":[{\"chain\":[\"payment\",\"order\",\"payment\"],\"count\":3}]"),
                valid.replace("\"nested\":[]", "\"nested\":[{\"chain\":[\"payment\",\"order\",\"bad\"],\"count\":1}]"),
                valid.replace("\"nested\":[]",
                        "\"nested\":[{\"chain\":[\"payment\",\"order\",\"payment\"],\"count\":1},"
                        + "{\"chain\":[\"payment\",\"order\",\"payment\"],\"count\":1}]"),
                valid.replace("\"test\":", "\"test\":\"Test#run\",\"test\":"));
        Path file = directory.resolve("Test.jsonl");
        for (String value : invalid) {
            Files.writeString(file, value);
            assertEquals(List.of("calls/Test.jsonl"), read(10).unreadable(), value);
        }
        Files.write(file, new byte[] {(byte) 0xc3, (byte) 0x28, '\n'});
        assertEquals(List.of("calls/Test.jsonl"), read(10).unreadable());
        Files.delete(file);
        Files.createDirectory(file);
        assertEquals(List.of("calls/Test.jsonl"), read(10).unreadable());
        Files.delete(file);
        Files.writeString(file, valid.replace("\"test\":", "\"unknown\":true,\"test\":"));
        assertTrue(read(10).unreadable().isEmpty());
    }

    @Test
    void ac_rep_29_recorded_evidence_round_trips_through_both_writers() throws Exception {
        Files.writeString(directory.resolve("Test.jsonl"), row("order", "payment", 11, 0, "[]")
                + row("payment", "order", 1, 1, "[{\"chain\":[\"order\",\"payment\",\"order\"],\"count\":1}]"));
        var data = read(10);
        var report = new ExtractionReport("order", new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0,
                data.unreadable(), data.files(), data.tests()), data.findings());
        var json = ExtractionReportWritersTest.parseJson(ReportWriters.json(report));
        json.remove("recording");
        assertEquals(json, ExtractionReportWritersTest.parseMarkdown(ReportWriters.markdown(report)));
    }
}
