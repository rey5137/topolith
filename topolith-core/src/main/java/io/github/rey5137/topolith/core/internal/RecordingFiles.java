package io.github.rey5137.topolith.core.internal;

import java.math.BigInteger;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;

/** JDK-only wire and atomic-file primitives shared by recording writers and build coordinators. */
@io.github.rey5137.topolith.core.Incubating
public final class RecordingFiles {
    public static final List<String> CAPABILITIES = List.of("http-servlet", "http-reactive", "test-rest-template",
            "web-test-client", "mock-mvc", "spring-executor", "completable-future", "scheduled", "in-process-listener",
            "broker", "reactor", "exclusive-context");

    public static Diagnostic runDiagnostic(TopolithCode code, String message, String id, String name, String fix) {
        return new Diagnostic(code, message + ": calls/runs/" + id + "/" + name, fix);
    }

    public static Map<String, Object> claim(String id) {
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("format-version", 2);
        claim.put("run-id", id);
        return claim;
    }

    public static Map<String, Object> manifest(String id, String status, String scope, Object expected,
            Object files, Object participants, Object contexts) {
        Map<String, Object> manifest = new LinkedHashMap<>(claim(id));
        manifest.put("status", status);
        manifest.put("coverage-scope", scope);
        manifest.put("expected-classes", expected);
        manifest.put("files", files);
        manifest.put("participants", participants);
        manifest.put("contexts", contexts);
        return manifest;
    }

    private final String input;
    private int offset;

    private RecordingFiles(String input) { this.input = input; }

    public static Object parse(String input) {
        RecordingFiles reader = new RecordingFiles(input);
        Object result = reader.value(0);
        reader.space();
        if (reader.offset != input.length()) throw new IllegalArgumentException();
        return result;
    }

    private Object value(int depth) {
        if (depth > 128) throw new IllegalArgumentException();
        space();
        if (offset == input.length()) throw new IllegalArgumentException();
        char c = input.charAt(offset);
        if (c == '"') return string();
        if (c == '{') {
            offset++;
            Map<String, Object> object = new LinkedHashMap<>();
            if (!take('}')) {
                do {
                    space();
                    if (offset == input.length() || input.charAt(offset) != '"') throw new IllegalArgumentException();
                    String key = string();
                    if (!take(':') || duplicate(object, key, value(depth + 1))) {
                        throw new IllegalArgumentException();
                    }
                } while (take(','));
                if (!take('}')) throw new IllegalArgumentException();
            }
            return object;
        }
        if (c == '[') {
            offset++;
            List<Object> array = new ArrayList<>();
            if (!take(']')) {
                do { array.add(value(depth + 1)); } while (take(','));
                if (!take(']')) throw new IllegalArgumentException();
            }
            return array;
        }
        for (String literal : List.of("true", "false", "null")) {
            if (input.startsWith(literal, offset)) {
                offset += literal.length();
                return literal.equals("null") ? null : Boolean.valueOf(literal);
            }
        }
        int start = offset;
        if (c == '-') offset++;
        if (offset == input.length() || input.charAt(offset) < '0' || input.charAt(offset) > '9') {
            throw new IllegalArgumentException();
        }
        if (input.charAt(offset++) != '0') {
            while (offset < input.length() && input.charAt(offset) >= '0' && input.charAt(offset) <= '9') offset++;
        }
        BigInteger number = new BigInteger(input.substring(start, offset));
        if (number.bitLength() > 63) throw new IllegalArgumentException();
        return number.longValue();
    }

    private String string() {
        offset++;
        StringBuilder result = new StringBuilder();
        while (offset < input.length()) {
            char c = input.charAt(offset++);
            if (c == '"') return result.toString();
            if (c < 0x20) throw new IllegalArgumentException();
            if (c != '\\') { result.append(c); continue; }
            if (offset == input.length()) throw new IllegalArgumentException();
            char escape = input.charAt(offset++);
            switch (escape) {
                case '"', '\\', '/' -> result.append(escape);
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case 'n' -> result.append('\n');
                case 'r' -> result.append('\r');
                case 't' -> result.append('\t');
                case 'u' -> {
                    if (offset + 4 > input.length()) throw new IllegalArgumentException();
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        char hex = input.charAt(offset++);
                        int digit = hex >= '0' && hex <= '9' ? hex - '0'
                                : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                                : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                        if (digit < 0) throw new IllegalArgumentException();
                        code = code * 16 + digit;
                    }
                    result.append((char) code);
                }
                default -> throw new IllegalArgumentException();
            }
        }
        throw new IllegalArgumentException();
    }

    private boolean take(char c) {
        space();
        if (offset < input.length() && input.charAt(offset) == c) { offset++; return true; }
        return false;
    }

    private void space() {
        while (offset < input.length() && " \t\r\n".indexOf(input.charAt(offset)) >= 0) offset++;
    }

    private static boolean duplicate(Map<String, Object> object, String key, Object value) {
        if (object.containsKey(key)) return true;
        object.put(key, value);
        return false;
    }

    public static String encode(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) {
            StringBuilder result = new StringBuilder("\"");
            for (char c : text.toCharArray()) {
                if (c == '\\' || c == '"') result.append('\\').append(c);
                else if (c < 0x20) result.append(String.format("\\u%04x", (int) c));
                else result.append(c);
            }
            return result.append('"').toString();
        }
        if (value instanceof Map<?, ?> map) {
            return "{" + String.join(",", map.entrySet().stream()
                    .map(entry -> encode(entry.getKey()) + ":" + encode(entry.getValue())).toList()) + "}";
        }
        if (value instanceof List<?> list) {
            return "[" + String.join(",", list.stream().map(RecordingFiles::encode).toList()) + "]";
        }
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        throw new IllegalArgumentException("Unsupported recording value");
    }

    public static void atomic(Path file, String text) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
