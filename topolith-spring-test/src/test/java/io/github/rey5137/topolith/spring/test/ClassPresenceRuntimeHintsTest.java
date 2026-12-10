package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.core.io.support.SpringFactoriesLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassPresenceRuntimeHintsTest {
    private static final Pattern PROBE = Pattern.compile(
            "(?:ClassUtils\\.isPresent|Class\\.forName)\\s*\\(");

    @Test
    void ac_aot_15_spring_test_presence_hints_are_discovered_by_aot() {
        RuntimeHints hints = new RuntimeHints();
        ClassLoader loader = getClass().getClassLoader();
        var registrars = SpringFactoriesLoader.forResourceLocation("META-INF/spring/aot.factories", loader)
                .load(RuntimeHintsRegistrar.class);
        assertTrue(registrars.stream().anyMatch(SpringTestRuntimeHints.class::isInstance));
        registrars.forEach(registrar -> registrar.registerHints(hints, loader));
        assertTrue(RuntimeHintsPredicates.reflection()
                .onType(TypeReference.of("org.springframework.web.client.RestClient")).test(hints),
                "org.springframework.web.client.RestClient");
    }
    @Test
    void ac_aot_15_every_fixed_class_presence_probe_has_a_type_hint() throws Exception {
        Set<String> names = new TreeSet<>();
        Set<String> computed = new TreeSet<>();
        Map<String, Set<String>> constants = new HashMap<>();
        Pattern field = Pattern.compile("String\\s+([A-Z_]+)\\s*=\\s*(.*?);", Pattern.DOTALL);
        try (var paths = Files.walk(Path.of("src/main/java"))) {
            var sources = paths.filter(path -> path.toString().endsWith(".java")).toList();
            assertFalse(sources.isEmpty());
            for (Path path : sources) {
                var fields = field.matcher(Files.readString(path));
                while (fields.find()) {
                    if (fields.group(2).trim().matches("\"[\\w.$]+\"")) {
                        constants.put(fields.group(1), fixedTypes(fields.group(2).trim(), Map.of()));
                    }
                }
            }
            for (Path path : sources) {
                String file = path.getFileName().toString();
                String source = Files.readString(path);
                var probes = PROBE.matcher(source);
                while (probes.find()) {
                    String argument = firstArgument(source, probes.end());
                    if (file.equals("TopolithMockServer.java") && argument.equals("className")) {
                        var calls = Pattern.compile("\\bpresent\\s*\\((?!String\\s)").matcher(source);
                        while (calls.find()) {
                            names.addAll(fixedTypes(firstArgument(source, calls.end()), constants));
                        }
                    } else if (file.equals("ByValue.java") && Set.of("contract", "name").contains(argument)) {
                        computed.add(file + ":" + argument);
                    } else if (file.equals("StatementAttribution.java") && argument.equals("type")) {
                        computed.add(file + ":" + argument);
                    } else if (file.equals("SpringTestRuntimeHints.java") && argument.equals("name")) {
                        // Runtime hint registration iterates the already audited fixed probe list.
                    } else if (file.equals("SpringTestRuntimeHints.java") && argument.equals("customizer")) {
                        names.add("org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer");
                    } else {
                        names.addAll(fixedTypes(argument, constants));
                    }
                }
            }
        }
        // Descriptor-driven contract names have type hints from TopologyRuntimeHints.
        assertEquals(Set.of("ByValue.java:contract", "ByValue.java:name", "StatementAttribution.java:type"), computed);
        assertEquals(32, names.size());
        RuntimeHints hints = new RuntimeHints();
        new SpringTestRuntimeHints().registerPresenceHints(hints, getClass().getClassLoader());
        SpringTestRuntimeHints.registerOwnershipPresenceHints(hints, getClass().getClassLoader());
        for (String name : names) {
            if (!org.springframework.util.ClassUtils.isPresent(name, getClass().getClassLoader())) {
                assertFalse(RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).test(hints), name);
                continue;
            }
            assertTrue(RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).test(hints), name);
            var hint = hints.reflection().getTypeHint(TypeReference.of(name));
            assertTrue(hint.getMemberCategories().isEmpty(), name);
            assertEquals(0, hint.methods().count(), name);
            assertEquals(0, hint.constructors().count(), name);
            assertEquals(0, hint.fields().count(), name);
        }
    }

    @Test
    void ac_aot_15_absent_optional_types_contribute_no_presence_hint() throws Exception {
        try (var loader = new FilteredClassLoader(
                "org.mockito", "io.micrometer.observation", "io.micrometer.context")) {
            RuntimeHints hints = new RuntimeHints();
            new SpringTestRuntimeHints().registerHints(hints, loader);
            for (String name : Set.of("org.mockito.Mockito", "org.mockito.MockingDetails",
                    "io.micrometer.observation.ObservationHandler",
                    "io.micrometer.observation.ObservationRegistry", "io.micrometer.context.ContextSnapshotFactory")) {
                assertFalse(RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).test(hints), name);
            }
            assertTrue(RuntimeHintsPredicates.reflection()
                    .onType(TypeReference.of("org.springframework.web.client.RestClient")).test(hints));
        }
    }

    @Test
    void ac_arch_47_ownership_presence_hints_come_only_from_a_context_with_the_check() {
        String probe = "org.springframework.jdbc.datasource.DelegatingDataSource";
        ClassLoader loader = getClass().getClassLoader();
        RuntimeHints global = new RuntimeHints();
        SpringFactoriesLoader.forResourceLocation("META-INF/spring/aot.factories", loader)
                .load(RuntimeHintsRegistrar.class).forEach(registrar -> registrar.registerHints(global, loader));
        assertFalse(RuntimeHintsPredicates.reflection().onType(TypeReference.of(probe)).test(global));

        var hints = new SpringTestRuntimeHints.DataOwnershipHints();
        var production = new DefaultListableBeanFactory();
        assertNull(hints.processAheadOfTime(production));
        var test = new DefaultListableBeanFactory();
        test.registerBeanDefinition(DataOwnership.class.getName(), new RootBeanDefinition(DataOwnership.class));
        var generation = new TestGenerationContext(ClassPresenceRuntimeHintsTest.class);
        hints.processAheadOfTime(test).applyTo(generation, null);
        assertTrue(RuntimeHintsPredicates.reflection().onType(TypeReference.of(probe))
                .test(generation.getRuntimeHints()));
    }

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
