package io.github.rey5137.topolith.spring.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleCallRecorderTest {
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Map.of(
            "alpha", Mode.INTERNAL, "beta", Mode.INTERNAL, "gamma", Mode.INTERNAL,
            "remote", Mode.EXTERNAL, "loop", Mode.LOOPBACK, "absent", Mode.NONE).get(id));
    private final ObservationRegistry registry = ObservationRegistry.create();
    private final ModuleCallRecorder.Run run = new ModuleCallRecorder.Run("example.Calls$Internal");

    ModuleCallRecorderTest() { registry.observationConfig().observationHandler(recorder); }

    @AfterEach
    void cleanup() {
        recorder.end();
        TransactionSynchronizationManager.clear();
    }

    @Test
    void ac_test_32_exact_shape_sorted_rows_and_repeated_invocations() {
        recorder.begin(run, "run");
        call("beta", "alpha", Mode.INTERNAL, "z", null).stop();
        call("_host", "beta", Mode.INTERNAL, "read", null).stop();
        recorder.end();
        recorder.begin(run, "run");
        call("_host", "beta", Mode.INTERNAL, "read", null).stop();
        String contract = Contract.class.getName();
        assertEquals("{\"test\":\"example.Calls$Internal#run\",\"caller\":\"_host\",\"callee\":\"beta\","
                + "\"contract\":\"" + contract + "\",\"method\":\"read\",\"count\":2,\"largest-per-root\":1,"
                + "\"in-transaction\":0,\"roots\":[{\"root\":1,\"count\":1},{\"root\":2,\"count\":1}],\"nested\":[]}\n"
                + "{\"test\":\"example.Calls$Internal#run\",\"caller\":\"beta\",\"callee\":\"alpha\","
                + "\"contract\":\"" + contract + "\",\"method\":\"z\",\"count\":1,\"largest-per-root\":1,"
                + "\"in-transaction\":0,\"roots\":[{\"root\":0,\"count\":1}],\"nested\":[]}\n", run.jsonl());
        assertEquals(2, Contract.class.getDeclaredMethods().length);
    }

    @Test
    void ac_test_32_json_escapes_control_characters_and_keeps_unicode() {
        recorder.begin(run, "quote\"\n\\é");
        call("_host", "alpha", Mode.INTERNAL, "read", null).stop();
        assertEquals("example.Calls$Internal#quote\"\n\\é", rows().getFirst().path("test").asString());
    }

    @Test
    void ac_test_33_root_maximum_is_not_total_and_ordinals_survive_invocations() {
        recorder.begin(run, "roots");
        Observation first = call("_host", "alpha", Mode.INTERNAL, "outer", null);
        Observation intermediary = Observation.createNotStarted("other", registry).parentObservation(first).start();
        for (int i = 0; i < 11; i++) { call("alpha", "beta", Mode.INTERNAL, "read", intermediary).stop(); }
        intermediary.stop();
        first.stop();
        recorder.end();
        recorder.begin(run, "roots");
        Observation second = call("_host", "alpha", Mode.INTERNAL, "outer", null);
        for (int i = 0; i < 10; i++) { call("alpha", "beta", Mode.INTERNAL, "read", second).stop(); }
        second.stop();
        JsonNode row = row("alpha", "beta");
        assertEquals(21, row.path("count").asInt());
        assertEquals(11, row.path("largest-per-root").asInt());
        assertEquals("[{\"root\":0,\"count\":11},{\"root\":1,\"count\":10}]", row.path("roots").toString());
    }

    @Test
    void ac_test_33_split_callers_share_root_through_non_module_observation() {
        recorder.begin(run, "split");
        Observation root = call("_host", "alpha", Mode.INTERNAL, "outer", null);
        for (int i = 0; i < 5; i++) { call("alpha", "beta", Mode.INTERNAL, "read", root).stop(); }
        Observation middle = call("alpha", "gamma", Mode.INTERNAL, "outer", root);
        Observation other = Observation.createNotStarted("other", registry).parentObservation(middle).start();
        for (int i = 0; i < 6; i++) { call("gamma", "beta", Mode.INTERNAL, "read", other).stop(); }
        other.stop();
        middle.stop();
        root.stop();
        assertEquals("[{\"root\":0,\"count\":5}]", row("alpha", "beta").path("roots").toString());
        assertEquals("[{\"root\":0,\"count\":6}]", row("gamma", "beta").path("roots").toString());
    }

    @Test
    void ac_test_34_direct_multihop_and_every_matching_ancestor_are_counted() {
        recorder.begin(run, "nested");
        Observation root = call("alpha", "beta", Mode.INTERNAL, "read", null);
        for (int i = 0; i < 2; i++) { call("beta", "alpha", Mode.INTERNAL, "read", root).stop(); }
        Observation back = call("beta", "alpha", Mode.INTERNAL, "read", root);
        Observation again = call("alpha", "beta", Mode.INTERNAL, "read", back);
        call("beta", "alpha", Mode.INTERNAL, "read", again).stop();
        again.stop();
        back.stop();
        Observation hop = call("beta", "gamma", Mode.INTERNAL, "read", root);
        call("gamma", "alpha", Mode.INTERNAL, "read", hop).stop();
        hop.stop();
        root.stop();
        // A sibling and an independent later root supply no ancestors to these calls.
        call("beta", "alpha", Mode.INTERNAL, "read", null).stop();
        assertEquals("[{\"chain\":[\"alpha\",\"beta\",\"alpha\"],\"count\":4},"
                + "{\"chain\":[\"alpha\",\"beta\",\"alpha\",\"beta\",\"alpha\"],\"count\":1}]",
                row("beta", "alpha").path("nested").toString());
        assertEquals("[{\"chain\":[\"alpha\",\"beta\",\"gamma\",\"alpha\"],\"count\":1}]",
                row("gamma", "alpha").path("nested").toString());
        assertTrue(row("beta", "gamma").path("nested").isEmpty());
    }

    @Test
    void ac_test_35_without_spring_tx_the_in_transaction_count_is_zero() {
        var filtered = new ModuleCallRecorder(id -> Mode.INTERNAL,
                new org.springframework.boot.test.context.FilteredClassLoader("org.springframework.transaction"));
        var filteredRegistry = ObservationRegistry.create();
        filteredRegistry.observationConfig().observationHandler(filtered);
        filtered.begin(run, "noTx");
        TransactionSynchronizationManager.setActualTransactionActive(true);
        var context = new ModuleCallContext("beta", Mode.INTERNAL, Contract.class, "read");
        context.setCallerModule("alpha");
        Observation.createNotStarted("topolith.module.call", () -> context, filteredRegistry).start().stop();
        filtered.end();
        assertEquals(0, row("alpha", "beta").path("in-transaction").asInt());
        assertEquals(1, row("alpha", "beta").path("count").asInt());
    }

    @Test
    void ac_test_35_transaction_is_sampled_at_start_and_errors_still_count() {
        recorder.begin(run, "transactions");
        TransactionSynchronizationManager.setActualTransactionActive(true);
        Observation root = call("alpha", "beta", Mode.INTERNAL, "read", null);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        call("beta", "alpha", Mode.INTERNAL, "read", root).stop();
        root.error(new IllegalStateException("secret error"));
        root.stop();
        call("alpha", "beta", Mode.INTERNAL, "read", null).stop();
        assertEquals(2, row("alpha", "beta").path("count").asInt());
        assertEquals(1, row("alpha", "beta").path("in-transaction").asInt());
        assertEquals(0, row("beta", "alpha").path("in-transaction").asInt());
        assertFalse(run.jsonl().contains("secret"));
    }

    @Test
    void ac_test_37_non_internal_caller_callee_and_ancestors_leave_no_evidence() {
        recorder.begin(run, "modes");
        for (var mode : List.of(Mode.EXTERNAL, Mode.LOOPBACK, Mode.NONE)) {
            String id = switch (mode) { case EXTERNAL -> "remote"; case LOOPBACK -> "loop"; default -> "absent"; };
            Observation skipped = call("alpha", id, mode, "read", null);
            Observation other = Observation.createNotStarted("other", registry).parentObservation(skipped).start();
            Observation child = call("alpha", "beta", Mode.INTERNAL, "read", other);
            call("beta", "alpha", Mode.INTERNAL, "read", child).stop();
            child.stop();
            other.stop();
            skipped.stop();
            call(id, "alpha", Mode.INTERNAL, "read", null).stop();
        }
        assertEquals("", run.jsonl());
        call("_host", "alpha", Mode.INTERNAL, "read", null).stop();
        assertEquals(1, rows().size());
        assertEquals(1, rows().getFirst().path("largest-per-root").asInt());
        assertTrue(rows().getFirst().path("nested").isEmpty());
    }

    @Test
    void ac_test_44_conflicting_thread_and_ancestor_owners_are_audited_without_choosing_one() throws Exception {
        recorder.begin(run, "main");
        Observation root = call("_host", "alpha", Mode.INTERNAL, "read", null);
        var otherRun = new ModuleCallRecorder.Run("example.Other");
        try (var executor = Executors.newSingleThreadExecutor()) {
            executor.submit(() -> {
                recorder.begin(otherRun, "worker");
                try {
                    call("alpha", "beta", Mode.INTERNAL, "read", root).stop();
                    call("_host", "gamma", Mode.INTERNAL, "read", null).stop();
                } finally { recorder.end(); }
            }).get();
        }
        root.stop();
        recorder.end();
        call("_host", "alpha", Mode.INTERNAL, "read", null).stop();
        call("alpha", "beta", Mode.INTERNAL, "read", root).stop();
        assertEquals(1, rows().size());
        assertEquals(2, recorder.contextAudit().unattributed());
        assertTrue(recorder.contextAudit().failed());
        assertEquals(1, run.audit.snapshot().late());
        assertTrue(otherRun.jsonl().contains("example.Other#worker"));
        assertFalse(otherRun.jsonl().contains("beta"));
    }

    @Test
    void ac_test_32_disabled_observations_and_calls_outside_lifecycle_produce_no_rows() {
        call("_host", "alpha", Mode.INTERNAL, "read", null).stop();
        recorder.begin(run, "disabled");
        registry.observationConfig().observationPredicate((name, context) -> false);
        call("_host", "alpha", Mode.INTERNAL, "read", null).stop();
        assertEquals("", run.jsonl());
        assertFalse(recorder.supportsContext(new Observation.Context()));
    }

    @Test
    void ac_test_33_other_named_contexts_do_not_count_as_module_ancestors() {
        recorder.begin(run, "names");
        var context = new ModuleCallContext("remote", Mode.EXTERNAL, Contract.class, "read");
        Observation other = Observation.createNotStarted("other", () -> context, registry).start();
        call("_host", "alpha", Mode.INTERNAL, "read", other).stop();
        other.stop();
        assertEquals(1, rows().size());
        assertEquals("alpha", rows().getFirst().path("callee").asString());
        assertEquals("[{\"root\":0,\"count\":1}]", rows().getFirst().path("roots").toString());
    }

    private Observation call(String caller, String callee, Mode mode, String method, Observation parent) {
        var context = new ModuleCallContext(callee, mode, Contract.class, method);
        context.setCallerModule(caller);
        return Observation.createNotStarted("topolith.module.call", () -> context, registry)
                .parentObservation(parent).start();
    }

    private List<JsonNode> rows() {
        List<JsonNode> rows = new ArrayList<>();
        run.jsonl().lines().forEach(line -> rows.add(JsonMapper.builder().build().readTree(line)));
        return rows;
    }

    private JsonNode row(String caller, String callee) {
        return rows().stream().filter(row -> row.path("caller").asString().equals(caller)
                && row.path("callee").asString().equals(callee)).findFirst().orElseThrow();
    }

    interface Contract {
        void read();
        void read(String value);
    }
}
