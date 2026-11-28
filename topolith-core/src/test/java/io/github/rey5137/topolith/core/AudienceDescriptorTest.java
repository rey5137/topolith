package io.github.rey5137.topolith.core;

import io.github.rey5137.topolith.contract.Audience;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudienceDescriptorTest {
    @Test
    void ac_aud_01_annotation_has_runtime_retention_and_declared_targets() {
        assertEquals(RetentionPolicy.RUNTIME, Audience.class.getAnnotation(Retention.class).value());
        assertEquals(Set.of(ElementType.METHOD, ElementType.TYPE, ElementType.PACKAGE),
                Set.of(Audience.class.getAnnotation(Target.class).value()));
        assertEquals("io.github.rey5137.topolith.contract.Audience.name", Audience.REQUEST_ATTRIBUTE);
    }

    @Test
    void ac_aud_24_audiences_round_trip_as_an_immutable_sorted_set() throws Exception {
        ModuleDescriptor module = ModuleDescriptor.builder("orders").packageName("example.orders")
                .apiVersion("1").audiences(List.of("web", "mobile-2")).build();
        assertEquals(List.of("mobile-2", "web"), List.copyOf(module.audiences()));
        assertThrows(UnsupportedOperationException.class, () -> module.audiences().add("other"));
        StringWriter out = new StringWriter();
        Descriptors.write(module, out);
        assertTrue(out.toString().contains("audiences=mobile-2,web\n"));
        ModuleDescriptor parsed = Descriptors.parseModule("orders.properties",
                new ByteArrayInputStream(out.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(module, parsed);
        assertEquals(module.hashCode(), parsed.hashCode());
        assertNotEquals(module, ModuleDescriptor.builder("orders").packageName("example.orders")
                .apiVersion("1").build());
    }

    @Test
    void ac_aud_24_empty_audiences_are_omitted() throws Exception {
        ModuleDescriptor module = ModuleDescriptor.builder("orders").packageName("example.orders")
                .apiVersion("1").build();
        StringWriter out = new StringWriter();
        Descriptors.write(module, out);
        assertTrue(!out.toString().contains("audiences="));
        assertEquals(module, Descriptors.parseModule("orders.properties",
                new ByteArrayInputStream(out.toString().getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void ac_aud_24_invalid_and_duplicate_audience_names_are_rejected() {
        for (String name : List.of("Web", "1web", "web--app", "web-", "a".repeat(64))) {
            TopolithException failure = assertThrows(TopolithException.class, () -> ModuleDescriptor.builder("orders")
                    .packageName("example.orders").apiVersion("1").audiences(List.of(name)).build());
            assertEquals(TopolithCode.TL0013, failure.code());
        }
        TopolithException duplicate = assertThrows(TopolithException.class, () -> ModuleDescriptor.builder("orders")
                .packageName("example.orders").apiVersion("1").audiences(List.of("web", "web")).build());
        assertEquals(TopolithCode.TL0013, duplicate.code());
        String descriptor = "format-version=1\nid=orders\npackage=example.orders\napi-version=1\naudiences=Web\n";
        TopolithException parsed = assertThrows(TopolithException.class, () -> Descriptors.parseModule(
                "orders.properties", new ByteArrayInputStream(descriptor.getBytes(StandardCharsets.UTF_8))));
        assertEquals(TopolithCode.TL0013, parsed.code());
    }
}
