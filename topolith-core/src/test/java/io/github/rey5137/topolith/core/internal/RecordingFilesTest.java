package io.github.rey5137.topolith.core.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RecordingFilesTest {
    @TempDir Path temp;

    @Test
    void ac_test_49_shared_wire_roundtrips_order_unicode_controls_null_and_long_limits() {
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("format-version", 2L);
        object.put("text", "日本語 \" \\ \n\r\t\b\f" + (char) 1);
        object.put("numbers", List.of(Long.MIN_VALUE, Long.MAX_VALUE, 0L, true, false));
        object.put("null", null);
        String encoded = RecordingFiles.encode(object);
        assertEquals(object, RecordingFiles.parse(encoded));
        assertEquals("{\"format-version\":2,\"run-id\":\"run\"}", RecordingFiles.encode(RecordingFiles.claim("run")));
        assertEquals(List.of("format-version", "run-id", "status", "coverage-scope", "expected-classes", "files",
                "participants", "contexts"), new ArrayList<>(RecordingFiles.manifest("run", "open", "launcher-session",
                null, List.of(), List.of(), List.of()).keySet()));
        assertEquals(12, RecordingFiles.CAPABILITIES.size());
        assertTrue(encoded.startsWith("{\"format-version\":2,"));
        assertEquals(List.of("\"", "\\", "/", "\b", "\f", "\n", "\r", "\t", "A"),
                RecordingFiles.parse(
                        "[\"\\\"\",\"\\\\\",\"\\/\",\"\\b\",\"\\f\",\"\\n\",\"\\r\",\"\\t\",\"\\u0041\"]"));
    }

    @Test
    void ac_test_49_strict_wire_rejects_ambiguity_malformed_types_and_excessive_nesting() {
        List<String> inputs = new ArrayList<>(List.of("", "{} []", "{\"x\":null,\"x\":1}", "[1,]", "01", "1.2",
                "9223372036854775808", "-", "\"\\x\"", "\"\\u00xx\"", "\"\n\"", "{x:1}", "[", "\"unterminated"));
        inputs.add("[".repeat(130) + "0" + "]".repeat(130));
        for (String input : inputs) {
            assertThrows(IllegalArgumentException.class, () -> RecordingFiles.parse(input), input);
        }
        assertThrows(IllegalArgumentException.class, () -> RecordingFiles.encode(new Object()));
    }

    @Test
    void ac_test_49_atomic_replacement_scavenges_interrupted_write_and_preserves_failed_target() throws Exception {
        Path file = temp.resolve("run/manifest.json");
        RecordingFiles.atomic(file, "old\n");
        Files.writeString(file.resolveSibling("manifest.json.tmp"), "interrupted");
        RecordingFiles.atomic(file, "new\n");
        assertEquals("new\n", Files.readString(file));
        assertFalse(Files.exists(file.resolveSibling("manifest.json.tmp")));
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("keep"), "unchanged");
        assertThrows(IOException.class, () -> RecordingFiles.atomic(file, "failed"));
        assertFalse(Files.exists(file.resolveSibling("manifest.json.tmp")));
        assertEquals("unchanged", Files.readString(file.resolve("keep")));
    }
}
