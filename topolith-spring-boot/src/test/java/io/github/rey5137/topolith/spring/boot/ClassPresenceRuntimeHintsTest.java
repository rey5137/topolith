package io.github.rey5137.topolith.spring.boot;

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
import org.springframework.asm.ClassWriter;
import org.springframework.asm.Opcodes;
import org.springframework.boot.test.context.FilteredClassLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassPresenceRuntimeHintsTest {
    private static final Pattern PROBE = Pattern.compile(
            "(?:ClassUtils\\.isPresent|Class\\.forName)\\s*\\(");
    private static final Pattern CONSTANT = Pattern.compile(
            "(?:String|List<String>)\\s+([A-Z][A-Z_0-9]+)\\s*=\\s*(.*?);", Pattern.DOTALL);
    private static final Pattern TYPE_NAME = Pattern.compile("\"([\\w$]+(?:\\.[\\w$]+)*\\.[A-Z][\\w$]*)\"");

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
        assertTrue(types("\"org.slf4j.\" + \"MDC\"").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> fixedTypes("MDC", Map.of("MDC", types("\"org.slf4j.\" + \"MDC\""))));
    }

    @Test
    void ac_aot_15_every_fixed_class_presence_probe_has_a_type_hint() throws Exception {
        Map<String, String> sources = sources(Path.of("src/main/java"));
        Map<String, Set<String>> constants = new HashMap<>();
        for (String source : sources.values()) {
            var fields = CONSTANT.matcher(source);
            while (fields.find()) {
                constants.computeIfAbsent(fields.group(1), key -> new TreeSet<>()).addAll(types(fields.group(2)));
            }
        }
        Set<String> names = new TreeSet<>();
        Set<String> computed = new TreeSet<>();
        sources.forEach((file, source) -> {
            var probes = PROBE.matcher(source);
            while (probes.find()) {
                String argument = firstArgument(source, probes.end());
                String constant = argument.substring(argument.lastIndexOf('.') + 1);
                if (argument.matches("\"[\\w.$]+\"")
                        || argument.matches("[\\w$]+(?:\\.[\\w$]+)*") && constants.containsKey(constant)
                        && !constants.get(constant).isEmpty()) {
                    names.addAll(fixedTypes(argument, constants));
                } else if (file.equals("HandlerClassificationCheck.java") && argument.equals("name")) {
                    names.addAll(constants.get("ASYNC"));
                } else if (file.equals("GatewaySettings.java") && argument.equals("type")) {
                    var calls = Pattern.compile("missing\\(loader,\\s*([A-Z_]+)").matcher(source);
                    while (calls.find()) {
                        names.addAll(constants.get(calls.group(1)));
                    }
                } else {
                    computed.add(file + ":" + argument);
                }
            }
        });
        // Descriptor contracts/mappings, exception names and published event types are handled by TopologyRuntimeHints.
        // Persistence configuration names come from Spring's condition report, not a fixed probe.
        // TopologyRuntimeHints probes mapped interfaces at AOT build time only, to register their hints.
        assertEquals(Set.of("ContractCallTranslator.java:className", "ContractExceptions.java:name",
                "ContractTransactionBoundary.java:name", "EventListenerCheck.java:name",
                "ExternalContracts.java:mapped", "ExternalContracts.java:name", "ExternalHttpServicesRegistrar.java:name",
                "IdempotencyCheck.java:name", "ModuleExceptionResolver.java:name",
                "TopolithPersistenceCheck.java:configName", "TopologyRuntimeHints.java:name"), computed);
        assertTrue(names.contains("org.slf4j.MDC"));

        // Supply absent optional types too, so a missing hint cannot hide behind the test classpath.
        ClassLoader loader = new ProbeClassLoader(getClass().getClassLoader(), names);
        RuntimeHints hints = new RuntimeHints();
        new TopolithEndpointRuntimeHints().registerHints(hints, loader);
        assertTrue(RuntimeHintsPredicates.reflection().onType(TypeReference.of("org.slf4j.MDC")).test(hints),
                "org.slf4j.MDC");
        for (String name : names) {
            assertTrue(RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).test(hints), name);
            assertTrue(hints.reflection().getTypeHint(TypeReference.of(name)).getMemberCategories().isEmpty(), name);
        }
    }

    @Test
    void ac_aot_15_absent_optional_types_contribute_no_presence_hint() throws Exception {
        try (var loader = new FilteredClassLoader("org.slf4j")) {
            RuntimeHints hints = new RuntimeHints();
            new TopolithEndpointRuntimeHints().registerHints(hints, loader);
            assertFalse(RuntimeHintsPredicates.reflection().onType(TypeReference.of("org.slf4j.MDC")).test(hints));
        }
    }

    @Test
    void ac_aot_15_other_main_source_roots_are_accounted_for() throws Exception {
        Set<String> modules = new TreeSet<>();
        try (var paths = Files.list(Path.of(".."))) {
            paths.filter(path -> path.getFileName().toString().startsWith("topolith-"))
                    .filter(path -> Files.isDirectory(path.resolve("src/main")))
                    .forEach(path -> modules.add(path.getFileName().toString()));
        }
        assertEquals(Set.of("topolith-core", "topolith-processor", "topolith-maven-plugin", "topolith-events",
                "topolith-spring-boot", "topolith-spring-cloud", "topolith-spring-cloud-gateway",
                "topolith-spring-test", "topolith-tooling"), modules, "Audit any new main-source root");
        // The processor runs at compile time; the Maven plugin runs only in Maven, outside native images.
        // Tooling is build-time only and never on a runtime class path (D-214, AC-BUILD-30).
        // There is no separate contract module: its runtime types live in core.
        for (String module : Set.of("topolith-core", "topolith-processor", "topolith-events")) {
            sources(Path.of("..", module, "src/main/java")).forEach((file, source) ->
                    assertFalse(PROBE.matcher(source).find(), module + ":" + file));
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

    private static Map<String, String> sources(Path root) throws Exception {
        Map<String, String> sources = new HashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
                sources.put(path.getFileName().toString(), Files.readString(path));
            }
        }
        assertFalse(sources.isEmpty());
        return sources;
    }

    private static Set<String> types(String expression) {
        expression = expression.trim();
        if (!expression.matches("\"[\\w.$]+\"")
                && !expression.matches("List\\.of\\(\\s*\"[\\w.$]+\"(?:\\s*,\\s*\"[\\w.$]+\")*\\s*\\)")) {
            return Set.of();
        }
        Set<String> names = new TreeSet<>();
        var strings = TYPE_NAME.matcher(expression);
        while (strings.find()) {
            names.add(strings.group(1));
        }
        return names;
    }

    private static final class ProbeClassLoader extends ClassLoader {
        private final Set<String> names;

        ProbeClassLoader(ClassLoader parent, Set<String> names) {
            super(parent);
            this.names = names;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!names.contains(name)) {
                throw new ClassNotFoundException(name);
            }
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
            writer.visitEnd();
            byte[] bytes = writer.toByteArray();
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
