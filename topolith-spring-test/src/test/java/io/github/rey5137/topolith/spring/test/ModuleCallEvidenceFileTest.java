package io.github.rey5137.topolith.spring.test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleCallEvidenceFileTest {
    @TempDir Path directory;

    @Test
    void ac_test_32_utf8_file_exact_binary_name_and_replacement() throws Exception {
        Path output = directory.resolve("target/topolith/calls");
        var writer = new ModuleCallEvidenceFile(output, "example.Calls$Internal");
        writer.invalidate();
        assertFalse(Files.exists(output));
        writer.publish("{\"test\":\"é\"}\n");
        Path file = output.resolve("example.Calls$Internal.jsonl");
        assertEquals("{\"test\":\"é\"}\n", Files.readString(file, StandardCharsets.UTF_8));
        writer.publish("{\"count\":2}\n");
        writer.publish("{\"count\":2}\n");
        assertEquals("{\"count\":2}\n", Files.readString(file));
        try (var files = Files.list(output)) { assertEquals(1, files.count()); }
        writer.invalidate();
        assertFalse(Files.exists(file));
        writer.publish("");
        assertEquals(0, Files.size(file));
    }

    @Test
    void ac_test_39_stale_temp_removed_and_later_run_replaces_old_evidence() throws Exception {
        Path file = directory.resolve("example.Calls.jsonl");
        Path temporary = directory.resolve("example.Calls.jsonl.tmp");
        Files.writeString(file, "old");
        Files.writeString(temporary, "interrupted");
        var writer = new ModuleCallEvidenceFile(directory, "example.Calls");
        writer.invalidate();
        assertFalse(Files.exists(file));
        assertFalse(Files.exists(temporary));
        writer.publish("fresh\n");
        assertEquals("fresh\n", Files.readString(file));
        assertFalse(Files.exists(temporary));
    }

    @Test
    void ac_test_39_failed_move_keeps_current_evidence_and_cleans_temp() throws Exception {
        Path file = Files.createDirectory(directory.resolve("example.Calls.jsonl"));
        Files.writeString(file.resolve("sentinel"), "existing");
        var writer = new ModuleCallEvidenceFile(directory, "example.Calls");
        var failure = assertThrows(IllegalStateException.class, () -> writer.publish("partial"));
        assertTrue(failure.getMessage().contains(file.toString()));
        assertEquals("existing", Files.readString(file.resolve("sentinel")));
        assertFalse(Files.exists(directory.resolve("example.Calls.jsonl.tmp")));
    }

    @Test
    void ac_test_39_directory_and_invalidation_failures_name_output_file() throws Exception {
        Path blocked = Files.writeString(directory.resolve("blocked"), "file");
        var writer = new ModuleCallEvidenceFile(blocked, "example.Calls");
        var failure = assertThrows(IllegalStateException.class, () -> writer.publish("partial"));
        assertTrue(failure.getMessage().contains(blocked.resolve("example.Calls.jsonl").toString()));
        Files.createDirectory(directory.resolve("example.Calls.jsonl.tmp"));
        Files.writeString(directory.resolve("example.Calls.jsonl.tmp/child"), "blocked");
        var invalidator = new ModuleCallEvidenceFile(directory, "example.Calls");
        failure = assertThrows(IllegalStateException.class, invalidator::invalidate);
        assertTrue(failure.getMessage().contains(directory.resolve("example.Calls.jsonl").toString()));
    }
}
