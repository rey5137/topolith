package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import org.springframework.core.env.Environment;

/** One launcher boundary for evidence and table baseline maintenance (D-233, D-234, D-292). */
final class RecordingSession implements AutoCloseable {
    private static RecordingSession active;
    private final RecordingSession previous;
    private boolean closed;
    String generatedId;
    private final Map<Path, Run> runs = new LinkedHashMap<>();
    private final TableBaselineRun tableBaselines = new TableBaselineRun();

    private RecordingSession() { previous = active; active = this; }

    static synchronized RecordingSession open() { return new RecordingSession(); }

    static synchronized RecordingSession current() {
        if (active == null) { throw ModuleCallRecorder.unavailable("Recording requires a launcher session"); }
        return active;
    }

    static synchronized TableBaselineRun currentTableBaselines() {
        return active == null ? null : active.tableBaselines;
    }

    synchronized boolean hasRecordingState() { return !runs.isEmpty(); }

    static long timeout(Environment environment) {
        String value = environment.getProperty("topolith.test.record-calls.verification-timeout-ms", "5000");
        try {
            long result = Long.parseLong(value);
            if (result > 0 && result <= Long.MAX_VALUE / 1_000_000) { return result; }
        } catch (NumberFormatException ignored) { }
        throw ModuleCallRecorder.unavailable("Invalid recording verification-timeout-ms: expected a positive integer");
    }

    synchronized Run attach(Environment environment, ModuleCallRecorder recorder) {
        if (closed) { throw ModuleCallRecorder.unavailable("Recording launcher session is already closed"); }
        long timeout = timeout(environment);
        String id = environment.getProperty("topolith.test.record-calls.run-id");
        if (id == null) {
            if (generatedId == null) { generatedId = UUID.randomUUID().toString(); }
            id = generatedId;
        }
        if (id.isBlank() || id.equals(".") || id.equals("..") || id.contains("/") || id.contains("\\")) {
            throw ModuleCallRecorder.unavailable("Invalid recording run-id");
        }
        Path root = Path.of(environment.getProperty("topolith.test.record-calls.directory", "target/topolith/calls"))
                .toAbsolutePath().normalize();
        Path directory = root.resolve("runs").resolve(id);
        String runId = id;
        Run run = runs.computeIfAbsent(directory, ignored -> new Run(directory, runId, timeout));
        if (recorder != null) { run.context(recorder); }
        return run;
    }

    synchronized void recordSql(Environment environment, SqlHitEvidence.Key hit) {
        if (!closed) attach(environment, null).recordSql(hit);
    }

    void publishUnrecorded(String className) {
        List<Run> attached;
        synchronized (this) { attached = List.copyOf(runs.values()); }
        for (Run run : attached) { run.publishUnrecorded(className); }
    }

    @Override
    public void close() {
        List<Run> attached;
        synchronized (this) {
            if (closed) { return; }
            closed = true;
            attached = List.copyOf(runs.values());
            runs.clear();
        }
        RuntimeException failure = null;
        try {
            for (Run run : attached) {
                try { run.finish(); }
                catch (RuntimeException failed) {
                    if (failure == null) { failure = failed; }
                    else { failure.addSuppressed(failed); }
                }
            }
            try { tableBaselines.finish(); }
            catch (RuntimeException failed) {
                if (failure == null) { failure = failed; }
                else { failure.addSuppressed(failed); }
            }
        } finally {
            attached.forEach(Run::release);
            synchronized (RecordingSession.class) { active = previous; }
        }
        if (failure != null) { throw failure; }
    }

    static final class Run {
        final Path directory;
        final String id;
        final long timeout;
        private final String participant = UUID.randomUUID().toString();
        private final Map<String, ModuleCallRecorder.Run> classes = new TreeMap<>();
        private final Map<ModuleCallRecorder, String> contexts = new LinkedHashMap<>();
        private final Map<SqlHitEvidence.Key, Long> sqlHits = new LinkedHashMap<>();
        private String status = "open";
        private String scope = "launcher-session";

        Run(Path directory, String id, long timeout) {
            this.directory = directory;
            this.id = id;
            this.timeout = timeout;
            try {
                Files.createDirectories(directory);
                Path claim = directory.resolve("claim.json");
                Map<String, Object> expected =
                        io.github.rey5137.topolith.core.internal.RecordingFiles.claim(id);
                if (Files.exists(claim)) {
                    if (!read(claim).equals(Map.of("format-version", 2L, "run-id", id))) {
                        throw ModuleCallRecorder.unavailable("Recording claim run-mismatch: " + directory);
                    }
                    if (Files.exists(directory.resolve("manifest.json"))) {
                        Map<String, Object> manifest = read(directory.resolve("manifest.json"));
                        if (!"maven-executions".equals(manifest.get("coverage-scope"))
                                || !"open".equals(manifest.get("status"))) {
                            throw ModuleCallRecorder.unavailable("Recording run-id was already used: " + id);
                        }
                        scope = "maven-executions";
                    }
                } else {
                    Files.writeString(claim, RecordingJson.encode(expected) + "\n", StandardOpenOption.CREATE_NEW);
                }
                publish();
                System.out.println("Topolith recording run-id=" + id
                        + " directory=" + directory.getParent().getParent());
            } catch (IOException failure) {
                throw ModuleCallRecorder.unavailable("Cannot claim recording run " + directory);
            }
        }

        synchronized void context(ModuleCallRecorder recorder) {
            contexts.computeIfAbsent(recorder, ignored -> UUID.randomUUID().toString());
        }

        synchronized void recordSql(SqlHitEvidence.Key hit) {
            if (!"open".equals(status)) throw ModuleCallRecorder.unavailable("SQL after recording completion");
            sqlHits.merge(hit, 1L, Math::addExact);
        }

        synchronized ModuleCallRecorder.Run testClass(String className) {
            checkSealed();
            ModuleCallRecorder.Run run = classes.computeIfAbsent(className, ModuleCallRecorder.Run::new);
            publish();
            if (status.equals("failed")) {
                classes.remove(className);
                publish();
                throw ModuleCallRecorder.unavailable("Recording class is already claimed by another participant");
            }
            publishClass(run, "open");
            return run;
        }

        void publishUnrecorded(String className) {
            ModuleCallRecorder.Run run;
            synchronized (this) {
                if (classes.containsKey(className)) { return; }
                run = testClass(className);
            }
            verify(run);
        }

        synchronized void publishClass(ModuleCallRecorder.Run run, String state) {
            checkSealed();
            try { new ModuleCallEvidenceFile(directory, run.className).publish(id, run, state); }
            catch (RuntimeException failure) {
                run.audit.failure("infrastructure", "publication-failed", null, null);
                contexts.keySet().forEach(recorder ->
                        recorder.audit().failure("infrastructure", "publication-failed", null, null));
                status = "failed";
                publish();
                throw failure;
            }
        }

        void verify(ModuleCallRecorder.Run run) {
            List<ModuleCallRecorder> attached;
            synchronized (this) { attached = List.copyOf(contexts.keySet()); }
            if (attached.stream().anyMatch(recorder -> recorder.active(run))) {
                run.audit.failure("infrastructure", "participant-incomplete", null, null);
            }
            boolean valid = run.audit.await(timeout);
            synchronized (run) {
                RecordingAudit.Snapshot audit = run.audit.snapshot();
                if (audit.attributed() != run.count() + audit.unlinkedAttributed()) {
                    run.audit.failure("infrastructure", "participant-incomplete", null, null);
                    valid = false;
                }
            }
            synchronized (this) {
                publishClass(run, valid ? "complete" : "failed");
                if (!valid) { status = "failed"; }
                publish();
            }
            if (!valid) { throw ModuleCallRecorder.unavailable("Recording verification failed for " + run.className); }
        }

        void release() {
            List<ModuleCallRecorder> attached;
            List<ModuleCallRecorder.Run> owned;
            synchronized (this) {
                attached = List.copyOf(contexts.keySet());
                owned = List.copyOf(classes.values());
                contexts.clear();
                classes.clear();
            }
            attached.forEach(recorder -> recorder.release(this));
            owned.forEach(ModuleCallRecorder.Run::release);
        }

        synchronized boolean hasRecordingState() { return !contexts.isEmpty() || !classes.isEmpty(); }

        void finish() {
            List<ModuleCallRecorder.Run> owned;
            List<ModuleCallRecorder> attached;
            synchronized (this) {
                owned = List.copyOf(classes.values());
                attached = List.copyOf(contexts.keySet());
            }
            RuntimeException failure = null;
            for (ModuleCallRecorder.Run run : owned) {
                try { verify(run); }
                catch (RuntimeException failed) { if (failure == null) { failure = failed; } }
            }
            for (ModuleCallRecorder recorder : attached) {
                if (!recorder.audit().await(timeout)) { synchronized (this) { status = "failed"; } }
            }
            synchronized (this) {
                try {
                    try (var paths = Files.list(directory)) {
                        var actual = paths.filter(path -> path.toString().endsWith(".jsonl"))
                                .map(path -> path.getFileName().toString())
                                .collect(java.util.stream.Collectors.toSet());
                        Map<String, Object> manifest = read(directory.resolve("manifest.json"));
                        Object expected = manifest.get("files");
                        if (!(expected instanceof List<?> known) || !known.containsAll(actual)
                                || !actual.containsAll(files())) {
                            infrastructure("run-mismatch");
                        }
                    }
                    if (classes.isEmpty() && sqlHits.isEmpty()) { infrastructure("participant-incomplete"); }
                } catch (IOException failed) { infrastructure("publication-failed"); }
                if (!status.equals("failed")) { status = "complete"; }
                publish();
                if (failure != null) { throw failure; }
                if (status.equals("failed")) {
                    throw ModuleCallRecorder.unavailable("Recording session verification failed");
                }
            }
        }

        private void infrastructure(String code) {
            status = "failed";
            contexts.keySet().forEach(recorder -> recorder.audit().failure("infrastructure", code, null, null));
        }

        private List<String> files() { return classes.keySet().stream().map(name -> name + ".jsonl").toList(); }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> read(Path file) throws IOException {
            return (Map<String, Object>) RecordingFiles.parse(Files.readString(file));
        }

        @SuppressWarnings("unchecked")
        private void checkSealed() {
            try {
                Map<String, Object> manifest = read(directory.resolve("manifest.json"));
                if ("maven-executions".equals(manifest.get("coverage-scope"))
                        && "complete".equals(manifest.get("status"))) {
                    throw ModuleCallRecorder.unavailable("Recording run is sealed: " + id);
                }
            } catch (IOException failure) {
                throw ModuleCallRecorder.unavailable("Cannot read recording manifest " + directory);
            }
        }

        synchronized void publish() {
            Path lock = directory.resolve("manifest.lock");
            try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    var held = channel.lock()) {
                Path file = directory.resolve("manifest.json");
                Map<String, Object> old = Files.exists(file) ? read(file) : Map.of();
                if ("maven-executions".equals(old.get("coverage-scope"))
                        && "complete".equals(old.get("status"))) {
                    throw ModuleCallRecorder.unavailable("Recording run is sealed: " + id);
                }
                if (!old.isEmpty() && (!id.equals(old.get("run-id"))
                        || !Long.valueOf(2).equals(old.get("format-version")))) {
                    throw ModuleCallRecorder.unavailable("Recording manifest run-mismatch: " + directory);
                }
                List<Map<String, Object>> participants = new ArrayList<>((List<Map<String, Object>>)
                        old.getOrDefault("participants", List.of()));
                participants.removeIf(value -> participant.equals(value.get("id")));
                Map<String, Object> own = new LinkedHashMap<>();
                own.put("id", participant);
                own.put("status", status);
                own.put("files", files());
                TopolithException publicationFailure = null;
                if ("complete".equals(status) && !sqlHits.isEmpty()) {
                    String sqlFile = "sql/" + participant + ".jsonl";
                    try {
                        String rows = SqlHitEvidence.format(id, participant, sqlHits);
                        RecordingFiles.atomic(directory.resolve(sqlFile), rows);
                        own.put(SqlHitEvidence.FILES, List.of(sqlFile));
                    } catch (IOException failure) {
                        infrastructure("publication-failed");
                        publicationFailure = ModuleCallRecorder.unavailable("Cannot publish SQL recording " + sqlFile);
                    }
                }
                participants.add(own);
                participants.sort(Comparator.comparing(value -> (String) value.get("id")));
                TreeSet<String> allFiles = new TreeSet<>();
                participants.forEach(value -> allFiles.addAll((List<String>) value.get("files")));
                long claimed = participants.stream().mapToLong(value -> ((List<?>) value.get("files")).size()).sum();
                if (claimed != allFiles.size()) { infrastructure("run-mismatch"); }
                String aggregate = status;
                if ("failed".equals(old.get("status"))) { aggregate = "failed"; }
                if (scope.equals("maven-executions") && !aggregate.equals("failed")) { aggregate = "open"; }
                if (scope.equals("launcher-session") && aggregate.equals("complete")
                        && participants.stream().anyMatch(value -> !value.get("status").equals("complete"))) {
                    infrastructure("participant-incomplete");
                    aggregate = "failed";
                }
                if (aggregate.equals("failed")) { status = "failed"; }
                List<Map<String, Object>> audits = new ArrayList<>((List<Map<String, Object>>)
                        old.getOrDefault("contexts", List.of()));
                Map<String, Object> manifest = RecordingFiles.manifest(id, aggregate, scope,
                        old.get("expected-classes"), new ArrayList<>(allFiles), participants, audits);
                var sqlFiles = new TreeSet<String>();
                participants.forEach(value -> sqlFiles.addAll((List<String>)
                        value.getOrDefault(SqlHitEvidence.FILES, List.of())));
                if (!sqlFiles.isEmpty()) manifest.put(SqlHitEvidence.FILES, List.copyOf(sqlFiles));
                try {
                    if ("complete".equals(aggregate)) SqlHitEvidence.read(directory, id, manifest);
                } catch (TopolithException failure) {
                    infrastructure("publication-failed");
                    manifest.put("status", status);
                    publicationFailure = failure;
                }
                audits.removeIf(value -> contexts.containsValue(value.get("id")));
                contexts.forEach((recorder, contextId) -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("id", contextId);
                    value.put("policy", recorder.policy());
                    value.put("capabilities", recorder.capabilities());
                    value.put("audit", RecordingJson.audit(recorder.contextAudit()));
                    audits.add(value);
                });
                audits.sort(Comparator.comparing(value -> (String) value.get("id")));
                own.put("status", status);
                ModuleCallEvidenceFile.atomic(file, RecordingJson.encode(manifest) + "\n");
                if (publicationFailure != null) throw publicationFailure;
            } catch (IOException failure) {
                infrastructure("publication-failed");
                throw ModuleCallRecorder.unavailable("Cannot publish recording manifest " + directory);
            }
        }
    }
}
