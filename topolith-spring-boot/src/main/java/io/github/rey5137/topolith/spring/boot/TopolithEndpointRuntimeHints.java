package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;

import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** The actuator returns JDK containers and scalar values rather than module-specific payloads (AC-AOT-13). */
final class TopolithEndpointRuntimeHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(),
                Map.class, List.class, String.class, Boolean.class);
    }
}
