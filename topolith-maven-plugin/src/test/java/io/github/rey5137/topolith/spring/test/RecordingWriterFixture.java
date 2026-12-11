package io.github.rey5137.topolith.spring.test;

import java.nio.file.Path;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.mock.env.MockEnvironment;

/** Exercises the actual package-private writer against a Maven-prepared run. */
public final class RecordingWriterFixture {
    private RecordingWriterFixture() { }

    public static void write(Path directory, String id) {
        var environment = new MockEnvironment().withProperty("topolith.test.record-calls", "true")
                .withProperty("topolith.test.record-calls.directory", directory.toString())
                .withProperty("topolith.test.record-calls.run-id", id);
        var recorder = new ModuleCallRecorder(module -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        try (var session = RecordingSession.open()) {
            var hit = new SqlHitEvidence.Key("alpha", "dataSource", "public.orders", "orders",
                    "example.RoundTrip.query", true);
            var recording = recorder.recording(environment);
            recorder.recordSql(environment, hit);
            recorder.recordSql(environment, hit);
            var run = recording.testClass("example.RoundTrip");
            recorder.begin(run, "invocation");
            Observation.createNotStarted("topolith.module.call",
                    () -> {
                        var context = new ModuleCallContext("alpha", Mode.INTERNAL, Runnable.class, "run");
                        context.setCallerModule("_host");
                        return context;
                    }, registry).observe(() -> { });
            recorder.end();
            recording.verify(run);
            recording.verify(recording.testClass("example.Empty"));
        }
    }
}
