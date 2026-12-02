package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.server.mvc.config.NormalizedOperationMethod;
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.invoke.reflect.DefaultOperationMethod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Built-in classification is by the declaring class's package, which a native image can still answer. */
class ShortcutFiltersBuiltInTest {
    public static Object adopterFilter(String value) {
        return value;
    }

    private static NormalizedOperationMethod operation(Class<?> type, String name) throws Exception {
        var method = java.util.Arrays.stream(type.getMethods()).filter(m -> m.getName().equals(name)).findFirst()
                .orElseThrow();
        return new NormalizedOperationMethod(new DefaultOperationMethod(method), Map.of());
    }

    @Test
    void scg_server_mvc_class_is_built_in_and_an_adopter_class_is_not() throws Exception {
        assertTrue(ShortcutFilters.isBuiltIn(operation(BeforeFilterFunctions.class, "uri")));
        assertFalse(ShortcutFilters.isBuiltIn(operation(ShortcutFiltersBuiltInTest.class, "adopterFilter")));
    }

    @Test
    void an_adopter_overload_next_to_a_built_in_is_ambiguous_by_package() throws Exception {
        var builtIn = operation(BeforeFilterFunctions.class, "uri");
        var adopter = operation(ShortcutFiltersBuiltInTest.class, "adopterFilter");
        var e = assertThrows(IllegalArgumentException.class, () -> ShortcutFilters.select(List.of(builtIn, adopter)));
        assertTrue(e.getMessage().startsWith("ambiguous operations"));
        assertEquals(builtIn, ShortcutFilters.select(List.of(builtIn, builtIn)));
    }
}
