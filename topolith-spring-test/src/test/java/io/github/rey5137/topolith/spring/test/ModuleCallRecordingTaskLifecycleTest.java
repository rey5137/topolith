package io.github.rey5137.topolith.spring.test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingTaskLifecycleTest {
    @Test
    void ac_test_42_dormant_autonomous_schedules_do_not_block_verification() {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var scheduler = new ThreadPoolTaskScheduler();
        recorder.postProcessBeforeInitialization(scheduler, "scheduler");
        scheduler.initialize();
        try (var context = context(recorder)) {
            var managed = (TaskScheduler) recorder.postProcessBeforeInitialization(scheduler, "scheduler");
            var adapted = TopolithRecordingActivities.scheduler(context, managed);
            var future = adapted.scheduleAtFixedRate(() -> fail("dormant tick ran"),
                    Instant.now().plusSeconds(3600), Duration.ofHours(1));
            try {
                assertEquals(0, recorder.contextAudit().outstanding());
                assertFalse(recorder.contextAudit().failed());
            } finally { future.cancel(false); }
        } finally { scheduler.shutdown(); }
    }

    @Test
    void ac_test_42_managed_scheduler_direct_registrations_are_autonomous_unless_explicit() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        var scheduler = new ThreadPoolTaskScheduler();
        recorder.postProcessBeforeInitialization(scheduler, "scheduler");
        scheduler.initialize();
        var run = new ModuleCallRecorder.Run("direct-scheduling");
        try (var context = context(recorder)) {
            var managed = (TaskScheduler) recorder.postProcessBeforeInitialization(scheduler, "scheduler");
            recorder.begin(run, "registration");
            var autonomous = new CompletableFuture<Void>();
            var periodic = managed.scheduleAtFixedRate(() -> {
                call(registry).stop();
                autonomous.complete(null);
            }, Duration.ofHours(1));
            try { autonomous.get(5, TimeUnit.SECONDS); }
            finally { periodic.cancel(false); }
            assertEquals(0, run.count());
            assertEquals(1, recorder.contextAudit().autonomous());
            try (var ignored = TopolithRecordingActivities.scheduledScope(context)) {
                managed.schedule(() -> call(registry).stop(), Instant.now()).get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, run.count());
            assertTrue(run.audit.await(1000));
            assertFalse(recorder.contextAudit().failed());
        } finally { recorder.end(); scheduler.shutdown(); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_41_simple_executor_concurrency_rejection_releases_submission(boolean virtual) throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        var run = new ModuleCallRecorder.Run("simple-rejection");
        var executor = new SimpleAsyncTaskExecutor();
        executor.setVirtualThreads(virtual);
        executor.setConcurrencyLimit(1);
        executor.setRejectTasksWhenLimitReached(true);
        var decorated = new AtomicInteger();
        executor.setTaskDecorator(task -> { decorated.incrementAndGet(); return task; });
        var release = new CountDownLatch(1);
        try {
            var managed = (SimpleAsyncTaskExecutor) recorder.postProcessBeforeInitialization(executor, "executor");
            assertSame(executor, managed);
            assertSame(managed, recorder.postProcessBeforeInitialization(executor, "executor"));
            recorder.begin(run, "submission");
            var entered = new CountDownLatch(1);
            var blocker = managed.submit(() -> {
                call(registry).stop();
                entered.countDown();
                await(release);
                return Thread.currentThread().isVirtual();
            });
            await(entered);
            assertThrows(TaskRejectedException.class, () -> managed.execute(() -> fail("rejected task ran")));
            assertThrows(TaskRejectedException.class, () -> managed.submit(() -> { fail("rejected task ran"); }));
            assertThrows(TaskRejectedException.class, () -> managed.submit(() -> "rejected"));
            assertEquals(1, run.audit.snapshot().outstanding());
            assertEquals(4, decorated.get());
            release.countDown();
            assertEquals(virtual, blocker.get(5, TimeUnit.SECONDS));
            assertTrue(run.audit.await(1000));
            assertEquals(1, run.count());
            assertEquals(0, recorder.contextAudit().eligibleStarts());
        } finally { release.countDown(); recorder.end(); executor.close(); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_41_simple_executor_tracks_accepted_work_before_task_start(boolean cancel) throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("simple-accepted");
        var release = new CountDownLatch(1);
        var created = new AtomicInteger();
        var thread = new AtomicReference<Thread>();
        var executor = new SimpleAsyncTaskExecutor(task -> {
            created.incrementAndGet();
            var worker = new Thread(() -> { await(release); task.run(); }, "custom-simple-worker");
            thread.set(worker);
            return worker;
        });
        executor.setConcurrencyLimit(1);
        executor.setTaskTerminationTimeout(5000);
        try {
            recorder.postProcessBeforeInitialization(executor, "executor");
            var factory = executor.getThreadFactory();
            recorder.postProcessBeforeInitialization(executor, "executor");
            assertSame(factory, executor.getThreadFactory());
            recorder.begin(run, "submission");
            var result = executor.submit(() -> Thread.currentThread().getName());
            assertEquals(1, created.get());
            assertEquals(1, run.audit.snapshot().outstanding());
            if (cancel) {
                assertTrue(result.cancel(true));
                assertTrue(run.audit.await(1000));
                assertEquals(0, run.audit.snapshot().outstanding());
            }
            release.countDown();
            if (!cancel) { assertEquals("custom-simple-worker", result.get(5, TimeUnit.SECONDS)); }
            assertTrue(run.audit.await(1000));
        } finally {
            release.countDown();
            recorder.end();
            executor.close();
            if (thread.get() != null) {
                thread.get().join(5000);
                assertFalse(thread.get().isAlive());
            }
        }
    }

    @Test
    void ac_test_41_simple_executor_default_thread_settings_survive_decoration() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("simple-thread-settings");
        try (var executor = new SimpleAsyncTaskExecutor("recording-simple-")) {
            executor.setDaemon(true);
            executor.setThreadPriority(Thread.NORM_PRIORITY - 1);
            recorder.postProcessBeforeInitialization(executor, "executor");
            recorder.begin(run, "submission");
            executor.submit(() -> {
                var thread = Thread.currentThread();
                assertTrue(thread.getName().startsWith("recording-simple-"));
                assertTrue(thread.isDaemon());
                assertEquals(Thread.NORM_PRIORITY - 1, thread.getPriority());
            }).get(5, TimeUnit.SECONDS);
            assertTrue(run.audit.await(1000));
        } finally { recorder.end(); }
    }

    @Test
    void ac_test_41_simple_executor_failed_thread_creation_leaves_no_tracked_work() {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("simple-thread-failure");
        var failure = new IllegalStateException("thread creation failed");
        try (var executor = new SimpleAsyncTaskExecutor(task -> { throw failure; })) {
            executor.setConcurrencyLimit(1);
            recorder.postProcessBeforeInitialization(executor, "executor");
            recorder.begin(run, "submission");
            var rejected = assertThrows(TaskRejectedException.class, () -> executor.execute(() -> fail("task ran")));
            assertSame(failure, rejected.getCause());
            assertEquals(0, run.audit.snapshot().outstanding());
        } finally { recorder.end(); }
    }

    @Test
    void ac_test_41_cancellation_poll_cannot_release_a_concurrently_started_task() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("cancel-race");
        var polling = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var firstPoll = new AtomicBoolean(true);
        var future = new FutureTask<Void>(() -> { entered.countDown(); await(finish); }, null) {
            @Override public boolean isCancelled() {
                if (firstPoll.compareAndSet(true, false)) { polling.countDown(); await(resume); }
                return super.isCancelled();
            }
        };
        var submitted = new AtomicReference<Runnable>();
        try (var context = context(recorder); var workers = Executors.newFixedThreadPool(2)) {
            recorder.begin(run, "cancel");
            TopolithRecordingExecutors.executor(context, submitted::set).execute(future);
            var audit = workers.submit(run.audit::snapshot);
            await(polling);
            var running = workers.submit(submitted.get());
            await(entered);
            assertTrue(future.cancel(false));
            resume.countDown();
            assertEquals(1, audit.get(5, TimeUnit.SECONDS).outstanding());
            assertEquals(1, run.audit.snapshot().outstanding());
            finish.countDown();
            running.get(5, TimeUnit.SECONDS);
            assertTrue(run.audit.await(1000));
        } finally { resume.countDown(); finish.countDown(); recorder.end(); }
    }

    @Test
    void ac_test_41_spring_default_async_executor_captures_submission() {
        new ApplicationContextRunner().withInitializer(context ->
                new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                        .customizeContext(context, null))
                .withPropertyValues("topolith.test.record-calls=true")
                .withBean(ObservationRegistry.class, ObservationRegistry::create)
                .withBean(Topology.class, () -> {
                    var topology = mock(Topology.class);
                    when(topology.mode(anyString())).thenReturn(Mode.INTERNAL);
                    return topology;
                }).withUserConfiguration(DefaultAsyncHost.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    var recorder = context.getBean(ModuleCallRecorder.class);
                    var run = new ModuleCallRecorder.Run("default-async");
                    recorder.begin(run, "async");
                    try {
                        context.getBean(DefaultAsyncCalls.class).call().get(5, TimeUnit.SECONDS);
                        assertTrue(run.audit.await(1000));
                        assertEquals(1, run.count());
                        assertFalse(recorder.contextAudit().failed());
                    } finally { recorder.end(); }
                });
    }

    @Test
    void ac_test_47_off_transport_and_public_adapters_do_not_resolve_optional_observation_types() throws Exception {
        URL[] urls = Arrays.stream(System.getProperty("surefire.test.class.path").split(java.io.File.pathSeparator))
                .map(Path::of).map(path -> {
                    try { return path.toUri().toURL(); }
                    catch (java.net.MalformedURLException failure) { throw new AssertionError(failure); }
                }).toArray(URL[]::new);
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("io.micrometer.observation.")) { throw new ClassNotFoundException(name); }
                return super.loadClass(name, resolve);
            }
        }) {
            var probe = loader.loadClass(RecordingOffClasspathProbe.class.getName()).getDeclaredMethod("check");
            probe.setAccessible(true);
            assertDoesNotThrow(() -> probe.invoke(null));
        }
    }

    private static GenericApplicationContext context(ModuleCallRecorder recorder) {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
        context.refresh();
        return context;
    }

    private static Observation call(ObservationRegistry registry) {
        var context = new ModuleCallContext("beta", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setCallerModule("alpha");
        return Observation.createNotStarted("topolith.module.call", () -> context, registry).start();
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class DefaultAsyncHost {
        @Bean DefaultAsyncCalls calls(ObservationRegistry registry) { return new DefaultAsyncCalls(registry); }
    }

    static class DefaultAsyncCalls {
        private final ObservationRegistry registry;
        DefaultAsyncCalls(ObservationRegistry registry) { this.registry = registry; }
        @Async public CompletableFuture<Void> call() {
            ModuleCallRecordingTaskLifecycleTest.call(registry).stop();
            return CompletableFuture.completedFuture(null);
        }
    }
}
