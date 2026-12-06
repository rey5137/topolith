package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

class ModuleCallRecordingLauncherTest {
    @TempDir Path root;

    @Test
    void ac_test_49_plain_and_all_skipped_classes_publish_verified_zero_call_files() throws Exception {
        String flag = "topolith.test.record-calls";
        String directory = flag + ".directory";
        String id = flag + ".run-id";
        Map<String, String> previous = new java.util.HashMap<>();
        for (String key : List.of(flag, directory, id)) { previous.put(key, System.getProperty(key)); }
        try {
            System.setProperty(flag, "true");
            System.setProperty(directory, root.toString());
            System.setProperty(id, "launcher");
            try (var discovery = LauncherFactory.openSession()) {
                discovery.getLauncher().discover(LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectClass(Plain.class)).build());
            }
            assertFalse(Files.exists(root.resolve("runs")), "Discovery alone must not claim a recording run");
            try (var session = LauncherFactory.openSession()) {
                var summary = new SummaryGeneratingListener();
                session.getLauncher().execute(LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectClass(Plain.class), selectClass(Skipped.class)).build(), summary);
                assertEquals(1, summary.getSummary().getTestsSucceededCount());
                assertEquals(1, summary.getSummary().getTestsSkippedCount());
            }
            Path run = root.resolve("runs/launcher");
            for (Class<?> type : List.of(Plain.class, Skipped.class)) {
                var lines = Files.readAllLines(run.resolve(type.getName() + ".jsonl"));
                assertEquals(2, lines.size());
                Map<?, ?> audit = (Map<?, ?>) RecordingFiles.parse(lines.getLast());
                assertEquals("complete", audit.get("status"));
                assertEquals(0L, audit.get("eligible-starts"));
            }
            Map<?, ?> manifest = (Map<?, ?>) RecordingFiles.parse(Files.readString(run.resolve("manifest.json")));
            assertEquals("complete", manifest.get("status"));
            assertEquals(2, ((List<?>) manifest.get("files")).size());
        } finally {
            previous.forEach((key, value) -> {
                if (value == null) { System.clearProperty(key); } else { System.setProperty(key, value); }
            });
        }
    }

    static class Plain { @Test void test() { } }
    @Disabled
    static class Skipped { @Test void test() { } }
}
