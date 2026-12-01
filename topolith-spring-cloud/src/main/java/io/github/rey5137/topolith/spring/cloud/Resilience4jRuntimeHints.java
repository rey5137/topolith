package io.github.rey5137.topolith.spring.cloud;

import java.util.List;

import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.util.ClassUtils;

/** Circuit-breaker ownership reads and class-presence probes (AC-AOT-10, AC-AOT-15). */
final class Resilience4jRuntimeHints implements RuntimeHintsRegistrar {
    private static final String ABSTRACT_FACTORY =
            "org.springframework.cloud.client.circuitbreaker.AbstractCircuitBreakerFactory";
    private static final String FACTORY =
            "org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory";
    private static final List<String> PROBED_TYPES = List.of(
            TopolithResilienceAutoConfiguration.COMMONS, ABSTRACT_FACTORY, FACTORY);

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        PROBED_TYPES.forEach(name -> hints.reflection().registerTypeIfPresent(classLoader, name));
        if (!ClassUtils.isPresent(ABSTRACT_FACTORY, classLoader) || !ClassUtils.isPresent(FACTORY, classLoader)) {
            return;
        }
        hints.reflection().registerType(TypeReference.of(ABSTRACT_FACTORY), type -> type.withMethod(
                Resilience4jAdapter.CONFIGURATIONS, List.of(), ExecutableMode.INVOKE));
        hints.reflection().registerType(TypeReference.of(FACTORY),
                type -> type.withField(Resilience4jAdapter.CUSTOMIZERS));
    }
}
