package io.github.rey5137.topolith.tooling.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.tooling.ExtractionReport.Recording;

/** Validates and aggregates the disjoint class and context audits of a finalized run. */
final class V2Audit {
    private static final List<String> COUNTERS = List.of("eligible-starts", "attributed", "unattributed", "late",
            "fixture", "autonomous", "linkage-gaps", "outstanding", "unlinked-attributed");
    private final Map<String, Object> totals = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> reasons = new java.util.TreeMap<>();
    private final List<Map<String, Object>> contexts = new ArrayList<>();
    private final Set<String> policies = new java.util.TreeSet<>();

    private V2Audit() { COUNTERS.forEach(key -> totals.put(key, 0L)); }

    static Recording read(String id, String scope, Path manifest, List<Path> files) throws IOException {
        V2Audit aggregate = new V2Audit();
        Map<?, ?> envelope = object(RecordingFiles.parse(Files.readString(manifest)));
        Set<String> contextIds = new java.util.HashSet<>();
        for (Object value : array(envelope.get("contexts"))) {
            Map<?, ?> context = object(value);
            String contextId = text(context.get("id"));
            if (!contextIds.add(contextId)) throw new IllegalArgumentException();
            String policy = aggregate.policy(context.get("policy"));
            Map<String, Object> capabilities = capabilities(context.get("capabilities"));
            aggregate.audit(object(context.get("audit")), -1);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", contextId);
            entry.put("policy", policy);
            entry.put("capabilities", capabilities);
            aggregate.contexts.add(Map.copyOf(entry));
        }
        for (Path file : files) {
            List<String> lines = Files.readAllLines(file);
            if (lines.size() < 2) throw new IllegalArgumentException();
            long calls = 0;
            for (String line : lines.subList(1, lines.size() - 1)) {
                calls = Math.addExact(calls, number(object(RecordingFiles.parse(line)).get("count")));
            }
            Map<?, ?> audit = object(RecordingFiles.parse(lines.getLast()));
            aggregate.policy(audit.get("policy"));
            capabilities(audit.get("capabilities"));
            aggregate.audit(audit, calls);
        }
        aggregate.contexts.sort(java.util.Comparator.comparing(context -> (String) context.get("id")));
        aggregate.totals.put("reasons", List.copyOf(aggregate.reasons.values()));
        String policy = aggregate.policies.isEmpty() ? "unknown" : aggregate.policies.size() == 1
                ? aggregate.policies.iterator().next() : "mixed";
        return new Recording(2, id, "verified", scope, "complete", policy,
                List.copyOf(aggregate.contexts), Map.copyOf(aggregate.totals));
    }

    private String policy(Object value) {
        String policy = text(value);
        if (!Set.of("causal", "exclusive-context", "mixed").contains(policy)) throw new IllegalArgumentException();
        policies.add(policy);
        return policy;
    }

    private void audit(Map<?, ?> audit, long calls) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String key : COUNTERS) {
            long count = number(audit.get(key));
            counts.put(key, count);
            totals.put(key, Math.addExact((Long) totals.get(key), count));
        }
        long partition = Math.addExact(Math.addExact(counts.get("attributed"), counts.get("unattributed")),
                Math.addExact(counts.get("late"), counts.get("fixture")));
        if (partition != counts.get("eligible-starts") || counts.get("autonomous") > counts.get("unattributed")
                || counts.get("unlinked-attributed") > counts.get("attributed")
                || counts.get("unlinked-attributed") > counts.get("linkage-gaps")
                || (calls < 0 && (counts.get("attributed") != 0 || counts.get("late") != 0))
                || (calls >= 0
                && Math.addExact(calls, counts.get("unlinked-attributed")) != counts.get("attributed"))) {
            throw new IllegalArgumentException();
        }
        for (Object value : array(audit.get("reasons"))) {
            Map<?, ?> reason = object(value);
            String category = text(reason.get("category"));
            String code = text(reason.get("code"));
            if (!Set.of("unattributed", "late", "fixture", "linkage-gap", "outstanding", "infrastructure")
                    .contains(category) || !Set.of("missing-token", "invalid-token", "conflicting-owner",
                    "finished-invocation", "startup", "class-fixture", "autonomous-scheduled",
                    "autonomous-broker", "missing-parent", "deadline", "missing-infrastructure",
                    "invalid-configuration", "participant-incomplete", "publication-failed", "run-mismatch")
                    .contains(code)) throw new IllegalArgumentException();
            long count = number(reason.get("count"));
            if (count == 0) throw new IllegalArgumentException();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("category", category);
            entry.put("code", code);
            StringBuilder key = new StringBuilder(category).append('\0').append(code);
            if (reason.containsKey("tuple")) {
                Map<?, ?> tuple = object(reason.get("tuple"));
                Map<String, Object> copy = new LinkedHashMap<>();
                for (String part : List.of("caller", "callee", "contract", "method")) {
                    String partValue = text(tuple.get(part));
                    copy.put(part, partValue);
                    key.append('\0').append(partValue);
                }
                entry.put("tuple", copy);
            }
            if (reason.containsKey("test")) {
                String test = text(reason.get("test"));
                key.append('\0').append(test);
                entry.put("test", test);
            }
            Map<String, Object> old = reasons.get(key.toString());
            entry.put("count", old == null ? count : Math.addExact((Long) old.get("count"), count));
            reasons.put(key.toString(), entry);
            if (category.equals("infrastructure")) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0084,
                        "Recording has unresolved infrastructure diagnostics", "Complete the recording run."));
            }
        }
        if (counts.get("unattributed") > counts.get("autonomous") || counts.get("linkage-gaps") > 0
                || counts.get("outstanding") > 0) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0084,
                    "Recording has unresolved coverage diagnostics", "Complete and finalize the recording run."));
        }
    }

    private static Map<String, Object> capabilities(Object value) {
        Map<?, ?> input = object(value);
        Map<String, Object> output = new LinkedHashMap<>();
        for (String name : RecordingFiles.CAPABILITIES) {
            if (!(input.get(name) instanceof Boolean flag)) throw new IllegalArgumentException();
            output.put(name, flag);
        }
        return Map.copyOf(output);
    }

    private static Map<?, ?> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException();
        return map;
    }

    private static List<?> array(Object value) {
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException();
        return list;
    }

    private static String text(Object value) {
        if (!(value instanceof String string) || string.isBlank()) throw new IllegalArgumentException();
        return string;
    }

    private static long number(Object value) {
        if (!(value instanceof Long n) || n < 0) {
            throw new IllegalArgumentException();
        }
        return n;
    }
}
