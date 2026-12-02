package io.github.rey5137.topolith.core;

import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.annotation.TopolithEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventDescriptorTest {
    private static final String BASE = "format-version=1\nid=orders\napi-version=1\napi-packages=example.orders.api\n";
    private static final String FIRST = "example.orders.api.Created";
    private static final String SECOND = "example.orders.api.Events$Updated";
    private static final String FOREIGN = "example.payment.api.Paid";

    @TopolithEvent
    record Created(String id) { }

    @Test
    void ac_evt_01_marker_is_public_incubating_runtime_and_type_only() {
        assertTrue(java.lang.reflect.Modifier.isPublic(TopolithEvent.class.getModifiers()));
        assertTrue(TopolithEvent.class.isAnnotationPresent(Incubating.class));
        assertEquals(RetentionPolicy.RUNTIME, TopolithEvent.class.getAnnotation(Retention.class).value());
        assertEquals(Set.of(ElementType.TYPE), Set.of(TopolithEvent.class.getAnnotation(Target.class).value()));
        assertTrue(Created.class.isAnnotationPresent(TopolithEvent.class));
        assertEquals(0, TopolithEvent.class.getDeclaredMethods().length);
    }

    @Test
    void ac_evt_02_event_metadata_round_trips_for_both_descriptor_kinds() throws Exception {
        ModuleDescriptor module = module().publishes(List.of(SECOND, FIRST)).listens(List.of(FOREIGN)).build();
        assertEquals(List.of(FIRST, SECOND), List.copyOf(module.publishes()));
        assertEquals(Set.of(FOREIGN), module.listens());
        assertThrows(UnsupportedOperationException.class, () -> module.publishes().add(FOREIGN));
        assertThrows(UnsupportedOperationException.class, () -> module.listens().clear());
        StringWriter out = new StringWriter();
        Descriptors.write(module, out);
        assertTrue(out.toString().contains("publishes=" + FIRST + "," + SECOND + "\n"));
        assertTrue(out.toString().contains("listens=" + FOREIGN + "\n"));
        ModuleDescriptor parsed = Descriptors.parseModule("orders.properties", input(out.toString()));
        assertEquals(module, parsed);
        assertEquals(module.hashCode(), parsed.hashCode());
        assertNotEquals(module, module().publishes(List.of(FIRST)).listens(List.of(FOREIGN)).build());
        assertNotEquals(module, module().publishes(List.of(SECOND, FIRST)).build());

        ApiDescriptor api = module.api();
        out = new StringWriter();
        Descriptors.write(api, out);
        ApiDescriptor parsedApi = Descriptors.parseApi("orders.properties", input(out.toString()));
        assertEquals(api, parsedApi);
        assertEquals(api.hashCode(), parsedApi.hashCode());
        assertEquals(Set.of(FIRST, SECOND), parsedApi.publishes());
        assertEquals(Set.of(FOREIGN), parsedApi.listens());
        assertThrows(UnsupportedOperationException.class, () -> parsedApi.publishes().clear());
        assertThrows(UnsupportedOperationException.class, () -> parsedApi.listens().add(FIRST));
        assertNotEquals(api, api().publishes(List.of(FIRST)).listens(List.of(FOREIGN)).build());
        assertNotEquals(api, api().publishes(List.of(SECOND, FIRST)).build());
    }

    @Test
    void ac_evt_02_absent_and_empty_event_fields_mean_none() throws Exception {
        for (String suffix : List.of("", "publishes=\nlistens=\n")) {
            ApiDescriptor api = Descriptors.parseApi("orders.properties", input(BASE + suffix));
            ModuleDescriptor module = Descriptors.parseModule("orders.properties",
                    input(BASE + "package=example.orders\n" + suffix));
            assertEquals(api().build(), api);
            assertEquals(module().build(), module);
            assertTrue(api.publishes().isEmpty() && api.listens().isEmpty());
            assertTrue(module.publishes().isEmpty() && module.listens().isEmpty());
            StringWriter out = new StringWriter();
            Descriptors.write(api, out);
            assertFalse(out.toString().contains("publishes="));
            assertFalse(out.toString().contains("listens="));
            out = new StringWriter();
            Descriptors.write(module, out);
            assertFalse(out.toString().contains("publishes="));
            assertFalse(out.toString().contains("listens="));
        }
        ModuleDescriptor listenerOnly = ModuleDescriptor.builder("orders").packageName("example.orders")
                .apiVersion("1").listens(List.of(FOREIGN)).build();
        StringWriter out = new StringWriter();
        Descriptors.write(listenerOnly, out);
        assertEquals(listenerOnly, Descriptors.parseModule("orders.properties", input(out.toString())));
    }

    @Test
    void ac_evt_02_event_lists_trim_entries_and_drop_blanks() {
        ApiDescriptor api = Descriptors.parseApi("orders.properties",
                input(BASE + "publishes= , " + SECOND + ", , " + FIRST + " ,\nlistens= , " + FOREIGN + ",\n"));
        assertEquals(Set.of(FIRST, SECOND), api.publishes());
        assertEquals(Set.of(FOREIGN), api.listens());
    }

    @Test
    void ac_evt_02_strict_format_rejects_invalid_duplicate_and_unknown_event_fields() {
        for (String suffix : List.of("publishes=" + FIRST + "," + FIRST + "\n",
                "listens=" + FOREIGN + "," + FOREIGN + "\n", "publishes=NoPackage\n", "listens=bad-name.Type\n",
                "publishes=" + FOREIGN + "\n", "publishes=example.orders.api.sub.Created\n",
                "publishes=" + FIRST + "\npublishes=" + SECOND + "\n", "listens=\nlistens=\n",
                "publish=" + FIRST + "\n")) {
            assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                    () -> Descriptors.parseApi("orders.properties", input(BASE + suffix)), suffix).code());
            assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                    () -> Descriptors.parseModule("orders.properties",
                            input(BASE + "package=example.orders\n" + suffix)), suffix).code());
        }
        assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                () -> api().publishes(List.of(FIRST, FIRST)).build()).code());
        assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                () -> api().listens(List.of(FOREIGN, FOREIGN)).build()).code());
        assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                () -> module().publishes(List.of(FOREIGN)).build()).code());
        assertEquals(TopolithCode.TL0013, assertThrows(TopolithException.class,
                () -> module().listens(List.of("NoPackage")).build()).code());
    }

    private static ModuleDescriptor.Builder module() {
        return ModuleDescriptor.builder("orders").packageName("example.orders")
                .apiPackages(List.of("example.orders.api")).apiVersion("1");
    }

    private static ApiDescriptor.Builder api() {
        return ApiDescriptor.builder("orders").apiPackages(List.of("example.orders.api")).apiVersion("1");
    }

    private static ByteArrayInputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
