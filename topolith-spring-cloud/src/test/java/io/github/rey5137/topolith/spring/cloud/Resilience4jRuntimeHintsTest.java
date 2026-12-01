package io.github.rey5137.topolith.spring.cloud;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.client.circuitbreaker.AbstractCircuitBreakerFactory;
import org.springframework.core.io.support.SpringFactoriesLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Resilience4jRuntimeHintsTest {
    @Test
    void ac_aot_10_registered_registrar_hints_the_two_members_read_by_the_adapter() {
        RuntimeHints hints = hints(getClass().getClassLoader());

        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(AbstractCircuitBreakerFactory.class,
                Resilience4jAdapter.CONFIGURATIONS).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onFieldAccess(Resilience4JCircuitBreakerFactory.class,
                Resilience4jAdapter.CUSTOMIZERS).test(hints));
        assertEquals(3, hints.reflection().typeHints().count());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "org.springframework.cloud.circuitbreaker.resilience4j",
        "org.springframework.cloud.client.circuitbreaker"
    })
    void ac_aot_10_absent_optional_factories_contribute_only_present_type_hints(String hiddenPackage)
            throws Exception {
        try (FilteredClassLoader loader = new FilteredClassLoader(hiddenPackage)) {
            RuntimeHints hints = hints(loader);

            List<String> expected = hiddenPackage.equals("org.springframework.cloud.circuitbreaker.resilience4j")
                    ? List.of("org.springframework.cloud.client.circuitbreaker.AbstractCircuitBreakerFactory",
                            "org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory")
                    : List.of(
                            "org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory");
            assertEquals(expected,
                    hints.reflection().typeHints().map(type -> type.getType().getName()).sorted().toList());
            hints.reflection().typeHints().forEach(type -> {
                assertEquals(0, type.fields().count());
                assertEquals(0, type.methods().count());
                assertEquals(0, type.constructors().count());
                assertTrue(type.getMemberCategories().isEmpty());
            });
            assertEquals(0, hints.proxies().jdkProxyHints().count());
            assertEquals(0, hints.resources().resourcePatternHints().count());
        }
    }

    private RuntimeHints hints(ClassLoader loader) {
        RuntimeHintsRegistrar registrar = SpringFactoriesLoader
                .forResourceLocation("META-INF/spring/aot.factories", loader).load(RuntimeHintsRegistrar.class).stream()
                .filter(candidate -> candidate.getClass().getName().equals(
                        "io.github.rey5137.topolith.spring.cloud.Resilience4jRuntimeHints"))
                .findFirst().orElseThrow();
        RuntimeHints hints = new RuntimeHints();
        registrar.registerHints(hints, loader);
        return hints;
    }
}
