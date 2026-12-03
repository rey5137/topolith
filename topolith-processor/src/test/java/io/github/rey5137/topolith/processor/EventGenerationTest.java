package io.github.rey5137.topolith.processor;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class EventGenerationTest {
    @TempDir Path work;
    private static final String EVENT = "example.orders.api.Events$Created";

    private Map<String, String> api() {
        return Map.of("example/orders/declaration/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="orders",
                    api={"example.orders.declaration", "example.orders.api"})
                package example.orders.declaration;
                """, "example/orders/api/Events.java", """
                package example.orders.api;
                public class Events {
                    @io.github.rey5137.topolith.annotation.TopolithEvent
                    public record Created(String name) { }
                }
                """, "example/orders/declaration/Marker.java",
                "package example.orders.declaration; public class Marker {} " );
    }

    private Map<String, String> listener(String dependency, String annotation) {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("example/payment/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="payment"%s)
                package example.payment;
                """.formatted(dependency));
        sources.put("example/payment/Listener.java", """
                package example.payment;
                public class Listener {
                    @%s public void receive(example.orders.api.Events.Created event) { }
                }
                """.formatted(annotation));
        String pkg = annotation.substring(0, annotation.lastIndexOf('.'));
        String name = annotation.substring(annotation.lastIndexOf('.') + 1);
        sources.put(annotation.replace('.', '/') + ".java", "package " + pkg
                + "; public @interface " + name + " { }");
        return sources;
    }

    @Test
    void ac_evt_02_separate_api_artifact_records_binary_names_and_all_listener_forms() throws Exception {
        var api = Javac.compile(work.resolve("api"), api(), List.of(Javac.core()), Javac.VERSION);
        assertTrue(api.success(), api.errors());
        assertEquals(Set.of(EVENT), api.api("orders").publishes());
        Path jar = Javac.jar(api.output(), work.resolve("api.jar"));
        int n = 0;
        for (String annotation : List.of("org.springframework.context.event.EventListener",
                "org.springframework.transaction.event.TransactionalEventListener",
                "org.springframework.modulith.events.ApplicationModuleListener")) {
            for (String dependency : List.of(", requires=\"orders\"", ", optional=\"orders\"")) {
                var result = Javac.compile(work.resolve("listener" + n++), listener(dependency, annotation),
                        List.of(Javac.core(), jar), Javac.VERSION);
                assertTrue(result.success(), result.errors());
                assertEquals(Set.of(EVENT), result.module("payment").listens());
                assertTrue(result.module("payment").publishes().isEmpty());
            }
        }
        var implementation = Javac.compile(work.resolve("implementation"), Map.of(
                "example/orders/impl/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="orders",
                    api={"example.orders.declaration", "example.orders.api"})
                package example.orders.impl;
                """, "example/orders/impl/Module.java", "package example.orders.impl; public class Module {}"),
                List.of(Javac.core(), jar), Javac.VERSION);
        assertTrue(implementation.success(), implementation.errors());
        assertEquals(Set.of(EVENT), implementation.module("orders").publishes());
    }

    @Test
    void ac_evt_02_explicit_event_classes_and_composed_listeners_record_subscriptions() throws Exception {
        var api = Javac.compile(work.resolve("api"), api(), List.of(Javac.core()), Javac.VERSION);
        assertTrue(api.success(), api.errors());
        var sources = listener(", optional=\"orders\"", "org.springframework.context.event.EventListener");
        sources.put("org/springframework/context/event/EventListener.java", """
                package org.springframework.context.event;
                public @interface EventListener { Class<?>[] classes() default {}; }
                """);
        sources.put("example/payment/Accepted.java", """
                package example.payment;
                @org.springframework.context.event.EventListener public @interface Accepted { }
                """);
        sources.put("example/payment/Listener.java", """
                package example.payment;
                public class Listener {
                    @org.springframework.context.event.EventListener(classes=example.orders.api.Events.Created.class)
                    public void explicit() { }
                    @Accepted public void composed(example.orders.api.Events.Created event) { }
                }
                """);
        var result = Javac.compile(work.resolve("listener"), sources,
                List.of(Javac.core(), api.output()), Javac.VERSION);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of(EVENT), result.module("payment").listens());
    }

    @Test
    void ac_evt_05_processor_defers_non_round_trip_values_to_the_test_context() throws Exception {
        var sources = new LinkedHashMap<>(api());
        sources.put("example/orders/api/GetterOnly.java", """
                package example.orders.api;
                @io.github.rey5137.topolith.annotation.TopolithEvent
                public final class GetterOnly { public String getName() { return "value"; } }
                """);
        var result = Javac.compile(work.resolve("getter-only"), sources, List.of(Javac.core()), Javac.VERSION);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of(EVENT, "example.orders.api.GetterOnly"), result.api("orders").publishes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"payload", "inherited", "inheritedPayload", "payloadSubtype"})
    void ac_evt_04_generic_listener_types_require_dependencies_and_record_subscriptions(String shape)
            throws Exception {
        var api = Javac.compile(work.resolve("api"), api(), List.of(Javac.core()), Javac.VERSION);
        assertTrue(api.success(), api.errors());
        var sources = listener("", "org.springframework.context.event.EventListener");
        sources.put("org/springframework/context/PayloadApplicationEvent.java", """
                package org.springframework.context;
                public class PayloadApplicationEvent<T> { }
                """);
        String parameter = shape.equals("inherited") ? "T"
                : "org.springframework.context.PayloadApplicationEvent<T>";
        sources.put("example/shared/Base.java", """
                package example.shared;
                public class Base<T> {
                    @org.springframework.context.event.EventListener public void receive(%s event) { }
                }
                """.formatted(parameter));
        sources.put("example/payment/Listener.java", switch (shape) {
            case "inherited", "inheritedPayload" -> """
                    package example.payment;
                    public class Listener extends example.shared.Base<example.orders.api.Events.Created> { }
                    """;
            case "payloadSubtype" -> """
                    package example.payment;
                    import org.springframework.context.PayloadApplicationEvent;
                    public class Listener {
                        public static class Wrapped<T> extends PayloadApplicationEvent<T> { }
                        @org.springframework.context.event.EventListener
                        public void receive(Wrapped<example.orders.api.Events.Created> event) { }
                    }
                    """;
            default -> """
                    package example.payment;
                    import org.springframework.context.PayloadApplicationEvent;
                    public class Listener {
                        @org.springframework.context.event.EventListener
                        public void receive(PayloadApplicationEvent<example.orders.api.Events.Created> event) { }
                    }
                    """;
        });
        assertDependencyAndMetadata(api.output(), sources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fixed", "hierarchy", "alias", "chainedAlias", "localAlias"})
    void ac_evt_04_composed_event_classes_require_dependencies_and_record_subscriptions(String shape) throws Exception {
        var api = Javac.compile(work.resolve("api"), api(), List.of(Javac.core()), Javac.VERSION);
        assertTrue(api.success(), api.errors());
        var sources = listener("", "org.springframework.context.event.EventListener");
        sources.put("org/springframework/core/annotation/AliasFor.java", """
                package org.springframework.core.annotation;
                public @interface AliasFor {
                    Class<? extends java.lang.annotation.Annotation> annotation()
                        default java.lang.annotation.Annotation.class;
                    String attribute() default "";
                    String value() default "";
                }
                """);
        sources.put("org/springframework/context/event/EventListener.java", """
                package org.springframework.context.event;
                public @interface EventListener { Class<?>[] classes() default {}; Class<?>[] value() default {}; }
                """);
        sources.put("example/payment/OnEvent.java", """
                package example.payment;
                @org.springframework.context.event.EventListener
                public @interface OnEvent {
                    @org.springframework.core.annotation.AliasFor(
                        annotation=org.springframework.context.event.EventListener.class, attribute="classes")
                    Class<?>[] types() default {};
                    @org.springframework.core.annotation.AliasFor("types") Class<?>[] value() default {};
                }
                """);
        String declaration = switch (shape) {
            case "fixed" -> "@org.springframework.context.event.EventListener("
                    + "classes=example.orders.api.Events.Created.class)";
            case "hierarchy" -> "@OnEvent(types=example.orders.api.Events.Created.class)";
            default -> "@OnEvent";
        };
        sources.put("example/payment/OnCreated.java", """
                package example.payment;
                %s
                public @interface OnCreated {
                    @org.springframework.core.annotation.AliasFor(annotation=OnEvent.class, attribute="types")
                    Class<?>[] events() default {};
                }
                """.formatted(declaration));
        String annotation = switch (shape) {
            case "alias" -> "OnEvent(types=example.orders.api.Events.Created.class)";
            case "chainedAlias" -> "OnCreated(events=example.orders.api.Events.Created.class)";
            case "localAlias" -> "OnEvent(example.orders.api.Events.Created.class)";
            default -> "OnCreated";
        };
        sources.put("example/payment/Listener.java", """
                package example.payment;
                public class Listener { @%s public void receive() { } }
                """.formatted(annotation));
        assertDependencyAndMetadata(api.output(), sources);
    }

    private void assertDependencyAndMetadata(Path api, Map<String, String> sources) throws Exception {
        var missing = Javac.compile(work.resolve("missing"), sources, List.of(Javac.core(), api), Javac.VERSION);
        assertFalse(missing.success(), "An undeclared event publisher must fail with TL0069");
        assertTrue(missing.errors().contains("TL0069"), missing.errors());
        assertTrue(missing.errors().contains("example.payment.Listener#receive"), missing.errors());
        assertTrue(missing.errors().contains("orders"), missing.errors());
        sources.put("example/payment/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="payment", optional="orders")
                package example.payment;
                """);
        var declared = Javac.compile(work.resolve("declared"), sources, List.of(Javac.core(), api), Javac.VERSION);
        assertTrue(declared.success(), declared.errors());
        assertEquals(Set.of(EVENT), declared.module("payment").listens());
    }

    @Test
    void ac_evt_03_misplaced_marker_names_type_module_and_exact_api_package_rule() throws Exception {
        var sources = new LinkedHashMap<>(api());
        sources.put("example/orders/api/child/Wrong.java", """
                package example.orders.api.child;
                @io.github.rey5137.topolith.annotation.TopolithEvent public record Wrong() { }
                """);
        var result = Javac.compile(work.resolve("wrong"), sources, List.of(Javac.core()), Javac.VERSION);
        assertFalse(result.success());
        assertTrue(result.errors().contains("TL0068"), result.errors());
        assertTrue(result.errors().contains("example.orders.api.child.Wrong"));
        assertTrue(result.errors().contains("orders"));
        assertTrue(result.errors().contains("api packages"));
    }

    private static final String MARK = "@io.github.rey5137.topolith.annotation.TopolithEvent ";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "interface Wrong { }|Wrong|an interface",
            "@interface Wrong { }|Wrong|an annotation",
            "enum Wrong { ONE }|Wrong|an enum",
            "abstract class Wrong { }|Wrong|an abstract class",
            "class Wrong { }|Wrong|a non-final class",
            "sealed interface Wrong permits Wrong.Sub { record Sub() implements Wrong { } }|Wrong|an interface",
            "class Outer { class Wrong { } }|Outer$Wrong|a non-final class",
            "class Outer { final class Wrong { } }|Outer$Wrong|an inner class",
            "class Outer { record Wrong(String name) { } }|Outer$Wrong|",
            "class Outer { static final class Wrong { } }|Outer$Wrong|",
            "record Wrong(String name) { }|Wrong|",
            "final class Wrong { }|Wrong|"})
    void ac_evt_03_marker_on_a_disallowed_kind_names_type_module_and_reason(String declaration, String name,
            String reason) throws Exception {
        // the marker goes on the type named Wrong, wherever it is declared
        String source = declaration.replaceFirst("((?:sealed |abstract |final |static )*(?:class|interface|@interface"
                + "|enum|record) Wrong)", MARK + "$1");
        var sources = new LinkedHashMap<>(api());
        sources.put("example/orders/api/" + name.split("\\$")[0] + ".java",
                "package example.orders.api;\npublic " + source);
        var result = Javac.compile(work.resolve("kind"), sources, List.of(Javac.core()), Javac.VERSION);
        String type = "example.orders.api." + name;
        if (reason == null) {
            assertTrue(result.success(), result.errors());
            assertTrue(result.api("orders").publishes().contains(type), result.api("orders").publishes().toString());
            return;
        }
        assertFalse(result.success());
        assertTrue(result.errors().contains("TL0068"), result.errors());
        assertTrue(result.errors().contains(type), result.errors());
        assertTrue(result.errors().contains("module 'orders'"), result.errors());
        assertTrue(result.errors().contains("is " + reason), result.errors());
    }

    @Test
    void ac_evt_04_undeclared_publisher_is_a_compile_error_with_listener_and_dependency() throws Exception {
        var api = Javac.compile(work.resolve("api"), api(), List.of(Javac.core()), Javac.VERSION);
        assertTrue(api.success(), api.errors());
        var result = Javac.compile(work.resolve("listener"),
                listener("", "org.springframework.context.event.EventListener"),
                List.of(Javac.core(), api.output()), Javac.VERSION);
        assertFalse(result.success());
        assertTrue(result.errors().contains("TL0069"), result.errors());
        assertTrue(result.errors().contains("orders"));
        assertTrue(result.errors().contains("example.payment.Listener#receive"));
        assertTrue(result.errors().contains("requires or optional"));
    }

    @Test
    void ac_evt_02_same_compilation_self_listener_is_not_a_cross_module_subscription() throws Exception {
        var sources = new LinkedHashMap<>(api());
        sources.remove("example/orders/declaration/package-info.java");
        sources.put("example/orders/impl/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="orders", api="example.orders.api")
                package example.orders.impl;
                """);
        sources.put("example/orders/impl/Listener.java", """
                package example.orders.impl;
                public class Listener {
                    @org.springframework.context.event.EventListener
                    public void receive(example.orders.api.Events.Created event) { }
                }
                """);
        sources.put("org/springframework/context/event/EventListener.java", """
                package org.springframework.context.event; public @interface EventListener { }
                """);
        var result = Javac.compile(work.resolve("self"), sources, List.of(Javac.core()), Javac.VERSION);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of(EVENT), result.module("orders").publishes());
        assertTrue(result.module("orders").listens().isEmpty());
    }
}
