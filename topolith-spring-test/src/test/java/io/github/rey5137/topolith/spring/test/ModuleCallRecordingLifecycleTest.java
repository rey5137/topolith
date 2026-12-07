package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.launcher.core.LauncherFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingLifecycleTest {
    @TempDir Path root;
    private final JsonMapper json = JsonMapper.builder().build();
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
    private final ObservationRegistry registry = ObservationRegistry.create();

    ModuleCallRecordingLifecycleTest() { registry.observationConfig().observationHandler(recorder); }

    @Test
    void ac_test_38_cached_context_releases_recording_graph_after_successful_finalize() throws Exception {
        try (var context = cachedContext(); var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            var evidence = recording.testClass("example.Release");
            var audit = recorder.audit();
            recorder.begin(evidence, "test");
            assertNotNull(recorder.httpToken());
            var parent = observation(null).start();
            try (var scope = parent.openScope()) {
                call();
                recorder.end();
                try (var fixture = recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE)) { call(); }
                assertTrue(evidence.hasRecordingState());
                assertTrue(audit.hasState());
                session.close();
                assertReleased(context, session, recording, evidence);
                assertFalse(audit.hasState());
            } finally { parent.stop(); }
            assertReleased(context, session, recording, evidence);
            byte[] published = Files.readAllBytes(recording.directory.resolve("example.Release.jsonl"));
            session.close();
            assertArrayEquals(published, Files.readAllBytes(recording.directory.resolve("example.Release.jsonl")));
            assertEquals("complete", manifest(recording.directory).path("status").asString());
        }
    }

    @Test
    void ac_test_49_executor_completion_after_finalize_does_not_restore_recording() throws Exception {
        var release = new CountDownLatch(1);
        try (var context = cachedContext(); var executor = Executors.newSingleThreadExecutor();
                var session = RecordingSession.open()) {
            var recording = recorder.recording(environment()
                    .withProperty("topolith.test.record-calls.verification-timeout-ms", "1"));
            var evidence = recording.testClass("example.ExecutorRelease");
            recorder.begin(evidence, "test");
            call();
            var started = new CountDownLatch(1);
            var pending = CompletableFuture.supplyAsync(() -> {
                started.countDown();
                try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                call();
                return "completed";
            }, TopolithRecordingExecutors.executor(context, executor));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertEquals(1, evidence.audit.snapshot().outstanding());
            recorder.end();
            unavailable(session::close);
            assertReleased(context, session, recording, evidence);
            byte[] published = Files.readAllBytes(recording.directory.resolve("example.ExecutorRelease.jsonl"));
            release.countDown();
            assertEquals("completed", pending.get(3, TimeUnit.SECONDS));
            executor.submit(() -> assertFalse(recorder.hasRecordingState())).get(3, TimeUnit.SECONDS);
            assertReleased(context, session, recording, evidence);
            assertArrayEquals(published,
                    Files.readAllBytes(recording.directory.resolve("example.ExecutorRelease.jsonl")));
        } finally { release.countDown(); }
    }

    @Test
    void ac_test_38_reactive_signal_after_finalize_does_not_restore_recording() throws Exception {
        try (var context = cachedContext(); var filter = new RecordingReactiveFilter(recorder, id -> false);
                var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            var evidence = recording.testClass("example.ReactiveRelease");
            recorder.begin(evidence, "test");
            call();
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/alpha/read")
                    .header(TestRecordingHeader.NAME, recorder.httpToken()));
            var source = Sinks.<String>one();
            var signals = new AtomicInteger();
            var pending = filter.filter(exchange, request -> source.asMono().doOnNext(value -> {
                call();
                signals.incrementAndGet();
            }).then()).toFuture();
            assertFalse(pending.isDone());
            recorder.end();
            session.close();
            assertReleased(context, session, recording, evidence);
            byte[] published = Files.readAllBytes(recording.directory.resolve("example.ReactiveRelease.jsonl"));
            source.emitValue("late", Sinks.EmitFailureHandler.FAIL_FAST);
            pending.get(3, TimeUnit.SECONDS);
            assertEquals(1, signals.get());
            assertReleased(context, session, recording, evidence);
            assertArrayEquals(published,
                    Files.readAllBytes(recording.directory.resolve("example.ReactiveRelease.jsonl")));
        }
    }

    @Test
    void ac_test_38_causal_cached_context_records_into_a_fresh_second_session() throws Exception {
        try (var context = cachedContext()) {
            var first = RecordingSession.open();
            var original = recorder.recording(environment());
            var completed = original.testClass("example.Causal");
            recorder.begin(completed, "first");
            call();
            recorder.end();
            first.close();
            assertReleased(context, first, original, completed);
            byte[] published = Files.readAllBytes(original.directory.resolve("example.Causal.jsonl"));
            try (var second = RecordingSession.open()) {
                var recording = recorder.recording(environment());
                var evidence = recording.testClass("example.Causal");
                assertNotEquals(original.directory, recording.directory);
                assertNotSame(completed, evidence);
                recorder.begin(evidence, "second");
                call();
                call();
                recorder.end();
                assertEquals(2, evidence.count());
                second.close();
                assertReleased(context, second, recording, evidence);
                assertEquals(2, lines(recording.directory, "example.Causal").get(1).path("count").asInt());
            }
            assertArrayEquals(published, Files.readAllBytes(original.directory.resolve("example.Causal.jsonl")));
            assertFalse(completed.hasRecordingState());
        }
    }

    @Test
    void ac_test_38_scope_open_across_session_release_does_not_drop_calls_in_next_session() throws Exception {
        scopeAcrossSessionRelease(false);
    }

    @Test
    void ac_test_38_call_before_released_scope_closes_is_counted_in_next_session() throws Exception {
        scopeAcrossSessionRelease(true);
    }

    @Test
    void ac_test_38_released_scope_restores_previous_fixture_state_in_next_session() throws Exception {
        try (var context = cachedContext(); var executor = Executors.newSingleThreadExecutor();
                var first = RecordingSession.open()) {
            var original = recorder.recording(environment());
            recorder.begin(original.testClass("example.A"), "first");
            var parent = observation(null).start();
            var fixture = executor.submit(() -> recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE))
                    .get(3, TimeUnit.SECONDS);
            var scope = executor.submit(parent::openScope).get(3, TimeUnit.SECONDS);
            recorder.end();
            first.close();
            try (var second = RecordingSession.open()) {
                recorder.recording(environment()).testClass("example.B");
                executor.submit(scope::close).get(3, TimeUnit.SECONDS);
                executor.submit(this::call).get(3, TimeUnit.SECONDS);
                assertEquals(1, recorder.contextAudit().eligibleStarts());
                assertEquals(1, recorder.contextAudit().fixture());
                assertEquals(0, recorder.contextAudit().linkageGaps());
            } finally {
                executor.submit(fixture::close).get(3, TimeUnit.SECONDS);
                parent.stop();
            }
        }
    }

    private void scopeAcrossSessionRelease(boolean callBeforeClose) throws Exception {
        try (var context = cachedContext(); var executor = Executors.newSingleThreadExecutor();
                var first = RecordingSession.open()) {
            var original = recorder.recording(environment());
            var completed = original.testClass("example.A");
            recorder.begin(completed, "first");
            var parent = observation(null).start();
            var scope = executor.submit(parent::openScope).get(3, TimeUnit.SECONDS);
            recorder.end();
            first.close();
            executor.submit(this::call).get(3, TimeUnit.SECONDS);
            assertEquals(0, recorder.contextAudit().eligibleStarts());
            try (var second = RecordingSession.open()) {
                var recording = recorder.recording(environment());
                var evidence = recording.testClass("example.B");
                if (callBeforeClose) {
                    executor.submit(this::call).get(3, TimeUnit.SECONDS);
                    assertEquals(1, recorder.contextAudit().eligibleStarts());
                    assertEquals(1, recorder.contextAudit().unattributed());
                    assertEquals(1, recorder.contextAudit().linkageGaps());
                }
                executor.submit(scope::close).get(3, TimeUnit.SECONDS);
                if (!callBeforeClose) {
                    // An unowned call proves the closed scope left no released ancestor on this thread.
                    executor.submit(this::call).get(3, TimeUnit.SECONDS);
                    assertEquals(1, recorder.contextAudit().eligibleStarts());
                    assertEquals(1, recorder.contextAudit().unattributed());
                    assertEquals(0, recorder.contextAudit().linkageGaps());
                }
                executor.submit(() -> {
                    recorder.begin(evidence, "second");
                    call();
                    recorder.end();
                }).get(3, TimeUnit.SECONDS);
                assertEquals(1, evidence.count());
                assertEquals(1, evidence.audit.snapshot().eligibleStarts());
                assertEquals(1, evidence.audit.snapshot().attributed());
                // The deliberately unowned call must fail verification rather than disappear from the audit.
                unavailable(second::close);
            } finally { parent.stop(); }
        }
    }

    @Test
    void ac_test_38_detached_cached_context_calls_and_submissions_do_not_resurrect_recording() throws Exception {
        try (var context = cachedContext(); var executor = Executors.newSingleThreadExecutor();
                var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            var evidence = recording.testClass("example.Detached");
            recorder.begin(evidence, "test");
            call();
            recorder.end();
            session.close();
            assertReleased(context, session, recording, evidence);
            byte[] published = Files.readAllBytes(recording.directory.resolve("example.Detached.jsonl"));
            assertDoesNotThrow(this::call);
            var pending = CompletableFuture.supplyAsync(() -> {
                call();
                return "completed";
            }, TopolithRecordingExecutors.executor(context, executor));
            assertEquals("completed", pending.get(3, TimeUnit.SECONDS));
            executor.submit(() -> assertFalse(recorder.hasRecordingState())).get(3, TimeUnit.SECONDS);
            assertReleased(context, session, recording, evidence);
            assertArrayEquals(published, Files.readAllBytes(recording.directory.resolve("example.Detached.jsonl")));
        }
    }

    @Test
    void ac_test_40_transport_tokens_expire_when_session_closes() {
        String token;
        io.micrometer.context.ContextSnapshot.Scope pending;
        try (var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            recording.testClass("example.Transport");
            try (var fixture = recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE)) {
                token = recorder.httpToken();
            }
            pending = recorder.restoreHttpToken(token);
            call();
            assertEquals(1, recorder.contextAudit().fixture());
        }
        // A request may still own a restored scope; all post-finalization activity is ignored.
        try (pending; var ignored = recorder.restoreHttpToken(token)) { call(); }
        assertEquals(0, recorder.contextAudit().eligibleStarts());
        assertFalse(recorder.hasRecordingState());
    }

    @Test
    void ac_test_49_zero_calls_publish_ordered_v2_header_and_audit_with_provenance() throws Exception {
        Path directory;
        try (var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            directory = recording.directory;
            var run = recording.testClass("example.Empty");
            assertEquals("open", lines(directory, "example.Empty").getLast().path("status").asString());
            assertSame(run, recording.testClass("example.Empty"));
            recording.verify(run);
        }
        String text = Files.readString(directory.resolve("example.Empty.jsonl"));
        assertTrue(text.startsWith("{\"type\":\"header\",\"format-version\":2,\"run-id\":"));
        assertTrue(text.endsWith("\n"));
        var lines = lines(directory, "example.Empty");
        assertEquals(2, lines.size());
        assertEquals("example.Empty", lines.getFirst().path("test-class").asString());
        JsonNode audit = lines.getLast();
        assertEquals("audit", audit.path("type").asString());
        assertEquals("complete", audit.path("status").asString());
        assertEquals("causal", audit.path("policy").asString());
        assertEquals(12, audit.path("capabilities").size());
        audit.path("capabilities").forEach(capability -> assertFalse(capability.asBoolean()));
        assertEquals(0, audit.path("eligible-starts").asInt());
        JsonNode manifest = manifest(directory);
        assertEquals("complete", manifest.path("status").asString());
        assertTrue(manifest.path("expected-classes").isNull());
        assertEquals("example.Empty.jsonl", manifest.path("files").get(0).asString());
        assertEquals(1, manifest.path("participants").size());
        assertEquals(1, manifest.path("contexts").size());
        assertEquals(0, manifest.path("contexts").get(0).path("audit").path("eligible-starts").asInt());
        assertEquals(manifest.path("run-id"), json.readTree(Files.readString(directory.resolve("claim.json")))
                .path("run-id"));
    }

    @Test
    void ac_test_45_late_a_during_b_is_republished_at_session_close_and_not_a_failure() throws Exception {
        Path directory;
        try (var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            directory = recording.directory;
            var a = recording.testClass("example.A");
            String token = recorder.begin(a, "test");
            call();
            recorder.end();
            recording.verify(a);
            var b = recording.testClass("example.B");
            recorder.begin(b, "test");
            try (var ignored = recorder.restoreToken(token)) { call(); }
            call();
            recorder.end();
            recording.verify(b);
        }
        JsonNode audit = lines(directory, "example.A").getLast();
        assertEquals(1, audit.path("attributed").asInt());
        assertEquals(1, audit.path("late").asInt());
        assertEquals("example.A#test", audit.path("reasons").get(0).path("test").asString());
        assertEquals("finished-invocation", audit.path("reasons").get(0).path("code").asString());
        assertEquals(1, lines(directory, "example.A").get(1).path("count").asInt());
        assertEquals(1, lines(directory, "example.B").get(1).path("count").asInt());
        assertEquals("complete", manifest(directory).path("status").asString());
    }

    @Test
    void ac_test_45_context_gaps_persist_exact_disjoint_totals_before_tl0084() throws Exception {
        RecordingSession session = RecordingSession.open();
        var recording = recorder.recording(environment());
        var a = recording.testClass("example.A");
        recorder.begin(a, "test");
        call();
        recorder.end();
        try (var ignored = recorder.restoreToken("unknown")) { call(); call(); }
        call();
        try (var ignored = recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE)) { call(); }
        try (var ignored = recorder.identify(ModuleCallRecorder.Activity.AUTONOMOUS_SCHEDULED)) { call(); }
        recording.verify(a);
        assertEquals("complete", lines(recording.directory, "example.A").getLast().path("status").asString());
        unavailable(session::close);
        JsonNode manifest = manifest(recording.directory);
        JsonNode audit = manifest.path("contexts").get(0).path("audit");
        assertEquals("failed", manifest.path("status").asString());
        assertEquals(5, audit.path("eligible-starts").asInt());
        assertEquals(4, audit.path("unattributed").asInt());
        assertEquals(1, audit.path("fixture").asInt());
        assertEquals(1, audit.path("autonomous").asInt());
        assertEquals(0, audit.path("attributed").asInt());
        JsonNode invalid = null;
        for (JsonNode reason : audit.path("reasons")) {
            assertFalse(reason.has("test"));
            assertEquals("_host", reason.path("tuple").path("caller").asString());
            if (reason.path("code").asString().equals("invalid-token")) { invalid = reason; }
        }
        assertNotNull(invalid);
        assertEquals(2, invalid.path("count").asInt());
        assertEquals(1, lines(recording.directory, "example.A").getLast().path("attributed").asInt());
    }

    @Test
    void ac_test_49_default_and_positive_deadline_wait_for_tracked_work() throws Exception {
        assertEquals(5000, RecordingSession.timeout(new MockEnvironment()));
        try (var session = RecordingSession.open(); var worker = Executors.newSingleThreadExecutor()) {
            var recording = recorder.recording(environment().withProperty(
                    "topolith.test.record-calls.verification-timeout-ms", "1000"));
            var a = recording.testClass("example.A");
            recorder.begin(a, "test");
            var work = recorder.track();
            recorder.end();
            var completed = worker.submit(() -> { work.close(); work.close(); });
            recording.verify(a);
            completed.get(2, TimeUnit.SECONDS);
            assertEquals(0, lines(recording.directory, "example.A").getLast().path("outstanding").asInt());
        }
    }

    @Test
    void ac_test_45_deadline_persists_gauge_and_failure_without_expiring_work() throws Exception {
        RecordingSession session = RecordingSession.open();
        var recording = recorder.recording(environment().withProperty(
                "topolith.test.record-calls.verification-timeout-ms", "1"));
        var a = recording.testClass("example.A");
        recorder.begin(a, "test");
        var work = recorder.track();
        recorder.end();
        unavailable(() -> recording.verify(a));
        JsonNode audit = lines(recording.directory, "example.A").getLast();
        assertEquals("failed", audit.path("status").asString());
        assertEquals(1, audit.path("outstanding").asInt());
        assertEquals("deadline", audit.path("reasons").get(0).path("code").asString());
        assertEquals(1, a.audit.snapshot().outstanding());
        work.close();
        unavailable(session::close);
        assertEquals("failed", manifest(recording.directory).path("status").asString());
    }

    @Test
    void ac_test_49_concurrent_class_publication_never_mixes_rows_or_leaves_temporaries() throws Exception {
        try (var session = RecordingSession.open(); var workers = Executors.newFixedThreadPool(2)) {
            var recording = recorder.recording(environment());
            var tasks = List.of("example.A", "example.B").stream().map(name -> workers.submit(() -> {
                var run = recording.testClass(name);
                recorder.begin(run, "test");
                for (int i = 0; i < 20; i++) { call(); recording.publishClass(run, "open"); }
                recorder.end();
                recording.verify(run);
            })).toList();
            for (var task : tasks) { task.get(5, TimeUnit.SECONDS); }
            for (String name : List.of("example.A", "example.B")) {
                var rows = lines(recording.directory, name);
                assertEquals(name + "#test", rows.get(1).path("test").asString());
                assertEquals(20, rows.get(1).path("count").asInt());
                assertEquals(20, rows.getLast().path("attributed").asInt());
            }
            try (var paths = Files.list(recording.directory)) {
                assertTrue(paths.noneMatch(path -> path.toString().endsWith(".tmp")));
            }
        }
    }

    @Test
    void ac_test_49_fresh_launcher_runs_preserve_old_evidence_and_reject_reused_or_foreign_ids() throws Exception {
        Path first;
        try (var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            first = recording.directory;
            recording.testClass("example.A");
        }
        String original = Files.readString(first.resolve("example.A.jsonl"));
        try (var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            assertNotEquals(first, recording.directory);
            recording.testClass("example.A");
            assertEquals(original, Files.readString(first.resolve("example.A.jsonl")));
            unavailable(() -> session.attach(environment().withProperty("topolith.test.record-calls.run-id",
                    first.getFileName().toString()), recorder));
            Path foreign = root.resolve("runs/foreign");
            Files.createDirectories(foreign);
            Files.writeString(foreign.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"other\"}\n");
            unavailable(() -> session.attach(environment().withProperty("topolith.test.record-calls.run-id", "foreign"),
                    recorder));
        }
    }

    @Test
    void ac_test_49_extra_file_and_failed_publication_cannot_seal_successfully() throws Exception {
        RecordingSession session = RecordingSession.open();
        var recording = recorder.recording(environment());
        recording.testClass("example.A");
        Files.writeString(recording.directory.resolve("extra.jsonl"), "unexpected\n");
        unavailable(session::close);
        assertEquals("failed", manifest(recording.directory).path("status").asString());
        session = RecordingSession.open();
        recording = recorder.recording(environment());
        var run = recording.testClass("example.A");
        Path file = recording.directory.resolve("example.A.jsonl");
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("sentinel"), "existing");
        var output = recording;
        assertThrows(IllegalStateException.class, () -> output.publishClass(run, "open"));
        assertEquals("existing", Files.readString(file.resolve("sentinel")));
        assertEquals("publication-failed", manifest(output.directory).path("contexts").get(0).path("audit")
                .path("reasons").get(0).path("code").asString());
        try (var paths = Files.list(output.directory)) {
            assertTrue(paths.noneMatch(path -> path.toString().endsWith(".tmp")));
        }
        assertThrows(IllegalStateException.class, session::close);
    }

    @Test
    void ac_test_45_conflicting_owners_and_unlinked_attributed_starts_remain_audit_only() throws Exception {
        RecordingSession session = RecordingSession.open();
        var recording = recorder.recording(environment());
        var a = recording.testClass("example.A");
        var b = recording.testClass("example.B");
        recorder.begin(a, "test");
        var parent = observation(null).start();
        recorder.end();
        recorder.begin(b, "test");
        observation(parent).start().stop();
        recorder.end();
        parent.stop();
        recording.verify(a);
        JsonNode context = manifest(recording.directory).path("contexts").get(0).path("audit");
        assertEquals(1, context.path("unattributed").asInt());
        assertEquals("conflicting-owner", context.path("reasons").get(0).path("code").asString());
        assertEquals(0, lines(recording.directory, "example.B").getLast().path("attributed").asInt());
        var tuple = new RecordingAudit.Tuple("_host", "alpha", "example.Contract", "read");
        b.audit.start("attributed", null, tuple, "example.B#test", true);
        unavailable(() -> recording.verify(b));
        JsonNode audit = lines(recording.directory, "example.B").getLast();
        assertEquals(1, audit.path("attributed").asInt());
        assertEquals(1, audit.path("unlinked-attributed").asInt());
        assertEquals(1, audit.path("linkage-gaps").asInt());
        assertEquals(2, lines(recording.directory, "example.B").size());
        unavailable(session::close);
    }

    @Test
    void ac_test_49_early_session_close_fails_and_duplicate_close_does_not_hide_failure() throws Exception {
        try (var context = cachedContext(); var session = RecordingSession.open()) {
            var recording = recorder.recording(environment());
            var evidence = recording.testClass("example.A");
            recorder.begin(evidence, "test");
            call();
            unavailable(session::close);
            assertReleased(context, session, recording, evidence);
            recorder.end();
            assertEquals("failed", manifest(recording.directory).path("status").asString());
            assertEquals("participant-incomplete", lines(recording.directory, "example.A").getLast()
                    .path("reasons").get(0).path("code").asString());
            session.close();
            assertReleased(context, session, recording, evidence);
            assertEquals("failed", manifest(recording.directory).path("status").asString());
        }
    }

    @Test
    void ac_test_49_unfinished_participant_prevents_launcher_completion() throws Exception {
        RecordingSession session = RecordingSession.open();
        var recording = recorder.recording(environment());
        recording.testClass("example.A");
        Path file = recording.directory.resolve("manifest.json");
        String text = Files.readString(file).replace("\"participants\":[", "\"participants\":["
                + "{\"id\":\"unfinished\",\"status\":\"open\",\"files\":[]},");
        Files.writeString(file, text);
        unavailable(session::close);
        assertEquals("failed", manifest(recording.directory).path("status").asString());
        assertEquals(2, manifest(recording.directory).path("participants").size());
    }

    @Test
    void ac_test_49_prepared_run_participants_join_without_overwriting_or_double_counting() throws Exception {
        Path directory = root.resolve("runs/prepared");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"prepared\"}\n");
        Files.writeString(directory.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"prepared\","
                + "\"status\":\"open\",\"coverage-scope\":\"maven-executions\",\"expected-classes\":null,"
                + "\"files\":[],\"participants\":[],\"contexts\":[]}\n");
        var environment = environment().withProperty("topolith.test.record-calls.run-id", "prepared");
        for (String name : List.of("example.A", "example.B")) {
            try (var session = RecordingSession.open()) {
                var recording = recorder.recording(environment);
                var run = recording.testClass(name);
                recorder.begin(run, "test");
                call();
                recorder.end();
            }
        }
        JsonNode manifest = manifest(directory);
        assertEquals("open", manifest.path("status").asString());
        assertEquals(2, manifest.path("participants").size());
        assertEquals(2, manifest.path("files").size());
        for (JsonNode participant : manifest.path("participants")) {
            assertEquals("complete", participant.path("status").asString());
            assertEquals(1, participant.path("files").size());
        }
        assertEquals(2, manifest.path("contexts").size());
        for (JsonNode context : manifest.path("contexts")) {
            assertEquals(0, context.path("audit").path("eligible-starts").asInt());
        }
        String original = Files.readString(directory.resolve("example.A.jsonl"));
        var session = RecordingSession.open();
        var recording = recorder.recording(environment);
        unavailable(() -> recording.testClass("example.A"));
        unavailable(session::close);
        assertEquals(original, Files.readString(directory.resolve("example.A.jsonl")));
        assertEquals("failed", manifest(directory).path("status").asString());
    }

    @Test
    void ac_test_49_failed_seal_releases_cached_context_and_rejects_late_publication() throws Exception {
        Path directory = root.resolve("runs/sealed");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("claim.json"), "{\"format-version\":2,\"run-id\":\"sealed\"}\n");
        Files.writeString(directory.resolve("manifest.json"), "{\"format-version\":2,\"run-id\":\"sealed\","
                + "\"status\":\"open\",\"coverage-scope\":\"maven-executions\",\"expected-classes\":[],"
                + "\"files\":[],\"participants\":[],\"contexts\":[]}\n");
        var environment = environment().withProperty("topolith.test.record-calls.run-id", "sealed");
        try (var context = cachedContext(); var session = RecordingSession.open()) {
            var recording = recorder.recording(environment);
            var evidence = recording.testClass("example.A");
            recorder.begin(evidence, "test");
            call();
            recorder.end();
            Path file = directory.resolve("manifest.json");
            Files.writeString(file, Files.readString(file).replace("\"status\":\"open\"", "\"status\":\"complete\""));
            byte[] sealed = Files.readAllBytes(file);
            unavailable(() -> recording.testClass("example.B"));
            unavailable(session::close);
            assertReleased(context, session, recording, evidence);
            assertArrayEquals(sealed, Files.readAllBytes(file));
            assertFalse(Files.exists(directory.resolve("example.B.jsonl")));
            try (var fresh = RecordingSession.open()) {
                unavailable(() -> recorder.recording(environment));
            }
            assertArrayEquals(sealed, Files.readAllBytes(file));
        }
    }

    @Test
    void ac_test_47_launcher_integration_off_creates_no_recording_files() {
        try (var launcher = LauncherFactory.openSession()) {
            assertNotNull(launcher.getLauncher());
            assertFalse(Files.exists(root.resolve("runs")));
        }
    }

    @Test
    void ac_test_49_class_wait_releases_lock_and_does_not_blame_other_classes() throws Exception {
        var session = RecordingSession.open();
        var recording = recorder.recording(environment());
        var a = recording.testClass("example.Waiting");
        recorder.begin(a, "test");
        var work = recorder.track();
        recorder.end();
        var waiting = new java.util.concurrent.CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var verification = executor.submit(() -> {
                waiting.countDown();
                recording.verify(a);
            });
            assertTrue(waiting.await(1, TimeUnit.SECONDS));
            var publication = executor.submit(() -> recording.testClass("example.Independent"));
            try { assertNotNull(publication.get(1, TimeUnit.SECONDS)); }
            finally { work.close(); }
            verification.get(1, TimeUnit.SECONDS);
            // An unowned failure belongs only to the context and is checked at session close.
            call();
            var contextWork = recorder.track();
            try {
                executor.submit(() -> recording.verify(recording.testClass("example.Good")))
                        .get(1, TimeUnit.SECONDS);
            } finally { contextWork.close(); }
        } finally { unavailable(session::close); }
        assertEquals("complete", lines(recording.directory, "example.Good").getLast().path("status").asString());
        assertEquals("failed", manifest(recording.directory).path("status").asString());
    }

    @Test
    void ac_test_44_parallel_cached_context_attachment_retains_every_invocation() throws Exception {
        try (var session = RecordingSession.open(); var executor = Executors.newFixedThreadPool(8)) {
            var barrier = new java.util.concurrent.CyclicBarrier(8);
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 8; i++) {
                int index = i;
                tasks.add(executor.submit(() -> {
                    barrier.await(2, TimeUnit.SECONDS);
                    var recording = recorder.recording(environment());
                    var run = recording.testClass("example.Concurrent" + index);
                    recorder.begin(run, "test");
                    barrier.await(2, TimeUnit.SECONDS);
                    call();
                    recorder.end();
                    recording.verify(run);
                    assertEquals(1, run.audit.snapshot().attributed());
                    return null;
                }));
            }
            for (var task : tasks) { task.get(3, TimeUnit.SECONDS); }
            assertEquals(0, recorder.contextAudit().eligibleStarts());
        }
    }

    private GenericApplicationContext cachedContext() {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton(RecordingSupport.RECORDER, recorder);
        context.refresh();
        return context;
    }

    private void assertReleased(GenericApplicationContext context, RecordingSession session,
                                RecordingSession.Run recording, ModuleCallRecorder.Run evidence) {
        assertTrue(context.isActive());
        assertSame(recorder, context.getBean(RecordingSupport.RECORDER));
        assertFalse(recorder.hasRecordingState(), "cached recorder retains recording state");
        assertFalse(session.hasRecordingState(), "launcher session retains runs");
        assertFalse(recording.hasRecordingState(), "run retains contexts or class evidence");
        assertFalse(evidence.hasRecordingState(), "class retains evidence, audits or recorders");
    }

    private MockEnvironment environment() {
        return new MockEnvironment().withProperty("topolith.test.record-calls.directory", root.toString());
    }

    private void call() {
        observation(null).start().stop();
    }

    private Observation observation(Observation parent) {
        return Observation.createNotStarted("topolith.module.call", () -> {
            var context = new ModuleCallContext("alpha", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
            context.setCallerModule("_host");
            return context;
        }, registry).parentObservation(parent);
    }

    private List<JsonNode> lines(Path directory, String name) throws Exception {
        return Files.readAllLines(directory.resolve(name + ".jsonl")).stream().map(json::readTree).toList();
    }

    private JsonNode manifest(Path directory) throws Exception {
        return json.readTree(Files.readString(directory.resolve("manifest.json")));
    }

    private void unavailable(Runnable action) {
        assertEquals(TopolithCode.TL0084, assertThrows(TopolithException.class, action::run).code());
    }
}
