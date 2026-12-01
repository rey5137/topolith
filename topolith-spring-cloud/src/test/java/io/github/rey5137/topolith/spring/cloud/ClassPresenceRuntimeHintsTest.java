package io.github.rey5137.topolith.spring.cloud;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassPresenceRuntimeHintsTest {
    private static final Pattern PROBE = Pattern.compile(
            "(?:ClassUtils\\.isPresent|Class\\.forName)\\s*\\(");
    @Test
    void ac_aot_15_probe_audit_reads_the_whole_first_argument() {
        Map<String, Set<String>> constants = Map.of("HTTP_STATUS", Set.of("org.springframework.http.HttpStatus"));
        for (String argument : Set.of("WebStatus.HTTP_STATUS + \"Code\"", "\"org.slf4j.\" + \"MDC\"",
                "choose(\"org.slf4j.MDC\", fallback)", "WebStatus.HTTP_STATUS.toString()")) {
            String source = "ClassUtils.isPresent(" + argument + ", loader)";
            var probe = PROBE.matcher(source);
            assertTrue(probe.find());
            String actual = firstArgument(source, probe.end());
            assertEquals(argument, actual);
            assertThrows(IllegalArgumentException.class, () -> fixedTypes(actual, constants), argument);
        }
        assertEquals(Set.of("org.slf4j.MDC"), fixedTypes("\"org.slf4j.MDC\"", constants));
        assertEquals(constants.get("HTTP_STATUS"), fixedTypes("WebStatus.HTTP_STATUS", constants));
    }

    @Test
    void ac_aot_15_every_fixed_class_presence_probe_has_a_type_hint() throws Exception {
        Map<String, String> sources = new HashMap<>();
        Map<String, Set<String>> constants = new HashMap<>();
        Pattern field = Pattern.compile("String\\s+([A-Z_]+)\\s*=\\s*(.*?);", Pattern.DOTALL);
        try (var paths = Files.walk(Path.of("src/main/java"))) {
            for (Path path : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(path);
                sources.put(path.getFileName().toString(), source);
                var fields = field.matcher(source);
                while (fields.find()) {
                    if (fields.group(2).trim().matches("\"[\\w.$]+\"")) {
                        constants.put(fields.group(1), fixedTypes(fields.group(2).trim(), Map.of()));
                    }
                }
            }
        }
        assertFalse(sources.isEmpty());
        Set<String> names = new TreeSet<>();
        sources.forEach((file, source) -> {
            var probes = PROBE.matcher(source);
            while (probes.find()) {
                String argument = firstArgument(source, probes.end());
                names.addAll(fixedTypes(argument, constants));
            }
        });
        assertEquals(3, names.size());
        RuntimeHints hints = new RuntimeHints();
        new Resilience4jRuntimeHints().registerHints(hints, getClass().getClassLoader());
        for (String name : names) {
            assertTrue(RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).test(hints), name);
        }
    }
    private static String firstArgument(String source, int start) {
        boolean quoted = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < source.length(); i++) {
            char next = source.charAt(i);
            if (quoted) {
                if (escaped) { escaped = false; }
                else if (next == '\\') { escaped = true; }
                else if (next == '"') { quoted = false; }
            } else if (next == '"') { quoted = true; }
            else if (next == '(') { depth++; }
            else if (next == ')' && depth > 0) { depth--; }
            else if (next == ',' && depth == 0) { return source.substring(start, i).trim(); }
            else if (next == ')') { return source.substring(start, i).trim(); }
        }
        throw new IllegalArgumentException("Probe has no complete first argument: " + source.substring(start));
    }

    private static Set<String> fixedTypes(String argument, Map<String, Set<String>> constants) {
        if (argument.matches("\"[\\w.$]+\"")) {
            return Set.of(argument.substring(1, argument.length() - 1));
        }
        if (argument.matches("[\\w$]+(?:\\.[\\w$]+)*")) {
            Set<String> names = constants.get(argument.substring(argument.lastIndexOf('.') + 1));
            if (names != null && !names.isEmpty()) { return names; }
        }
        throw new IllegalArgumentException("Unclassified probe argument: " + argument);
    }

}
