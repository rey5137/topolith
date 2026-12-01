package io.github.rey5137.topolith.spring.cloud;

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
        assertEquals(2, hints.reflection().typeHints().count());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "org.springframework.cloud.circuitbreaker.resilience4j",
        "org.springframework.cloud.client.circuitbreaker"
    })
    void ac_aot_10_absent_optional_factories_contribute_no_hints(String hiddenPackage) throws Exception {
        try (FilteredClassLoader loader = new FilteredClassLoader(hiddenPackage)) {
            RuntimeHints hints = hints(loader);

            assertEquals(0, hints.reflection().typeHints().count());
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
