package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleCallRecordingAttributionTest {
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
    private final ObservationRegistry registry = ObservationRegistry.create();
    private final ModuleCallRecorder.Run a = new ModuleCallRecorder.Run("example.A");
    private final ModuleCallRecorder.Run b = new ModuleCallRecorder.Run("example.B");

    ModuleCallRecordingAttributionTest() { registry.observationConfig().observationHandler(recorder); }

    @AfterEach
    void cleanup() { recorder.end(); }

    @Test
    void ac_test_44_repeated_public_names_get_distinct_tokens_and_roots() {
        String first = recorder.begin(a, "repeat");
        call("_host", "alpha", null).stop();
        recorder.end();
        String second = recorder.begin(a, "repeat");
        call("_host", "alpha", null).stop();
        assertNotEquals(first, second);
        assertTrue(a.jsonl().contains("\"roots\":[{\"root\":0,\"count\":1},{\"root\":1,\"count\":1}]"));
        assertEquals(2, a.audit.snapshot().attributed());
    }

    @Test
    void ac_test_44_overlapping_invocations_classes_and_cached_context_do_not_exchange_roots() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> recordConcurrent(a, barrier));
            var second = executor.submit(() -> recordConcurrent(b, barrier));
            assertNotEquals(first.get(), second.get());
        }
        for (var run : List.of(a, b)) {
            assertEquals(2, run.audit.snapshot().attributed());
            assertTrue(run.jsonl().contains("\"root\":0"));
            assertTrue(run.jsonl().contains("\"root\":1"));
        }
        assertFalse(a.jsonl().contains("example.B"));
        assertFalse(b.jsonl().contains("example.A"));
        assertEquals(0, recorder.contextAudit().eligibleStarts());
    }

    private String recordConcurrent(ModuleCallRecorder.Run run, CyclicBarrier barrier) throws Exception {
        String token = recorder.begin(run, "same");
        try {
            barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
            call("_host", "alpha", null).stop();
            barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
            call("_host", "alpha", null).stop();
            return token;
        } finally { recorder.end(); }
    }

    @Test
    void ac_test_44_one_or_two_active_tests_never_supply_a_fallback() throws Exception {
        String token = recorder.begin(a, "a");
        try (var executor = Executors.newSingleThreadExecutor()) {
            executor.submit(() -> call("_host", "alpha", null).stop()).get();
            recorder.begin(b, "b");
            executor.submit(() -> call("_host", "alpha", null).stop()).get();
        }
        recorder.end();
        try (var ignored = recorder.restoreToken(token)) { recorder.end(); }
        assertEquals(2, recorder.contextAudit().unattributed());
        assertEquals(2, count(recorder.contextAudit(), "missing-token"));
        assertEquals("", a.jsonl());
        assertEquals("", b.jsonl());
    }

    @Test
    void ac_test_44_snapshot_preserves_stopped_parent_root_and_bounce_back_without_reopening_it() throws Exception {
        recorder.begin(a, "continuation");
        Observation parent = call("alpha", "beta", null);
        ContextSnapshot snapshot;
        try (var ignored = parent.openScope()) { snapshot = recorder.capture(); }
        parent.stop();
        try (var executor = Executors.newSingleThreadExecutor()) {
            executor.submit(() -> {
                try (var ignored = snapshot.setThreadLocals()) { call("beta", "alpha", null).stop(); }
            }).get();
        }
        assertEquals(2, a.audit.snapshot().attributed());
        assertEquals(0, a.audit.snapshot().linkageGaps());
        assertTrue(a.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
        assertFalse(a.jsonl().contains("\"root\":1"));
        assertEquals(null, registry.getCurrentObservation());
    }

    @Test
    void ac_test_44_identity_only_creates_independent_roots_and_contexts_reject_foreign_tokens() {
        String token = recorder.begin(a, "independent");
        call("alpha", "beta", null).stop();
        try (var ignored = recorder.restoreToken(token)) { call("beta", "alpha", null).stop(); }
        assertTrue(a.jsonl().contains("\"root\":1"));
        assertFalse(a.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
        var other = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var context = context("_host", "alpha");
        context.setName("topolith.module.call");
        try (var ignored = other.restoreToken(token)) { other.onStart(context); }
        assertEquals(1, other.contextAudit().unattributed());
        assertEquals(1, count(other.contextAudit(), "invalid-token"));
    }

    @Test
    void ac_test_45_delayed_a_during_b_is_late_a_and_scope_restores_b() {
        String token = recorder.begin(a, "a");
        ContextSnapshot snapshot = recorder.capture();
        recorder.end();
        recorder.begin(b, "b");
        try (var ignored = snapshot.setThreadLocals()) { call("_host", "alpha", null).stop(); }
        call("_host", "beta", null).stop();
        try (var ignored = recorder.restoreToken(token)) { call("_host", "alpha", null).stop(); }
        assertEquals("", a.jsonl());
        assertEquals(2, a.audit.snapshot().late());
        assertEquals(2, count(a.audit.snapshot(), "finished-invocation"));
        assertEquals("example.A#a", a.audit.snapshot().reasons().getFirst().reason().test());
        assertFalse(a.audit.snapshot().failed());
        assertEquals(1, b.audit.snapshot().attributed());
        assertFalse(b.jsonl().contains("alpha"));
    }

    @Test
    void ac_test_45_between_method_invalid_and_conflicting_starts_keep_exact_tuple_reasons() {
        call("_host", "alpha", null).stop();
        try (var ignored = recorder.restoreToken("unknown")) { call("alpha", "beta", null).stop(); }
        recorder.begin(a, "a");
        Observation parent = call("alpha", "beta", null);
        recorder.begin(b, "b");
        call("beta", "alpha", parent).stop();
        parent.stop();
        var audit = recorder.contextAudit();
        assertEquals(3, audit.eligibleStarts());
        assertEquals(3, audit.unattributed());
        assertEquals(1, count(audit, "missing-token"));
        assertEquals(1, count(audit, "invalid-token"));
        assertEquals(1, count(audit, "conflicting-owner"));
        assertTrue(audit.failed());
        assertTrue(audit.reasons().stream().allMatch(entry -> entry.reason().tuple() != null));
        assertEquals(0, b.audit.snapshot().eligibleStarts());
    }

    @Test
    void ac_test_45_missing_claimed_parent_is_unlinked_attributed_and_never_invents_a_root() {
        recorder.begin(a, "gap");
        var foreignRegistry = ObservationRegistry.create();
        foreignRegistry.observationConfig().observationHandler(new io.micrometer.observation.ObservationHandler<>() {
            @Override public boolean supportsContext(Observation.Context context) { return true; }
        });
        Observation parent = Observation.createNotStarted("topolith.module.call",
                () -> context("alpha", "beta"), foreignRegistry).start();
        call("beta", "alpha", parent).stop();
        parent.stop();
        assertEquals("", a.jsonl());
        assertEquals(1, a.audit.snapshot().attributed());
        assertEquals(1, a.audit.snapshot().unlinkedAttributed());
        assertEquals(1, a.audit.snapshot().linkageGaps());
        assertEquals(1, count(a.audit.snapshot(), "missing-parent"));
        assertTrue(a.audit.snapshot().failed());
    }

    @Test
    void ac_test_45_identified_fixture_and_autonomous_activity_reconcile_without_failure() {
        for (var activity : List.of(ModuleCallRecorder.Activity.STARTUP, ModuleCallRecorder.Activity.CLASS_FIXTURE,
                ModuleCallRecorder.Activity.AUTONOMOUS_SCHEDULED, ModuleCallRecorder.Activity.AUTONOMOUS_BROKER)) {
            try (var ignored = recorder.identify(activity)) { call("_host", "alpha", null).stop(); }
        }
        var audit = recorder.contextAudit();
        assertEquals(4, audit.eligibleStarts());
        assertEquals(2, audit.fixture());
        assertEquals(2, audit.unattributed());
        assertEquals(2, audit.autonomous());
        assertFalse(audit.failed());
    }

    @Test
    void ac_test_45_tracked_work_closes_exactly_once_in_its_original_audit() {
        recorder.begin(a, "tracked");
        var work = recorder.track();
        assertEquals(1, a.audit.snapshot().outstanding());
        recorder.end();
        recorder.begin(b, "later");
        work.close();
        work.close();
        assertEquals(0, a.audit.snapshot().outstanding());
        assertEquals(0, b.audit.snapshot().outstanding());
        recorder.end();
        var unowned = recorder.track();
        assertEquals(1, recorder.contextAudit().outstanding());
        unowned.close();
        assertEquals(0, recorder.contextAudit().outstanding());
    }

    @Test
    void ac_test_44_private_snapshot_ignores_global_accessors_and_cleans_error_and_empty_scopes() throws Exception {
        ThreadLocal<String> host = new ThreadLocal<>();
        String key = "recording-test-host-state";
        ContextRegistry.getInstance().registerThreadLocalAccessor(key, host::get, host::set, host::remove);
        try {
            recorder.begin(a, "private");
            host.set("host-a");
            ContextSnapshot snapshot = recorder.capture();
            recorder.end();
            ContextSnapshot empty = recorder.capture();
            try (var executor = Executors.newSingleThreadExecutor()) {
                executor.submit(() -> {
                    host.set("worker");
                    assertThrows(IllegalStateException.class, () -> {
                        try (var ignored = snapshot.setThreadLocals()) {
                            assertEquals("worker", host.get());
                            call("_host", "alpha", null).stop();
                            throw new IllegalStateException("task failure");
                        }
                    });
                    try (var ignored = empty.setThreadLocals()) { call("_host", "beta", null).stop(); }
                    call("_host", "beta", null).stop();
                    assertEquals("worker", host.get());
                    host.remove();
                }).get();
            }
            assertEquals(1, a.audit.snapshot().late());
            assertEquals(2, recorder.contextAudit().unattributed());
            assertEquals("host-a", host.get());
        } finally {
            host.remove();
            ContextRegistry.getInstance().removeThreadLocalAccessor(key);
        }
    }

    private static long count(RecordingAudit.Snapshot audit, String code) {
        return audit.reasons().stream().filter(entry -> entry.reason().code().equals(code))
                .mapToLong(RecordingAudit.Entry::count).sum();
    }

    @Test
    void ac_test_44_duplicate_discovery_counts_once_and_scopes_restore_after_nested_errors() {
        registry.observationConfig().observationHandler(recorder);
        recorder.begin(a, "duplicate");
        Observation parent = call("alpha", "beta", null);
        try (var ignored = parent.openScope()) {
            Observation child = call("beta", "alpha", parent);
            assertThrows(IllegalArgumentException.class, () -> {
                try (var inner = child.openScope()) { throw new IllegalArgumentException("observed failure"); }
            });
            child.stop();
            assertEquals(parent, registry.getCurrentObservation());
        }
        parent.stop();
        assertEquals(null, registry.getCurrentObservation());
        recorder.end();
        call("_host", "alpha", null).stop();
        assertEquals(2, a.audit.snapshot().attributed());
        assertEquals(1, recorder.contextAudit().unattributed());
    }

    @Test
    void ac_test_44_captured_excluded_ancestry_stays_excluded_after_stop() {
        recorder.begin(a, "excluded");
        var excluded = new ModuleCallContext("remote", Mode.LOOPBACK, ModuleCallRecorderTest.Contract.class, "read");
        excluded.setCallerModule("alpha");
        Observation parent = Observation.createNotStarted("topolith.module.call", () -> excluded, registry).start();
        ContextSnapshot snapshot;
        try (var ignored = parent.openScope()) { snapshot = recorder.capture(); }
        parent.stop();
        try (var ignored = snapshot.setThreadLocals()) { call("beta", "alpha", null).stop(); }
        assertEquals(0, a.audit.snapshot().eligibleStarts());
        assertEquals(0, recorder.contextAudit().eligibleStarts());
        assertEquals("", a.jsonl());
        call("_host", "alpha", null).stop();
        assertEquals(1, a.audit.snapshot().attributed());
    }

    @Test
    void ac_test_45_known_late_root_descendants_and_identified_background_chains_do_not_invent_gaps() {
        String token = recorder.begin(a, "late-root");
        recorder.end();
        try (var ignored = recorder.restoreToken(token)) {
            Observation late = call("alpha", "beta", null);
            try (var scope = late.openScope()) { call("beta", "alpha", late).stop(); }
            late.stop();
        }
        try (var ignored = recorder.identify(ModuleCallRecorder.Activity.AUTONOMOUS_SCHEDULED)) {
            Observation autonomous = call("alpha", "beta", null);
            try (var scope = autonomous.openScope()) { call("beta", "alpha", autonomous).stop(); }
            autonomous.stop();
        }
        assertEquals(2, a.audit.snapshot().late());
        assertEquals(0, a.audit.snapshot().linkageGaps());
        assertFalse(a.audit.snapshot().failed());
        assertEquals(2, recorder.contextAudit().autonomous());
        assertEquals(0, recorder.contextAudit().linkageGaps());
        assertFalse(recorder.contextAudit().failed());
    }

    @Test
    void ac_test_45_divergent_captured_and_production_parents_never_invent_a_chain() {
        recorder.begin(a, "divergent");
        Observation first = call("alpha", "beta", null);
        Observation second = call("_host", "gamma", null);
        try (var scope = first.openScope()) { call("gamma", "alpha", second).stop(); }
        first.stop();
        second.stop();
        assertEquals(3, a.audit.snapshot().attributed());
        assertEquals(1, a.audit.snapshot().linkageGaps());
        assertEquals(1, a.audit.snapshot().unlinkedAttributed());
        assertEquals(1, count(a.audit.snapshot(), "missing-parent"));
        assertTrue(a.audit.snapshot().failed());
        assertEquals(2, a.jsonl().lines().count());
        assertFalse(a.jsonl().contains("alpha,beta,gamma,alpha"));
        assertFalse(a.jsonl().contains("\"caller\":\"gamma\""));
    }

    private Observation call(String caller, String callee, Observation parent) {
        return Observation.createNotStarted("topolith.module.call", () -> context(caller, callee), registry)
                .parentObservation(parent).start();
    }

    private static ModuleCallContext context(String caller, String callee) {
        var context = new ModuleCallContext(callee, Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setCallerModule(caller);
        return context;
    }
}
