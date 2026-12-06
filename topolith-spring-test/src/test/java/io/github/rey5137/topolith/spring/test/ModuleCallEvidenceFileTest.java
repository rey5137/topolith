package io.github.rey5137.topolith.spring.test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallEvidenceFileTest {
    @TempDir Path directory;

    @Test
    void ac_test_49_utf8_binary_name_atomic_replacement_and_duplicate_publication() throws Exception {
        Path output = directory.resolve("target/topolith/calls/runs/run");
        var writer = new ModuleCallEvidenceFile(output, "example.Calls$Internal");
        var run = new ModuleCallRecorder.Run("example.Calls$Internal");
        writer.publish("é", run, "open");
        Path file = output.resolve("example.Calls$Internal.jsonl");
        String open = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(open.contains("\"run-id\":\"é\""));
        assertTrue(open.contains("\"test-class\":\"example.Calls$Internal\""));
        assertEquals(2, open.lines().count());
        writer.publish("é", run, "complete");
        String complete = Files.readString(file);
        assertTrue(complete.contains("\"status\":\"complete\""));
        writer.publish("é", run, "complete");
        assertEquals(complete, Files.readString(file));
        try (var files = Files.list(output)) { assertEquals(1, files.count()); }
    }

    @Test
    void ac_test_49_interrupted_temporary_write_is_replaced_without_publishing_partial_content() throws Exception {
        Path file = directory.resolve("example.Calls.jsonl");
        Path temporary = directory.resolve("example.Calls.jsonl.tmp");
        Files.writeString(file, "old");
        Files.writeString(temporary, "interrupted");
        var writer = new ModuleCallEvidenceFile(directory, "example.Calls");
        writer.publish("run", new ModuleCallRecorder.Run("example.Calls"), "open");
        assertTrue(Files.readString(file).startsWith("{\"type\":\"header\""));
        assertFalse(Files.readString(file).contains("interrupted"));
        assertFalse(Files.exists(temporary));
    }

    @Test
    void ac_test_49_failed_move_keeps_current_evidence_and_cleans_temp_with_exact_tl0084() throws Exception {
        Path file = Files.createDirectory(directory.resolve("example.Calls.jsonl"));
        Files.writeString(file.resolve("sentinel"), "existing");
        var writer = new ModuleCallEvidenceFile(directory, "example.Calls");
        var failure = assertThrows(IllegalStateException.class,
                () -> writer.publish("run", new ModuleCallRecorder.Run("example.Calls"), "open"));
        assertEquals(TopolithCode.TL0084, ((TopolithException) failure.getCause()).code());
        assertTrue(failure.getMessage().contains(file.toString()));
        assertEquals("existing", Files.readString(file.resolve("sentinel")));
        assertFalse(Files.exists(directory.resolve("example.Calls.jsonl.tmp")));
    }

    @Test
    void ac_test_49_directory_failure_names_output_file_with_exact_tl0084() throws Exception {
        Path blocked = Files.writeString(directory.resolve("blocked"), "file");
        var writer = new ModuleCallEvidenceFile(blocked, "example.Calls");
        var failure = assertThrows(IllegalStateException.class,
                () -> writer.publish("run", new ModuleCallRecorder.Run("example.Calls"), "open"));
        assertEquals(TopolithCode.TL0084, ((TopolithException) failure.getCause()).code());
        assertTrue(failure.getMessage().contains(blocked.resolve("example.Calls.jsonl").toString()));
    }
}
