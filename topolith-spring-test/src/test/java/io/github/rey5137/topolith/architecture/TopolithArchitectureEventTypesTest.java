package io.github.rey5137.topolith.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import fixture.architecture.contracts.EntityOrder;
import fixture.architecture.events.EntityListEvent;
import fixture.architecture.events.PageEvent;
import fixture.architecture.events.StreamFieldBase;
import fixture.architecture.events.StreamFieldEvent;
import fixture.architecture.events.UnpublishedPageRecord;
import fixture.architecture.events.ValueEvent;
import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.test.TopolithArchitecture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D-208 (Q-35): the contract-types rule also covers the components of published event types. */
class TopolithArchitectureEventTypesTest {
    private static final String PACKAGE = "fixture.architecture.events";

    private static ModuleDescriptor module(Class<?>... published) {
        return ModuleDescriptor.builder("orders").packageName("fixture.architecture")
                .apiPackages(List.of(PACKAGE))
                .publishes(java.util.Arrays.stream(published).map(Class::getName).toList())
                .apiVersion("1.0.0").build();
    }

    private static JavaClasses classes(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }

    private static void rejects(Class<?> event, String component, String exposed, Class<?>... imported) {
        AssertionError error = assertThrows(AssertionError.class,
                () -> TopolithArchitecture.verify(List.of(module(event)), List.of(), classes(imported)));
        String message = error.getMessage();
        assertTrue(message.contains("event " + event.getName()) && message.contains("module 'orders'")
                && message.contains("component '" + component + "'") && message.contains(exposed), message);
    }

    @Test
    void ac_arch_38_a_page_component_of_a_published_record_fails() {
        rejects(PageEvent.class, "items", "org.springframework.data.domain.Page", PageEvent.class);
    }

    @Test
    void ac_arch_38_an_entity_in_a_component_type_argument_fails() {
        rejects(EntityListEvent.class, "orders", EntityOrder.class.getName(), EntityListEvent.class,
                EntityOrder.class);
    }

    @Test
    void ac_arch_38_an_inherited_field_of_a_final_event_class_is_checked() {
        rejects(StreamFieldEvent.class, "body", "java.io.InputStream", StreamFieldEvent.class,
                StreamFieldBase.class);
    }

    @Test
    void ac_arch_38_a_value_event_with_only_a_static_prohibited_field_passes() {
        assertDoesNotThrow(() -> TopolithArchitecture.verify(List.of(module(ValueEvent.class)), List.of(),
                classes(ValueEvent.class)));
    }

    @Test
    void ac_arch_38_a_record_no_descriptor_publishes_is_not_checked() {
        assertDoesNotThrow(() -> TopolithArchitecture.verify(List.of(module()), List.of(),
                classes(UnpublishedPageRecord.class)));
    }

    @Test
    void ac_arch_38_an_event_published_through_an_api_descriptor_is_checked() {
        ApiDescriptor api = ApiDescriptor.builder("orders").apiPackages(List.of(PACKAGE))
                .publishes(List.of(PageEvent.class.getName())).apiVersion("1.0.0").build();
        AssertionError error = assertThrows(AssertionError.class,
                () -> TopolithArchitecture.verify(List.of(), List.of(api), classes(PageEvent.class)));
        assertTrue(error.getMessage().contains("component 'items'"), error.getMessage());
    }
}
