package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Atomic publication of one class's v2 evidence (D-233). */
final class ModuleCallEvidenceFile {
    private final Path file;

    ModuleCallEvidenceFile(Path directory, String className) { file = directory.resolve(className + ".jsonl"); }

    void publish(String runId, ModuleCallRecorder.Run run, String status) {
        synchronized (run) {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("type", "header");
            header.put("format-version", 2);
            header.put("run-id", runId);
            header.put("test-class", run.className);
            Map<String, Object> audit = new LinkedHashMap<>();
            audit.put("type", "audit");
            audit.put("run-id", runId);
            audit.put("status", status);
            audit.put("policy", "causal");
            audit.put("capabilities", RecordingJson.capabilities());
            audit.putAll(RecordingJson.audit(run.audit.snapshot()));
            String calls = run.jsonl().replace("{\"test\":", "{\"type\":\"call\",\"test\":");
            atomic(file, RecordingJson.encode(header) + "\n" + calls + RecordingJson.encode(audit) + "\n");
        }
    }

    static void atomic(Path file, String text) {
        try {
            io.github.rey5137.topolith.core.internal.RecordingFiles.atomic(file, text);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot write call evidence " + file,
                    ModuleCallRecorder.unavailable("Publication failed for " + file + ": " + failure.getMessage()));
        }
    }
}
