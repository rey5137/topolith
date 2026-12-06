package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.TestContext;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingListenerTest {
    @TempDir Path root;

    @Test
    void ac_test_45_method_worker_clears_fixture_identity_before_cached_context_reuse() throws Exception {
        var session = RecordingSession.open();
        try (var context = new GenericApplicationContext()) {
            context.setEnvironment(new MockEnvironment().withProperty("topolith.test.record-calls", "true")
                    .withProperty("topolith.test.record-calls.directory", root.toString()));
            var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
            context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
            context.refresh();
            var registry = ObservationRegistry.create();
            registry.observationConfig().observationHandler(recorder);
            TestContext test = (TestContext) Proxy.newProxyInstance(TestContext.class.getClassLoader(),
                    new Class<?>[] {TestContext.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getApplicationContext" -> context;
                        case "getTestClass" -> getClass();
                        case "getTestMethod" -> getClass().getDeclaredMethod("testMethod");
                        case "hasApplicationContext" -> true;
                        default -> throw new AssertionError(method.getName());
                    });
            var listener = new TopolithCallRecordingTestExecutionListener();
            listener.beforeTestClass(test);
            try (var worker = Executors.newSingleThreadExecutor()) {
                worker.submit(() -> {
                    listener.prepareTestInstance(test);
                    listener.beforeTestMethod(test);
                    listener.afterTestMethod(test);
                    Observation.createNotStarted("topolith.module.call", () -> {
                        var call = new ModuleCallContext("alpha", Mode.INTERNAL, Runnable.class, "run");
                        call.setCallerModule("_host");
                        return call;
                    }, registry).start().stop();
                }).get(2, TimeUnit.SECONDS);
            }
            assertEquals(1, recorder.contextAudit().unattributed());
            assertEquals(0, recorder.contextAudit().fixture());
            assertEquals("missing-token", recorder.contextAudit().reasons().getFirst().reason().code());
            listener.afterTestClass(test);
        } finally {
            assertEquals(TopolithCode.TL0084, assertThrows(TopolithException.class, session::close).code());
        }
    }

    void testMethod() { }
}
