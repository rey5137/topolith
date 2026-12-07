package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.core.io.support.SpringFactoriesLoader;

import static org.junit.jupiter.api.Assertions.assertTrue;

class TopolithEndpointRuntimeHintsTest {
    @Test
    void ac_aot_13_ac_val_19_actuator_payload_and_origin_have_registered_binding_hints() {
        RuntimeHintsRegistrar registrar = SpringFactoriesLoader.forResourceLocation("META-INF/spring/aot.factories")
                .load(RuntimeHintsRegistrar.class).stream()
                .filter(candidate -> candidate.getClass().getName().equals(
                        "io.github.rey5137.topolith.spring.boot.TopolithEndpointRuntimeHints"))
                .findFirst().orElseThrow();
        RuntimeHints hints = new RuntimeHints();
        registrar.registerHints(hints, getClass().getClassLoader());

        for (Class<?> type : List.of(Map.class, List.class, String.class, Boolean.class)) {
            assertTrue(RuntimeHintsPredicates.reflection().onType(type).test(hints), type.getName());
        }
    }
}
