package io.github.rey5137.topolith.spring.test;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Disjoint start counters and overlapping diagnostic reasons (R-TEST-07, D-231). */
final class RecordingAudit {
    record Tuple(String caller, String callee, String contract, String method) { }
    record Reason(String category, String code, Tuple tuple, String test) { }
    record Entry(Reason reason, long count) { }
    record Snapshot(long eligibleStarts, long attributed, long unattributed, long late, long fixture,
                    long autonomous, long linkageGaps, long outstanding, long unlinkedAttributed,
                    List<Entry> reasons, boolean failed) { }

    private static final Comparator<String> TEXT = Comparator.nullsFirst(Comparator.naturalOrder());
    private static final Comparator<Tuple> TUPLES = Comparator.nullsFirst(Comparator.comparing(Tuple::caller)
            .thenComparing(Tuple::callee).thenComparing(Tuple::contract).thenComparing(Tuple::method));
    private final Map<Reason, Long> reasons = new TreeMap<>(Comparator.comparing(Reason::category)
            .thenComparing(Reason::code).thenComparing(Reason::tuple, TUPLES).thenComparing(Reason::test, TEXT));
    private long attributed;
    private long unattributed;
    private long late;
    private long fixture;
    private long autonomous;
    private long linkageGaps;
    private long unlinkedAttributed;
    private long outstanding;
    private final Map<Object, java.util.function.BooleanSupplier> tracked = new java.util.IdentityHashMap<>();
    private boolean failed;
    private boolean released;

    synchronized void start(String category, String code, Tuple tuple, String test, boolean gap) {
        if (released) { return; }
        switch (category) {
            case "attributed" -> attributed++;
            case "unattributed" -> unattributed++;
            case "late" -> late++;
            case "fixture" -> fixture++;
            default -> throw new IllegalArgumentException("Unknown recording category " + category);
        }
        if (code != null) { reason(category, code, tuple, test); }
        boolean autonomousStart = "autonomous-scheduled".equals(code) || "autonomous-broker".equals(code);
        if (autonomousStart) { autonomous++; }
        if (category.equals("unattributed") && !autonomousStart) { failed = true; }
        if (gap) {
            linkageGaps++;
            if (category.equals("attributed")) { unlinkedAttributed++; }
            reason("linkage-gap", "missing-parent", tuple, test);
            failed = true;
        }
    }

    synchronized void reject() { if (!released) { failed = true; } }

    synchronized void failure(String category, String code, Tuple tuple, String test) {
        if (released) { return; }
        reason(category, code, tuple, test);
        failed = true;
    }

    private void reason(String category, String code, Tuple tuple, String test) {
        reasons.merge(new Reason(category, code, tuple, test), 1L, Long::sum);
    }

    synchronized void submitted() { if (!released) { outstanding++; } }
    synchronized void completed() { if (!released) { outstanding--; notifyAll(); } }

    synchronized io.micrometer.context.ContextSnapshot.Scope track(java.util.function.BooleanSupplier cancelled) {
        if (released) { return () -> { }; }
        Object key = new Object();
        tracked.put(key, cancelled);
        outstanding++;
        return () -> {
            synchronized (this) {
                if (tracked.remove(key) != null) { completed(); }
            }
        };
    }

    private void releaseCancelled() {
        var tasks = tracked.values().iterator();
        while (tasks.hasNext()) {
            if (tasks.next().getAsBoolean()) { tasks.remove(); outstanding--; }
        }
    }

    synchronized void release() {
        released = true;
        tracked.clear();
        reasons.clear();
        attributed = unattributed = late = fixture = autonomous = linkageGaps = unlinkedAttributed = outstanding = 0;
        failed = false;
        notifyAll();
    }

    synchronized boolean hasState() {
        return !tracked.isEmpty() || !reasons.isEmpty() || attributed != 0 || unattributed != 0 || late != 0
                || fixture != 0 || autonomous != 0 || linkageGaps != 0 || unlinkedAttributed != 0
                || outstanding != 0 || failed;
    }

    synchronized boolean await(long timeoutMillis) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (outstanding > 0) {
            releaseCancelled();
            if (outstanding == 0) { break; }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) { break; }
            try {
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this,
                        Math.min(remaining, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(10)));
            }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
        }
        if (outstanding > 0) {
            if (reasons.keySet().stream().noneMatch(reason -> reason.code().equals("deadline"))) {
                failure("outstanding", "deadline", null, null);
            }
        }
        return !failed;
    }

    synchronized Snapshot snapshot() {
        releaseCancelled();
        return new Snapshot(attributed + unattributed + late + fixture, attributed, unattributed, late, fixture,
                autonomous, linkageGaps, outstanding, unlinkedAttributed,
                reasons.entrySet().stream().map(entry -> new Entry(entry.getKey(), entry.getValue())).toList(), failed);
    }
}
