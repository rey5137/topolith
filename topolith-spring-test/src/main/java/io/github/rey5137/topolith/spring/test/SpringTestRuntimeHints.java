package io.github.rey5137.topolith.spring.test;

import java.util.List;

import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Keeps fixed classpath probes visible to native images without retaining optional members. */
class SpringTestRuntimeHints implements RuntimeHintsRegistrar {
    private static final List<String> PROBED_TYPES = List.of(
            "io.micrometer.context.ContextSnapshotFactory",
            "org.junit.platform.launcher.LauncherSession",
            "tools.jackson.databind.json.JsonMapper",
            "io.micrometer.observation.ObservationHandler",
            "io.micrometer.observation.ObservationRegistry",
            "org.mockito.MockingDetails",
            "org.mockito.Mockito",
            "org.springframework.http.HttpStatus",
            "org.springframework.transaction.support.TransactionSynchronizationManager",
            "org.springframework.web.bind.annotation.ResponseStatus",
            "org.springframework.web.client.RestClient");

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        PROBED_TYPES.forEach(name -> hints.reflection().registerTypeIfPresent(classLoader, name));
    }
}
