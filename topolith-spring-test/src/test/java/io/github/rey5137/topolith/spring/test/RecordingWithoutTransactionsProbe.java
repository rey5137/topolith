package io.github.rey5137.topolith.spring.test;

import java.util.List;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Runs recording in an isolated loader that rejects every spring-tx class. */
final class RecordingWithoutTransactionsProbe {
    private RecordingWithoutTransactionsProbe() { }

    static void check() {
        try (var ignored = RecordingSession.open()) { run(); }
    }

    private static void run() {
        new ApplicationContextRunner().withClassLoader(RecordingWithoutTransactionsProbe.class.getClassLoader())
                .withInitializer(context ->
                new TopolithContextCustomizerFactory().createContextCustomizer(
                        RecordingWithoutTransactionsProbe.class, List.of()).customizeContext(context, null))
                .withPropertyValues("topolith.test.record-calls=true")
                .withBean(ObservationRegistry.class, ObservationRegistry::create)
                .withBean(Topology.class, () -> {
                    var topology = mock(Topology.class);
                    when(topology.mode(anyString())).thenReturn(Mode.INTERNAL);
                    return topology;
                }).run(context -> {
                    assertNull(context.getStartupFailure());
                    var recorder = context.getBean(ModuleCallRecorder.class);
                    var run = new ModuleCallRecorder.Run("no-transactions");
                    recorder.begin(run, "call");
                    try {
                        var call = new ModuleCallContext("beta", Mode.INTERNAL,
                                ModuleCallRecorderTest.Contract.class, "read");
                        call.setCallerModule("alpha");
                        Observation.createNotStarted("topolith.module.call", () -> call,
                                context.getBean(ObservationRegistry.class)).observe(() -> { });
                        assertEquals(1, run.count());
                        assertTrue(run.jsonl().contains("\"in-transaction\":0"));
                    } finally { recorder.end(); }
                });
    }
}
