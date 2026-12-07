package io.github.rey5137.topolith.spring.test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingExecutorCompatibilityTest {
    @Test
    void ac_test_41_recording_without_spring_tx_keeps_zero_transaction_counts() throws Exception {
        URL[] urls = Arrays.stream(System.getProperty("surefire.test.class.path").split(java.io.File.pathSeparator))
                .map(Path::of).map(path -> {
                    try { return path.toUri().toURL(); }
                    catch (java.net.MalformedURLException failure) { throw new AssertionError(failure); }
                }).toArray(URL[]::new);
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("org.springframework.transaction.")) { throw new ClassNotFoundException(name); }
                return super.loadClass(name, resolve);
            }
        }) {
            var check = loader.loadClass(RecordingWithoutTransactionsProbe.class.getName()).getDeclaredMethod("check");
            check.setAccessible(true);
            assertDoesNotThrow(() -> check.invoke(null));
        }
    }

    @Test
    void ac_test_41_custom_executor_subtypes_remain_injectable_and_delegate_state() {
        runner(true).withUserConfiguration(SubtypeHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var injected = context.getBean(Injected.class);
            assertEquals("simple", injected.simple.kind());
            injected.simple.setConcurrencyLimit(2);
            assertEquals(2, injected.simple.getConcurrencyLimit());
            var threads = java.util.concurrent.Executors.defaultThreadFactory();
            injected.simple.setThreadFactory(threads);
            assertSame(threads, injected.simple.getThreadFactory());
            assertEquals("scheduler", injected.scheduler.kind());
            injected.scheduler.setPoolSize(2);
            assertEquals(2, injected.scheduler.getScheduledThreadPoolExecutor().getCorePoolSize());
            assertSame(injected.scheduler.getScheduledExecutor(), injected.scheduler.getScheduledThreadPoolExecutor());
        });
    }

    @Test
    void ac_test_41_executor_hooks_have_recording_only_native_hints() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var processor = new SpringTestRuntimeHints.RecordingHints();
        assertNull(processor.processAheadOfTime(factory));
        factory.registerBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class.getName(),
                new org.springframework.beans.factory.support.RootBeanDefinition(
                        TopolithContextCustomizerFactory.RecordingBootstrap.class));
        var generation = new org.springframework.aot.test.generate.TestGenerationContext(getClass());
        processor.processAheadOfTime(factory).applyTo(generation,
                mock(org.springframework.beans.factory.aot.BeanFactoryInitializationCode.class));
        for (var type : List.of(SimpleAsyncTaskExecutor.class, ThreadPoolTaskExecutor.class,
                ThreadPoolTaskScheduler.class,
                org.springframework.scheduling.concurrent.ExecutorConfigurationSupport.class)) {
            var hint = generation.getRuntimeHints().reflection().getTypeHint(type);
            assertNotNull(hint);
            assertTrue(hint.getMemberCategories().contains(
                    org.springframework.aot.hint.MemberCategory.ACCESS_DECLARED_FIELDS));
        }
        assertTrue(generation.getRuntimeHints().reflection().typeHints()
                .noneMatch(hint -> hint.getType().getName().contains("$$SpringCGLIB$$")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_41_async_future_keeps_scheduler_submission_and_suppressing_handler(boolean enabled) {
        runner(enabled).withUserConfiguration(SchedulerAsyncHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var handled = context.getBean(AtomicInteger.class);
            var recorder = enabled ? context.getBean(ModuleCallRecorder.class) : null;
            var run = new ModuleCallRecorder.Run("scheduler-future");
            if (recorder != null) { recorder.begin(run, "failure"); }
            try {
                assertNull(context.getBean(FailingAsync.class).fail().get(5, TimeUnit.SECONDS));
                assertEquals(1, handled.get());
                if (recorder != null) { assertTrue(run.audit.await(1000)); }
            } finally { if (recorder != null) { recorder.end(); } }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"discard-execute", "discard-runnable", "discard-callable",
            "oldest-execute", "oldest-runnable", "oldest-callable"})
    void ac_test_41_discarded_and_evicted_tasks_release_tracking_without_changing_policy(String route)
            throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("discard");
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(route.startsWith("oldest")
                ? new ThreadPoolExecutor.DiscardOldestPolicy() : new ThreadPoolExecutor.DiscardPolicy());
        recorder.postProcessBeforeInitialization(executor, "pool");
        executor.initialize();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var delivered = new AtomicInteger();
        try {
            recorder.begin(run, "submission");
            var blocker = executor.submit(() -> { entered.countDown(); await(release); });
            await(entered);
            var queued = executor.submit(() -> delivered.addAndGet(1));
            switch (route.substring(route.indexOf('-') + 1)) {
                case "execute" -> executor.execute(() -> delivered.addAndGet(10));
                case "runnable" -> executor.submit(() -> { delivered.addAndGet(10); });
                case "callable" -> executor.submit(() -> delivered.addAndGet(10));
                default -> fail(route);
            }
            assertTrue(run.audit.snapshot().outstanding() >= 2);
            release.countDown();
            blocker.get(5, TimeUnit.SECONDS);
            assertTrue(run.audit.await(1000), "discarded work must not cause TL0084");
            assertEquals(route.startsWith("oldest") ? 10 : 1, delivered.get());
            assertEquals(route.startsWith("discard"), queued.isDone());
            assertFalse(run.audit.snapshot().failed());
        } finally { release.countDown(); recorder.end(); executor.shutdown(); }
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

    @Test
    void ac_test_41_custom_rejection_forwarding_keeps_delivery_and_tracking() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("forwarding");
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        var release = new CountDownLatch(1);
        var overflowRelease = new CountDownLatch(1);
        try (var overflow = Executors.newSingleThreadExecutor()) {
            var overflowEntered = new CountDownLatch(1);
            overflow.submit(() -> { overflowEntered.countDown(); await(overflowRelease); });
            await(overflowEntered);
            executor.setRejectedExecutionHandler((task, pool) -> overflow.execute(task));
            recorder.postProcessBeforeInitialization(executor, "pool");
            executor.initialize();
            recorder.begin(run, "submission");
            try {
                var entered = new CountDownLatch(1);
                var first = executor.submit(() -> { entered.countDown(); await(release); });
                await(entered);
                var second = executor.submit(() -> "accepted");
                var forwarded = executor.submit(() -> "forwarded");
                assertEquals(3, run.audit.snapshot().outstanding(), "forwarded work remains tracked until it runs");
                release.countDown();
                first.get(5, TimeUnit.SECONDS);
                assertEquals("accepted", second.get(5, TimeUnit.SECONDS));
                overflowRelease.countDown();
                assertEquals("forwarded", forwarded.get(5, TimeUnit.SECONDS));
                assertTrue(run.audit.await(1000));
            } finally { release.countDown(); overflowRelease.countDown(); recorder.end(); executor.shutdown(); }
        }
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    @Configuration(proxyBeanMethods = false)
    static class SubtypeHost {
        @Bean CustomSimple simple() { return new CustomSimple(); }
        @Bean CustomScheduler scheduler() { return new CustomScheduler(); }
        @Bean Injected injected(CustomSimple simple, CustomScheduler scheduler) {
            return new Injected(simple, scheduler);
        }
    }

    record Injected(CustomSimple simple, CustomScheduler scheduler) { }
    static class CustomSimple extends SimpleAsyncTaskExecutor { public String kind() { return "simple"; } }
    static class CustomScheduler extends ThreadPoolTaskScheduler { public String kind() { return "scheduler"; } }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class SchedulerAsyncHost {
        @Bean AtomicInteger handled() { return new AtomicInteger(); }
        @Bean ThreadPoolTaskScheduler taskExecutor(AtomicInteger handled) {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setErrorHandler(failure -> handled.incrementAndGet());
            return scheduler;
        }
        @Bean FailingAsync failingAsync() { return new FailingAsync(); }
    }

    static class FailingAsync {
        @Async public Future<String> fail() { throw new IllegalStateException("expected async failure"); }
    }
}
