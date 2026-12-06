package io.github.rey5137.topolith.spring.test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ThreadLocalAccessor;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingExecutorsTest {
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
    private final ObservationRegistry registry = ObservationRegistry.create();
    private final ModuleCallRecorder.Run a = new ModuleCallRecorder.Run("example.A");
    private final ModuleCallRecorder.Run b = new ModuleCallRecorder.Run("example.B");
    @TempDir Path directory;

    ModuleCallRecordingExecutorsTest() { registry.observationConfig().observationHandler(recorder); }

    @AfterEach
    void cleanup() { recorder.end(); }

    static Stream<String> executors() { return Stream.of("pool", "simple", "scheduler"); }

    @ParameterizedTest
    @MethodSource("executors")
    void ac_test_41_execute_submit_and_existing_decorators_capture_each_submission(String kind) throws Exception {
        AtomicInteger decorated = new AtomicInteger();
        try (var managed = managed(kind, decorated)) {
            var executor = (AsyncTaskExecutor) recorder.postProcessBeforeInitialization(managed.executor, "executor");
            assertSame(executor, recorder.postProcessBeforeInitialization(executor, "executor"));
            recorder.begin(a, "first");
            var done = new CompletableFuture<Void>();
            executor.execute(() -> {
                call("alpha", "beta").stop();
                done.complete(null);
            });
            done.get(5, TimeUnit.SECONDS);
            executor.submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            recorder.end();
            recorder.begin(b, "second");
            assertEquals("result", executor.submit(() -> {
                call("alpha", "beta").stop();
                return "result";
            }).get(5, TimeUnit.SECONDS));
            assertTrue(a.audit.await(1000));
            assertTrue(b.audit.await(1000));
            assertEquals(2, a.count());
            assertEquals(1, b.count());
            assertEquals(3, decorated.get());
            assertEquals(0, recorder.contextAudit().eligibleStarts());
        }
    }

    @ParameterizedTest
    @MethodSource("executors")
    void ac_test_41_eleven_descendant_starts_keep_stopped_parent_root(String kind) throws Exception {
        try (var managed = managed(kind, new AtomicInteger())) {
            var executor = (AsyncTaskExecutor) recorder.postProcessBeforeInitialization(managed.executor, "executor");
            recorder.begin(a, "descendants");
            var parent = call("alpha", "beta");
            var release = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            try {
                try (var ignored = parent.openScope()) {
                    for (int i = 0; i < 11; i++) {
                        futures.add(executor.submit(() -> {
                            await(release);
                            assertNull(registry.getCurrentObservation());
                            call("beta", "alpha").stop();
                        }));
                    }
                }
                parent.stop();
                release.countDown();
                for (var future : futures) { future.get(5, TimeUnit.SECONDS); }
                assertTrue(a.audit.await(1000));
                assertEquals(12, a.count());
                assertEquals(0, a.audit.snapshot().linkageGaps());
                assertTrue(a.jsonl().contains("\"largest-per-root\":11"));
                assertTrue(a.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
                assertFalse(a.jsonl().contains("\"root\":1"));
            } finally { release.countDown(); }
        }
    }

    @Test
    void ac_test_41_explicit_executor_and_future_wrappers_capture_and_preserve_results() throws Exception {
        try (var context = context(); var worker = Executors.newSingleThreadExecutor()) {
            Executor adapter = TopolithRecordingExecutors.executor(context, worker);
            assertSame(adapter, TopolithRecordingExecutors.executor(context, adapter));
            recorder.begin(a, "wrappers");
            var parent = call("alpha", "beta");
            Supplier<String> supplier;
            Function<String, String> function;
            Runnable runnable;
            try (var ignored = parent.openScope()) {
                supplier = TopolithRecordingExecutors.supplier(context, () -> {
                    call("beta", "alpha").stop();
                    return "value";
                });
                function = TopolithRecordingExecutors.function(context, value -> {
                    call("beta", "alpha").stop();
                    return value + "!";
                });
                runnable = TopolithRecordingExecutors.runnable(context, () -> call("beta", "alpha").stop());
                CompletableFuture.runAsync(() -> call("beta", "alpha").stop(), adapter).get(5, TimeUnit.SECONDS);
            }
            parent.stop();
            assertEquals("value!", CompletableFuture.supplyAsync(supplier, worker)
                    .thenApplyAsync(function, worker).get(5, TimeUnit.SECONDS));
            CompletableFuture.runAsync(runnable, worker).get(5, TimeUnit.SECONDS);
            assertTrue(a.audit.await(1000));
            assertEquals(5, a.count());
            assertFalse(a.jsonl().contains("\"root\":1"));
            assertEquals(0, a.audit.snapshot().linkageGaps());
            worker.submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            assertEquals(1, recorder.contextAudit().unattributed());
        }
    }

    @Test
    void ac_test_41_private_snapshot_ignores_global_accessors_and_clears_error_scopes() throws Exception {
        var unrelated = new ThreadLocal<String>();
        Object key = new Object();
        ContextRegistry.getInstance().registerThreadLocalAccessor(new ThreadLocalAccessor<String>() {
            @Override public Object key() { return key; }
            @Override public String getValue() { return unrelated.get(); }
            @Override public void setValue(String value) { unrelated.set(value); }
            @Override public void setValue() { unrelated.remove(); }
        });
        try (var context = context(); var worker = Executors.newSingleThreadExecutor()) {
            unrelated.set("host-state");
            recorder.begin(a, "error");
            RuntimeException failure = new IllegalStateException("expected");
            var task = TopolithRecordingExecutors.supplier(context, () -> {
                assertNull(unrelated.get());
                assertNull(registry.getCurrentObservation());
                call("alpha", "beta").stop();
                throw failure;
            });
            var result = CompletableFuture.supplyAsync(task, worker);
            assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> result.get(5, TimeUnit.SECONDS)).getCause());
            worker.submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            assertEquals(1, a.count());
            assertEquals(1, recorder.contextAudit().unattributed());
        } finally {
            unrelated.remove();
            ContextRegistry.getInstance().removeThreadLocalAccessor(key);
        }
    }

    @Test
    void ac_test_41_cancelled_queued_work_and_rejected_work_release_tracking() throws Exception {
        try (var managed = managed("pool", new AtomicInteger()); var context = context()) {
            var executor = (ThreadPoolTaskExecutor) managed.executor;
            recorder.postProcessBeforeInitialization(executor, "executor");
            var release = new CountDownLatch(1);
            recorder.begin(a, "cancel");
            Future<?> blocker = executor.submit(() -> await(release));
            try {
                var queued = executor.submit(() -> call("alpha", "beta").stop());
                assertTrue(queued.cancel(false));
                assertEquals(1, a.audit.snapshot().outstanding());
            } finally { release.countDown(); }
            blocker.get(5, TimeUnit.SECONDS);
            assertTrue(a.audit.await(1000));
            assertEquals(0, a.count());
            executor.shutdown();
            assertThrows(org.springframework.core.task.TaskRejectedException.class,
                    () -> executor.execute(() -> fail("rejected task ran")));
            Executor rejected = TopolithRecordingExecutors.executor(context, task -> {
                throw new java.util.concurrent.RejectedExecutionException("expected");
            });
            assertThrows(java.util.concurrent.RejectedExecutionException.class, () -> rejected.execute(() -> { }));
            assertEquals(0, a.audit.snapshot().outstanding());
        }
    }

    @ParameterizedTest
    @MethodSource("executors")
    void ac_test_41_errors_preserve_exceptions_and_clear_worker_state(String kind) throws Exception {
        try (var managed = managed(kind, new AtomicInteger())) {
            var executor = (AsyncTaskExecutor) recorder.postProcessBeforeInitialization(managed.executor, "executor");
            recorder.begin(a, "error");
            RuntimeException failure = new IllegalStateException("expected");
            var result = executor.submit((java.util.concurrent.Callable<String>) () -> {
                call("alpha", "beta").stop();
                throw failure;
            });
            assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> result.get(5, TimeUnit.SECONDS)).getCause());
            assertTrue(a.audit.await(1000));
            recorder.end();
            if (executor instanceof ThreadPoolTaskExecutor pool) {
                pool.getThreadPoolExecutor().submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            } else if (executor instanceof ThreadPoolTaskScheduler scheduler) {
                scheduler.getScheduledExecutor().submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            } else {
                executor.submit(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, a.count());
            assertEquals(1, recorder.contextAudit().unattributed());
        }
    }

    @ParameterizedTest
    @MethodSource("executors")
    void ac_test_41_running_cancellation_stays_tracked_until_the_task_exits(String kind) throws Exception {
        try (var managed = managed(kind, new AtomicInteger())) {
            var executor = (AsyncTaskExecutor) recorder.postProcessBeforeInitialization(managed.executor, "executor");
            var entered = new CountDownLatch(1);
            var interrupted = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            recorder.begin(a, "runningCancel");
            var task = executor.submit(() -> {
                entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException expected) {
                    interrupted.countDown();
                    await(release);
                }
                call("alpha", "beta").stop();
            });
            try {
                await(entered);
                assertTrue(task.cancel(true));
                await(interrupted);
                assertEquals(1, a.audit.snapshot().outstanding());
            } finally { release.countDown(); }
            assertTrue(a.audit.await(1000));
            assertEquals(1, a.count());
            assertEquals(0, a.audit.snapshot().outstanding());
        }
    }

    @Test
    void ac_test_41_executor_reflection_has_recording_only_native_hints() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var processor = new SpringTestRuntimeHints.RecordingHints();
        assertNull(processor.processAheadOfTime(factory));
        factory.registerBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class.getName(),
                new RootBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class));
        var contribution = processor.processAheadOfTime(factory);
        assertNotNull(contribution);
        var generation = new org.springframework.aot.test.generate.TestGenerationContext(getClass());
        contribution.applyTo(generation,
                mock(org.springframework.beans.factory.aot.BeanFactoryInitializationCode.class));
        for (var type : List.of(ThreadPoolTaskExecutor.class, SimpleAsyncTaskExecutor.class,
                ThreadPoolTaskScheduler.class,
                org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor.class,
                org.springframework.aop.interceptor.AsyncExecutionAspectSupport.class,
                org.springframework.context.event.EventListenerMethodProcessor.class)) {
            var hint = generation.getRuntimeHints().reflection().getTypeHint(type);
            assertNotNull(hint);
            assertTrue(hint.getMemberCategories().contains(
                    org.springframework.aot.hint.MemberCategory.ACCESS_DECLARED_FIELDS));
        }
        var trackingType = org.springframework.aot.hint.TypeReference.of(
                "org.springframework.core.task.SimpleAsyncTaskExecutor$TaskTrackingRunnable");
        var tracking = generation.getRuntimeHints().reflection().getTypeHint(trackingType);
        assertNotNull(tracking);
        assertTrue(tracking.getMemberCategories().contains(
                org.springframework.aot.hint.MemberCategory.ACCESS_DECLARED_FIELDS));
    }

    @Test
    void ac_test_41_raw_common_pool_is_retained_and_fails_verification_with_tl0084() throws Exception {
        var session = RecordingSession.open();
        var recording = recorder.recording(new MockEnvironment()
                .withProperty("topolith.test.record-calls.directory", directory.toString()));
        try {
            recorder.begin(a, "raw");
            CompletableFuture.runAsync(() -> call("alpha", "beta").stop()).get(5, TimeUnit.SECONDS);
            recorder.end();
            var audit = recorder.contextAudit();
            assertEquals(1, audit.eligibleStarts());
            assertEquals(1, audit.unattributed());
            assertEquals(0, audit.autonomous());
            assertTrue(audit.failed());
            assertEquals("missing-token", audit.reasons().getFirst().reason().code());
            assertEquals(TopolithCode.TL0084,
                    assertThrows(TopolithException.class, recording::finish).code());
        } finally { assertThrows(TopolithException.class, session::close); }
    }

    @Test
    void ac_test_41_async_uses_application_executor_and_qualified_executor() {
        runner(true).withUserConfiguration(AsyncHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var active = context.getBean(ModuleCallRecorder.class);
            var run = new ModuleCallRecorder.Run("example.Async");
            active.begin(run, "test");
            try {
                var service = context.getBean(AsyncCalls.class);
                assertEquals("default", service.defaultCall().get(5, TimeUnit.SECONDS));
                assertEquals("qualified", service.qualifiedCall().get(5, TimeUnit.SECONDS));
                assertTrue(run.audit.await(1000));
                assertEquals(2, run.count());
                assertEquals(2, context.getBean(AtomicInteger.class).get());
                assertEquals(0, active.contextAudit().unattributed());
            } finally { active.end(); }
        });
    }

    @Test
    void ac_test_41_private_async_configurer_uses_explicit_executor_adapter() {
        runner(true).withUserConfiguration(PrivateAsyncHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var active = context.getBean(ModuleCallRecorder.class);
            var run = new ModuleCallRecorder.Run("example.PrivateAsync");
            active.begin(run, "test");
            try {
                assertEquals("default", context.getBean(AsyncCalls.class).defaultCall().get(5, TimeUnit.SECONDS));
                assertTrue(run.audit.await(1000));
                assertEquals(1, run.count());
            } finally { active.end(); }
        });
    }

    @Test
    void ac_test_47_off_returns_arguments_unchanged_and_none_module_gains_no_executor() {
        AtomicInteger dormant = new AtomicInteger();
        for (boolean enabled : List.of(false, true)) {
            runner(enabled).withInitializer(context -> {
                var bean = new RootBeanDefinition(Object.class, () -> {
                    dormant.incrementAndGet();
                    return new ThreadPoolTaskExecutor();
                });
                bean.setLazyInit(true);
                ((org.springframework.beans.factory.support.BeanDefinitionRegistry) context.getBeanFactory())
                        .registerBeanDefinition("dormantNoneExecutor", bean);
            }).run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(0, dormant.get());
                assertFalse(context.getBeanFactory().containsSingleton("dormantNoneExecutor"));
                if (enabled) { return; }
                Executor executor = Runnable::run;
                Runnable runnable = () -> { };
                Supplier<String> supplier = () -> "value";
                Function<String, String> function = value -> value;
                var application = context.getSourceApplicationContext();
                assertSame(executor, TopolithRecordingExecutors.executor(application, executor));
                assertSame(runnable, TopolithRecordingExecutors.runnable(application, runnable));
                assertSame(supplier, TopolithRecordingExecutors.supplier(application, supplier));
                assertSame(function, TopolithRecordingExecutors.function(application, function));
                assertFalse(context.containsBean(ModuleCallRecorder.class.getName()));
            });
        }
    }

    private ApplicationContextRunner runner(boolean enabled) {
        return new ApplicationContextRunner().withInitializer(context ->
                new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                        .customizeContext(context, null))
                .withPropertyValues("topolith.test.record-calls=" + enabled)
                .withBean(ObservationRegistry.class, ObservationRegistry::create)
                .withBean(Topology.class, () -> {
                    var topology = mock(Topology.class);
                    when(topology.mode(anyString())).thenReturn(Mode.INTERNAL);
                    return topology;
                });
    }

    private GenericApplicationContext context() {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
        context.refresh();
        return context;
    }

    private Observation call(String caller, String callee) {
        return observation(registry, caller, callee);
    }

    private static Observation observation(ObservationRegistry registry, String caller, String callee) {
        var context = new ModuleCallContext(callee, Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setCallerModule(caller);
        return Observation.createNotStarted("topolith.module.call", () -> context, registry).start();
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private Managed managed(String kind, AtomicInteger decorated) {
        TaskDecorator decorator = task -> () -> { decorated.incrementAndGet(); task.run(); };
        if (kind.equals("simple")) {
            var executor = new SimpleAsyncTaskExecutor();
            executor.setTaskDecorator(decorator);
            return new Managed(executor, executor::close);
        }
        if (kind.equals("scheduler")) {
            var executor = new ThreadPoolTaskScheduler();
            executor.setTaskDecorator(decorator);
            recorder.postProcessBeforeInitialization(executor, "executor");
            executor.initialize();
            return new Managed(executor, executor::shutdown);
        }
        var executor = new ThreadPoolTaskExecutor();
        executor.setTaskDecorator(decorator);
        recorder.postProcessBeforeInitialization(executor, "executor");
        executor.initialize();
        return new Managed(executor, executor::shutdown);
    }

    private record Managed(AsyncTaskExecutor executor, Runnable stop) implements AutoCloseable {
        @Override public void close() { stop.run(); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class AsyncHost {
        @Bean AtomicInteger decorated() { return new AtomicInteger(); }
        @Bean({"applicationTaskExecutor", "taskExecutor"})
        ThreadPoolTaskExecutor applicationTaskExecutor(AtomicInteger decorated) {
            var executor = new ThreadPoolTaskExecutor();
            executor.setTaskDecorator(task -> () -> { decorated.incrementAndGet(); task.run(); });
            return executor;
        }
        @Bean ThreadPoolTaskExecutor selectedExecutor(AtomicInteger decorated) {
            return applicationTaskExecutor(decorated);
        }
        @Bean AsyncCalls calls(ObservationRegistry registry) { return new AsyncCalls(registry); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class PrivateAsyncHost implements AsyncConfigurer {
        private final GenericApplicationContext context;
        PrivateAsyncHost(GenericApplicationContext context) { this.context = context; }
        @Override public Executor getAsyncExecutor() {
            return TopolithRecordingExecutors.executor(context, task -> Thread.ofVirtual().start(task));
        }
        @Bean AsyncCalls calls(ObservationRegistry registry) { return new AsyncCalls(registry); }
    }

    static class AsyncCalls {
        private final ObservationRegistry registry;
        AsyncCalls(ObservationRegistry registry) { this.registry = registry; }
        @Async
        public CompletableFuture<String> defaultCall() {
            observation(registry, "alpha", "beta").stop();
            return CompletableFuture.completedFuture("default");
        }
        @Async("selectedExecutor")
        public CompletableFuture<String> qualifiedCall() {
            observation(registry, "alpha", "beta").stop();
            return CompletableFuture.completedFuture("qualified");
        }
    }
}
