package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FinalizeRecordingMojoTest {
    @TempDir Path temp;

    private RecordingMojoFixture fixture(String name) throws Exception {
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp.resolve(name));
        fixture.prepare();
        return fixture;
    }

    private void failed(RecordingMojoFixture fixture, String code) throws Exception {
        assertTrue(assertThrows(MojoFailureException.class, fixture.finish::execute)
                .getMessage().startsWith(code + ":"));
        assertEquals("failed", fixture.manifest().get("status"));
        byte[] established = Files.readAllBytes(fixture.run.directory.resolve("manifest.json"));
        assertTrue(assertThrows(MojoFailureException.class, fixture.finish::execute)
                .getMessage().startsWith(code + ":"));
        assertArrayEquals(established, Files.readAllBytes(fixture.run.directory.resolve("manifest.json")));
    }

    @Test
    void ac_test_51_surefire_failsafe_custom_directories_inventory_and_duplicate_finalize() throws Exception {
        RecordingMojoFixture fixture = fixture("complete");
        fixture.executed("example.UnitTest");
        Path reports = fixture.temp.resolve("integration-reports");
        var execution = fixture.execution("failsafe", reports);
        fixture.event(execution, ExecutionEvent.Type.MojoStarted, null);
        fixture.report(reports, "example.IntegrationTest$Nested");
        Files.writeString(reports.resolve("summary.xml"),
                "<failsafe-summary result=\"255\" timeout=\"false\"><failures>1</failures></failsafe-summary>");
        fixture.event(execution, ExecutionEvent.Type.MojoSucceeded, null);
        fixture.participant("fork-one", "complete", "example.UnitTest");
        fixture.participant("fork-two", "complete", "example.IntegrationTest$Nested");
        fixture.finish.execute();
        assertEquals("complete", fixture.manifest().get("status"));
        assertEquals(List.of("example.IntegrationTest$Nested", "example.UnitTest"),
                fixture.manifest().get("expected-classes"));
        byte[] established = Files.readAllBytes(fixture.run.directory.resolve("manifest.json"));
        Files.delete(fixture.run.directory.resolve("example.UnitTest.jsonl"));
        fixture.finish.execute();
        assertArrayEquals(established, Files.readAllBytes(fixture.run.directory.resolve("manifest.json")));
    }

    @Test
    void ac_test_51_never_registered_fork_missing_and_extra_files_fail_independent_inventory() throws Exception {
        RecordingMojoFixture missing = fixture("missing");
        missing.executed("example.FirstTest", "example.SecondTest");
        missing.participant("first-fork", "complete", "example.FirstTest");
        failed(missing, "TL0084");
        assertEquals(List.of("example.FirstTest", "example.SecondTest"), missing.manifest().get("expected-classes"));
        RecordingMojoFixture deleted = fixture("deleted");
        deleted.executed("example.FirstTest");
        deleted.participant("fork", "complete", "example.FirstTest");
        Files.delete(deleted.run.directory.resolve("example.FirstTest.jsonl"));
        failed(deleted, "TL0084");
        RecordingMojoFixture extra = fixture("extra");
        extra.executed("example.FirstTest");
        extra.participant("fork", "complete", "example.FirstTest", "example.UnselectedTest");
        failed(extra, "TL0084");
        RecordingMojoFixture unlisted = fixture("unlisted");
        unlisted.executed("example.FirstTest");
        unlisted.participant("fork", "complete", "example.FirstTest");
        Files.writeString(unlisted.run.directory.resolve("example.ExtraTest.jsonl"), "extra");
        failed(unlisted, "TL0084");
    }

    @Test
    void ac_test_49_early_missing_unfinished_and_failed_participants_never_seal() throws Exception {
        for (String state : List.of("open", "failed", "none")) {
            RecordingMojoFixture fixture = fixture(state);
            fixture.executed("example.Test");
            if (!state.equals("none")) fixture.participant("fork", state, "example.Test");
            failed(fixture, "TL0084");
        }
        RecordingMojoFixture early = fixture("early");
        var execution = early.execution("surefire", early.temp.resolve("reports"));
        early.event(execution, ExecutionEvent.Type.MojoStarted, null);
        early.participant("fork", "complete", "example.Test");
        failed(early, "TL0084");
        RecordingMojoFixture absent = fixture("absent");
        failed(absent, "TL0084");
        RecordingMojoFixture noPrepare = new RecordingMojoFixture(temp.resolve("no-prepare"));
        assertTrue(assertThrows(MojoFailureException.class, noPrepare.finish::execute)
                .getMessage().startsWith("TL0084:"));
        assertFalse(Files.exists(noPrepare.temp.resolve("custom-build")));
    }

    @Test
    void ac_test_51_stale_reports_do_not_supply_inventory_but_new_reports_ignore_stale_classes() throws Exception {
        RecordingMojoFixture stale = fixture("stale");
        Path reports = stale.temp.resolve("reports");
        stale.report(reports, "example.OldTest");
        var execution = stale.execution("surefire", reports);
        stale.event(execution, ExecutionEvent.Type.MojoStarted, null);
        stale.event(execution, ExecutionEvent.Type.MojoSucceeded, null);
        stale.participant("fork", "complete", "example.OldTest");
        failed(stale, "TL0084");
        RecordingMojoFixture current = fixture("current");
        reports = current.temp.resolve("reports");
        current.report(reports, "example.OldTest");
        current.report(reports, "example.CurrentTest");
        Files.setLastModifiedTime(reports.resolve("TEST-example.CurrentTest.xml"), FileTime.fromMillis(1));
        execution = current.execution("surefire", reports);
        current.event(execution, ExecutionEvent.Type.MojoStarted, null);
        current.report(reports, "example.CurrentTest");
        current.event(execution, ExecutionEvent.Type.MojoSucceeded, null);
        current.participant("fork", "complete", "example.CurrentTest");
        current.finish.execute();
        assertEquals(List.of("example.CurrentTest"), current.manifest().get("expected-classes"));
    }

    @Test
    void ac_test_51_ignored_fork_crashes_timeouts_and_failed_goals_fail_coverage() throws Exception {
        for (String diagnostic : List.of("fork.dump", "fork.dumpstream", "mojo-failed", "summary-failure", "timeout")) {
            RecordingMojoFixture fixture = fixture(diagnostic);
            Path reports = fixture.temp.resolve("reports");
            boolean failsafe = diagnostic.startsWith("summary") || diagnostic.equals("timeout");
            var execution = fixture.execution(failsafe ? "failsafe" : "surefire", reports);
            fixture.event(execution, ExecutionEvent.Type.MojoStarted, null);
            fixture.report(reports, "example.Test");
            if (diagnostic.endsWith("dump") || diagnostic.endsWith("dumpstream")) {
                Files.writeString(reports.resolve(diagnostic), "fork terminated");
            }
            if (failsafe) Files.writeString(reports.resolve("summary.xml"), diagnostic.equals("timeout")
                    ? "<failsafe-summary timeout=\"true\"/>"
                    : "<failsafe-summary><failureMessage>fork terminated</failureMessage></failsafe-summary>");
            fixture.event(execution, diagnostic.equals("mojo-failed") ? ExecutionEvent.Type.MojoFailed
                    : ExecutionEvent.Type.MojoSucceeded, diagnostic.equals("mojo-failed")
                    ? new IllegalStateException("fork terminated") : null);
            fixture.participant("fork", "complete", "example.Test");
            failed(fixture, "TL0084");
        }
    }

    @Test
    void ac_test_51_unavailable_unreadable_results_and_missing_wiring_fail() throws Exception {
        for (String mode : List.of("missing-directory", "unreadable", "xml", "doctype", "missing-summary", "wiring")) {
            RecordingMojoFixture fixture = fixture(mode);
            Path reports = fixture.temp.resolve("reports");
            var execution = fixture.execution(mode.equals("missing-summary") ? "failsafe" : "surefire", reports);
            if (mode.equals("wiring")) {
                var config = execution.getConfiguration();
                config.removeChild(config.getChild("systemPropertyVariables"));
            }
            fixture.event(execution, ExecutionEvent.Type.MojoStarted, null);
            if (!mode.equals("missing-directory")) fixture.report(reports, "example.Test");
            if (mode.equals("unreadable")) {
                Files.delete(reports.resolve("TEST-example.Test.xml"));
                Files.createDirectory(reports.resolve("TEST-example.Test.xml"));
            }
            if (mode.equals("xml") || mode.equals("doctype")) {
                Files.writeString(reports.resolve("TEST-example.Test.xml"), mode.equals("xml") ? "<broken"
                        : "<!DOCTYPE testsuite SYSTEM \"http://localhost/forbidden\"><testsuite/>");
            }
            fixture.event(execution, ExecutionEvent.Type.MojoSucceeded, null);
            fixture.participant("fork", "complete", "example.Test");
            failed(fixture, "TL0084");
        }
    }

    @Test
    void ac_test_49_failed_audits_context_totals_foreign_files_and_interrupted_writes_fail() throws Exception {
        for (String mode : List.of("class-open", "foreign", "context", "counts", "outstanding", "abandoned")) {
            RecordingMojoFixture fixture = fixture(mode);
            fixture.executed("example.Test");
            fixture.participant("fork", "complete", "example.Test");
            Path file = fixture.run.directory.resolve("example.Test.jsonl");
            if (mode.equals("class-open") || mode.equals("foreign")) {
                Files.writeString(file, Files.readString(file).replace(mode.equals("foreign") ? fixture.run.id
                        : "\"status\":\"complete\"", mode.equals("foreign") ? "other" : "\"status\":\"open\""));
            }
            if (List.of("context", "counts", "outstanding").contains(mode)) {
                Map<String, Object> manifest = fixture.manifest();
                Map<String, Object> context = RecordingBuild.object(((List<?>) manifest.get("contexts")).getFirst());
                Map<String, Object> audit = RecordingBuild.object(context.get("audit"));
                if (mode.equals("context")) {
                    audit.put("eligible-starts", 1L);
                    audit.put("attributed", 1L);
                } else audit.put(mode.equals("counts") ? "eligible-starts" : "outstanding", 1L);
                fixture.manifest(manifest);
            }
            if (mode.equals("abandoned")) {
                Files.writeString(fixture.run.directory.resolve("interrupted.jsonl.tmp"), "old");
            }
            failed(fixture, mode.equals("counts") ? "TL0083" : "TL0084");
            if (mode.equals("abandoned")) {
                assertFalse(Files.exists(fixture.run.directory.resolve("interrupted.jsonl.tmp")));
            }
        }
    }

    @Test
    void ac_test_49_malformed_manifest_claim_and_failed_run_remain_failed() throws Exception {
        for (String mode : List.of("manifest", "claim", "version", "failed", "duplicate")) {
            RecordingMojoFixture fixture = fixture(mode);
            fixture.executed("example.Test");
            fixture.participant("fork", "complete", "example.Test");
            if (mode.equals("manifest") || mode.equals("claim")) {
                Files.writeString(fixture.run.directory.resolve(mode + ".json"), "broken");
            } else {
                Map<String, Object> manifest = fixture.manifest();
                if (mode.equals("version")) manifest.put("format-version", 1L);
                if (mode.equals("failed")) manifest.put("status", "failed");
                if (mode.equals("duplicate")) {
                    fixture.participant("another-fork", "complete", "example.Test");
                    manifest = fixture.manifest();
                    manifest.put("files", List.of("example.Test.jsonl"));
                }
                fixture.manifest(manifest);
            }
            failed(fixture, List.of("manifest", "claim", "version").contains(mode) ? "TL0083" : "TL0084");
        }
    }

    @Test
    void ac_test_49_call_totals_reconcile_and_malformed_stays_tl0083() throws Exception {
        RecordingMojoFixture fixture = fixture("call");
        fixture.executed("example.Test");
        fixture.participant("fork", "complete", "example.Test");
        Path path = fixture.run.directory.resolve("example.Test.jsonl");
        List<String> lines = Files.readAllLines(path);
        Map<String, Object> audit = RecordingBuild.object(RecordingFiles.parse(lines.getLast()));
        audit.put("eligible-starts", 1L);
        audit.put("attributed", 1L);
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("type", "call");
        call.put("test", "example.Test#test");
        call.put("caller", "_host");
        call.put("callee", "user");
        call.put("contract", "example.user.UserService");
        call.put("method", "read");
        call.put("count", 1L);
        call.put("largest-per-root", 1L);
        call.put("in-transaction", 0L);
        call.put("roots", List.of(Map.of("root", 0L, "count", 1L)));
        call.put("nested", List.of());
        Files.writeString(path, lines.getFirst() + "\n" + RecordingFiles.encode(call) + "\n"
                + RecordingFiles.encode(audit) + "\n");
        fixture.finish.execute();
        assertEquals("complete", fixture.manifest().get("status"));
        RecordingMojoFixture malformed = fixture("malformed");
        malformed.executed("example.Test");
        malformed.participant("fork", "complete", "example.Test");
        Files.writeString(malformed.run.directory.resolve("example.Test.jsonl"), "{}\n{}\n");
        failed(malformed, "TL0083");
    }
    @Test
    void ac_test_50_normalized_directory_override_matches_fork_wiring() throws Exception {
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp.resolve("normalized"));
        fixture.session.getUserProperties().setProperty(RecordingBuild.DIRECTORY,
                temp.resolve("unused/../shared").toString() + "/");
        fixture.prepare();
        fixture.executed("example.Test");
        fixture.participant("fork", "complete", "example.Test");
        fixture.finish.execute();
        assertEquals("complete", fixture.manifest().get("status"));
    }

    @Test
    void ac_test_51_unfinished_launcher_without_report_or_dump_cannot_seal() throws Exception {
        RecordingMojoFixture fixture = fixture("no-dump");
        fixture.prepare();
        fixture.executed("example.Finished");
        fixture.participant("finished", "complete", "example.Finished");
        fixture.participant("crashed-before-spring", "open");
        failed(fixture, "TL0084");
    }

    @Test
    void ac_test_51_plain_junit_verified_files_need_no_spring_context() throws Exception {
        RecordingMojoFixture fixture = fixture("plain");
        fixture.executed("example.Plain");
        fixture.participant("plain-launcher", "complete", "example.Plain");
        Map<String, Object> manifest = fixture.manifest();
        manifest.put("contexts", List.of());
        fixture.manifest(manifest);
        fixture.finish.execute();
        assertEquals("complete", fixture.manifest().get("status"));
    }

}
