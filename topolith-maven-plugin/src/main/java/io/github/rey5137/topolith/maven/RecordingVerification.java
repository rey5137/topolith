package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;

/** Validates the writer's verified envelopes before the Maven coordinator seals its independent inventory. */
final class RecordingVerification {
    private RecordingVerification() { }

    static void verify(Path directory, String id, Map<String, Object> manifest, Set<String> expected) throws Exception {
        Map<String, Object> claim = read(directory.resolve("claim.json"));
        if (number(claim, "format-version") != 2 || number(manifest, "format-version") != 2) {
            throw new IllegalArgumentException("Invalid recording format version");
        }
        if (!id.equals(text(claim, "run-id")) || !id.equals(text(manifest, "run-id"))
                || !text(manifest, "coverage-scope").equals("maven-executions")) {
            throw RecordingBuild.unavailable("Recording run-mismatch");
        }
        if (!status(manifest).equals("open")) throw RecordingBuild.unavailable("Recording run already failed");
        Set<String> inventory = new TreeSet<>();
        expected.forEach(name -> inventory.add(name + ".jsonl"));
        Set<String> listed = strings(manifest.get("files"));
        Set<String> actual = new TreeSet<>();
        try (var paths = Files.list(directory)) {
            paths.filter(file -> file.toString().endsWith(".jsonl"))
                    .forEach(file -> actual.add(file.getFileName().toString()));
        }
        if (!inventory.equals(listed) || !inventory.equals(actual)) {
            throw RecordingBuild.unavailable("Missing/extra recording class file: expected " + inventory
                    + ", listed " + listed + ", actual " + actual);
        }
        List<?> participants = list(manifest.get("participants"));
        if (participants.isEmpty()) throw RecordingBuild.unavailable("Missing launcher participants");
        Set<String> ids = new HashSet<>();
        Set<String> claimed = new TreeSet<>();
        for (Object value : participants) {
            Map<String, Object> participant = RecordingBuild.object(value);
            if (!ids.add(text(participant, "id"))) throw new IllegalArgumentException("Duplicate participant");
            if (!status(participant).equals("complete")) {
                throw RecordingBuild.unavailable("Unfinished launcher participant");
            }
            for (String file : strings(participant.get("files"))) {
                if (!claimed.add(file)) throw RecordingBuild.unavailable("Duplicate class writer");
            }
        }
        if (!listed.equals(claimed)) throw RecordingBuild.unavailable("Participant file claims do not reconcile");
        List<?> contexts = list(manifest.get("contexts"));
        ids.clear();
        for (Object value : contexts) {
            Map<String, Object> context = RecordingBuild.object(value);
            if (!ids.add(text(context, "id"))) throw new IllegalArgumentException("Duplicate context");
            provenance(context);
            Map<String, Object> audit = RecordingBuild.object(context.get("audit"));
            audit(audit);
            if (number(audit, "attributed") != 0 || number(audit, "late") != 0) {
                throw RecordingBuild.unavailable("Context duplicates class-owned counts");
            }
        }
        for (String name : expected) classFile(directory.resolve(name + ".jsonl"), id, name);
        SqlHitEvidence.read(directory, id, manifest);
    }

    private static void classFile(Path path, String id, String name) throws Exception {
        String contents = Files.readString(path);
        if (!contents.endsWith("\n")) throw new IllegalArgumentException("Missing evidence final newline: " + path);
        List<String> lines = contents.lines().toList();
        if (lines.size() < 2) throw new IllegalArgumentException("Incomplete v2 envelope: " + path);
        Map<String, Object> header = RecordingBuild.object(RecordingFiles.parse(lines.getFirst()));
        if (!text(header, "type").equals("header") || number(header, "format-version") != 2) {
            throw new IllegalArgumentException("Invalid v2 header: " + path);
        }
        if (!id.equals(text(header, "run-id")) || !name.equals(text(header, "test-class"))) {
            throw RecordingBuild.unavailable("Foreign recording class file: " + path);
        }
        long count = 0;
        String previous = null;
        for (int i = 1; i < lines.size() - 1; i++) {
            Map<String, Object> call = RecordingBuild.object(RecordingFiles.parse(lines.get(i)));
            if (!text(call, "type").equals("call") || !text(call, "test").startsWith(name + "#")) {
                throw new IllegalArgumentException("Invalid call ownership: " + path);
            }
            String key = String.join("\0", text(call, "test"), text(call, "caller"), text(call, "callee"),
                    text(call, "contract"), text(call, "method"));
            if (previous != null && previous.compareTo(key) >= 0) throw new IllegalArgumentException("Unsorted calls");
            previous = key;
            long starts = number(call, "count");
            if (starts == 0 || number(call, "in-transaction") > starts) {
                throw new IllegalArgumentException("Invalid call counts");
            }
            long sum = 0, maximum = 0, ordinal = -1;
            for (Object value : list(call.get("roots"))) {
                Map<String, Object> root = RecordingBuild.object(value);
                long next = number(root, "root"), size = number(root, "count");
                if (next <= ordinal || size == 0) throw new IllegalArgumentException("Invalid roots");
                ordinal = next;
                sum = Math.addExact(sum, size);
                maximum = Math.max(maximum, size);
            }
            if (sum != starts || maximum != number(call, "largest-per-root")) {
                throw new IllegalArgumentException("Root totals do not reconcile");
            }
            for (Object value : list(call.get("nested"))) {
                Map<String, Object> nested = RecordingBuild.object(value);
                List<?> chain = list(nested.get("chain"));
                if (chain.size() < 3 || !chain.getFirst().equals(call.get("callee"))
                        || !chain.getLast().equals(call.get("callee"))
                        || !chain.get(chain.size() - 2).equals(call.get("caller"))
                        || number(nested, "count") == 0 || number(nested, "count") > starts
                        || chain.stream().anyMatch(item -> !(item instanceof String))) {
                    throw new IllegalArgumentException("Invalid ancestry");
                }
            }
            count = Math.addExact(count, starts);
        }
        Map<String, Object> audit = RecordingBuild.object(RecordingFiles.parse(lines.getLast()));
        if (!text(audit, "type").equals("audit")) throw new IllegalArgumentException("Missing last audit");
        if (!id.equals(text(audit, "run-id")) || !status(audit).equals("complete")) {
            throw RecordingBuild.unavailable("Unverified class audit: " + path);
        }
        provenance(audit);
        audit(audit);
        if (Math.addExact(count, number(audit, "unlinked-attributed")) != number(audit, "attributed")) {
            throw new IllegalArgumentException("Class totals do not reconcile");
        }
    }

    private static void provenance(Map<String, Object> value) {
        if (!Set.of("causal", "exclusive-context", "mixed").contains(text(value, "policy"))) {
            throw new IllegalArgumentException("Invalid recording policy");
        }
        Map<String, Object> capabilities = RecordingBuild.object(value.get("capabilities"));
        for (String name : RecordingFiles.CAPABILITIES) {
            if (!(capabilities.get(name) instanceof Boolean)) throw new IllegalArgumentException("Missing capability");
        }
    }

    private static void audit(Map<String, Object> value) {
        long partition = 0;
        for (String key : List.of("attributed", "unattributed", "late", "fixture")) {
            partition = Math.addExact(partition, number(value, key));
        }
        long eligible = number(value, "eligible-starts"), autonomous = number(value, "autonomous");
        long gaps = number(value, "linkage-gaps"), unlinked = number(value, "unlinked-attributed");
        if (partition != eligible || autonomous > number(value, "unattributed") || gaps > eligible
                || unlinked > gaps || unlinked > number(value, "attributed")) {
            throw new IllegalArgumentException("Audit totals do not reconcile");
        }
        for (Object entry : list(value.get("reasons"))) {
            Map<String, Object> reason = RecordingBuild.object(entry);
            if (number(reason, "count") == 0) throw new IllegalArgumentException("Invalid reason count");
            String category = text(reason, "category"), code = text(reason, "code");
            if (Set.of("linkage-gap", "outstanding", "infrastructure").contains(category)
                    || (category.equals("unattributed") && !Set.of("autonomous-scheduled", "autonomous-broker")
                    .contains(code))) throw RecordingBuild.unavailable("Failed audit: " + category + "/" + code);
        }
        if (number(value, "outstanding") != 0 || gaps != 0 || number(value, "unattributed") > autonomous) {
            throw RecordingBuild.unavailable("Unresolved recording attribution/work");
        }
    }

    private static Map<String, Object> read(Path path) throws Exception {
        return RecordingBuild.object(RecordingFiles.parse(Files.readString(path)));
    }

    private static String text(Map<String, Object> value, String key) {
        if (!(value.get(key) instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("Missing recording string: " + key);
        }
        return text;
    }

    private static String status(Map<String, Object> value) {
        String status = text(value, "status");
        if (!Set.of("open", "complete", "failed").contains(status)) {
            throw new IllegalArgumentException("Invalid recording status");
        }
        return status;
    }

    private static long number(Map<String, Object> value, String key) {
        if (!(value.get(key) instanceof Long number) || number < 0) {
            throw new IllegalArgumentException("Invalid recording integer: " + key);
        }
        return number;
    }

    private static List<?> list(Object value) {
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException("Expected recording array");
        return list;
    }

    private static Set<String> strings(Object value) {
        TreeSet<String> result = new TreeSet<>();
        for (Object item : list(value)) {
            if (!(item instanceof String name) || !result.add(name)) {
                throw new IllegalArgumentException("Invalid/duplicate filename");
            }
        }
        return result;
    }
}
