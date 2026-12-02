package io.github.rey5137.topolith.spring.boot;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

import org.springframework.boot.json.BasicJsonParser;
import org.springframework.boot.json.JsonWriter;

/** The versioned, reflection-free module report (D-200). */
record ModuleHandshake(String module, String apiVersion, boolean transport, Map<String, Externalized> externalized) {
    static final String PATH = "/.topolith/handshake";
    static final int MAX_BYTES = 256 * 1024;
    record Externalized(String destination, String broker) { }

    static String write(String module, String version, Iterable<String> publishes, EventTransport transport,
            Function<String, String> destinations) {
        var entries = new java.util.ArrayList<Map<String, String>>();
        if (transport != null) {
            for (String type : publishes) {
                String destination = destinations.apply(type);
                entries.add(Map.of("type", type, "destination", destination, "broker", transport.broker(destination)));
            }
        }
        var events = new LinkedHashMap<String, Object>();
        events.put("transport", transport == null ? null : Map.of());
        events.put("externalized", entries);
        String json = JsonWriter.standard().writeToString(Map.of("formatVersion", 1, "module", module,
                "apiVersion", version, "events", events));
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Module handshake exceeds 256 KiB");
        }
        return json;
    }

    static ModuleHandshake read(String json, String expectedModule) {
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Module handshake exceeds 256 KiB");
        }
        var document = new BasicJsonParser().parseMap(json);
        var strings = stringTokens(json);
        if (!(document.get("formatVersion") instanceof Number version) || version.doubleValue() != 1) {
            throw new UnsupportedFormat(document.get("formatVersion"));
        }
        String module = text(document.get("module"), strings.get("module"));
        if (!module.equals(expectedModule)) { throw new IllegalArgumentException("Wrong handshake module"); }
        String apiVersion = text(document.get("apiVersion"), strings.get("apiVersion"));
        if (!(document.get("events") instanceof Map<?, ?> events) || !events.containsKey("transport")
                || !(events.get("externalized") instanceof List<?> entries)) {
            throw new IllegalArgumentException("Unreadable handshake events");
        }
        var eventStrings = (Map<?, ?>) strings.get("events");
        boolean absent = nullTransport(events.get("transport"), eventStrings.get("transport"));
        if (!absent && !(events.get("transport") instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Unreadable handshake transport");
        }
        var entryStrings = (List<?>) eventStrings.get("externalized");
        var externalized = new TreeMap<String, Externalized>();
        int index = 0;
        for (Object value : entries) {
            if (!(value instanceof Map<?, ?> entry)) { throw new IllegalArgumentException("Unreadable event"); }
            var fields = (Map<?, ?>) entryStrings.get(index++);
            externalized.put(text(entry.get("type"), fields.get("type")),
                    new Externalized(text(entry.get("destination"), fields.get("destination")),
                            text(entry.get("broker"), fields.get("broker"))));
        }
        return new ModuleHandshake(module, apiVersion, !absent, Map.copyOf(externalized));
    }

    static final class UnsupportedFormat extends IllegalArgumentException {
        UnsupportedFormat(Object version) {
            super("Unsupported handshake formatVersion " + (version instanceof Number ? version : "unreadable")
                    + " (reader: 1)");
        }
    }

    // BasicJsonParser also returns JSON null as a String. Mark quoted values in a companion document.
    private static Map<String, Object> stringTokens(String json) {
        var tokens = new StringBuilder();
        for (int start = 0; start < json.length();) {
            if (json.charAt(start) != '"') {
                tokens.append(json.charAt(start++));
                continue;
            }
            int end = start + 1;
            while (end < json.length() && json.charAt(end) != '"') {
                if (json.charAt(end) == '\\') { end++; }
                end++;
            }
            if (end >= json.length()) { throw new IllegalArgumentException("Unterminated handshake string"); }
            end++;
            int next = end;
            while (next < json.length() && Character.isWhitespace(json.charAt(next))) { next++; }
            boolean key = next < json.length() && json.charAt(next) == ':';
            if (key) { tokens.append(json, start, end); } else { tokens.append('0'); }
            start = end;
        }
        return new BasicJsonParser().parseMap(tokens.toString());
    }

    private static boolean nullTransport(Object value, Object token) {
        return value == null || "null".equals(value) && !(token instanceof Number);
    }

    private static String text(Object value, Object token) {
        if (token instanceof Number && value instanceof String text && !text.isBlank()) { return text; }
        throw new IllegalArgumentException("Unreadable handshake member");
    }
}
