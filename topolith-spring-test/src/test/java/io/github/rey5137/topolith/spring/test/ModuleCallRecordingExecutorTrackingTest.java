package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingExecutorTrackingTest {
    @ParameterizedTest
    @ValueSource(strings = {"simple", "scheduler"})
    void ac_test_41_final_executor_subclasses_start_without_replacement(String kind) {
        for (boolean enabled : List.of(false, true)) {
            AsyncTaskExecutor original = kind.equals("simple") ? new FinalSimple() : new FinalScheduler();
            runner(enabled).withBean("taskExecutor", AsyncTaskExecutor.class, () -> original).run(context -> {
                assertNull(context.getStartupFailure());
                assertSame(original, context.getBean("taskExecutor"));
            });
        }
    }

    @Test
    void ac_test_41_interface_return_type_needs_no_concrete_proxy_at_aot_or_runtime() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        factory.registerBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class.getName(),
                new org.springframework.beans.factory.support.RootBeanDefinition(
                        TopolithContextCustomizerFactory.RecordingBootstrap.class));
        factory.registerBeanDefinition("taskExecutor", new org.springframework.beans.factory.support.RootBeanDefinition(
                AsyncTaskExecutor.class, HiddenSimple::new));
        assertEquals(AsyncTaskExecutor.class, factory.getType("taskExecutor", false));
        var generation = new org.springframework.aot.test.generate.TestGenerationContext(getClass());
        new SpringTestRuntimeHints.RecordingHints().processAheadOfTime(factory).applyTo(generation,
                mock(org.springframework.beans.factory.aot.BeanFactoryInitializationCode.class));
        assertNull(generation.getRuntimeHints().reflection().getTypeHint(HiddenSimple.class));
        runner(true).withUserConfiguration(InterfaceHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(HiddenSimple.class, context.getBean("taskExecutor").getClass(),
                    "an interface return type must not require a concrete proxy unavailable at AOT");
        });
        assertTrue(generation.getRuntimeHints().reflection().typeHints()
                .noneMatch(hint -> hint.getType().getName().contains("$$SpringCGLIB$$")));
    }

    @Test
    void ac_test_41_default_async_silent_discard_releases_its_only_tracking_entry() {
        runner(true).withUserConfiguration(DiscardAsyncHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var recorder = context.getBean(ModuleCallRecorder.class);
            var run = new ModuleCallRecorder.Run("async-discard");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var finished = new CountDownLatch(1);
            var delivered = new AtomicInteger();
            recorder.begin(run, "submission");
            try {
                var service = context.getBean(AsyncWork.class);
                service.run(() -> { entered.countDown(); await(release); });
                await(entered);
                service.run(() -> { delivered.incrementAndGet(); finished.countDown(); });
                service.run(() -> delivered.addAndGet(100));
                release.countDown();
                await(finished);
                assertTrue(run.audit.await(1000), "silent async rejection must not retain an outer tracking entry");
                assertEquals(1, delivered.get());
                assertFalse(run.audit.snapshot().failed());
            } finally { release.countDown(); recorder.end(); }
        });
    }

    @Test
    void ac_test_41_two_discard_oldest_evictions_do_not_redecorate_retries() throws Exception {
        runner(true).withUserConfiguration(OldestHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var recorder = context.getBean(ModuleCallRecorder.class);
            var executor = context.getBean(ThreadPoolTaskExecutor.class);
            var run = new ModuleCallRecorder.Run("double-eviction");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var finished = new CountDownLatch(1);
            var delivered = new AtomicInteger();
            recorder.begin(run, "submission");
            try {
                var blocker = executor.submit(() -> { entered.countDown(); await(release); });
                await(entered);
                executor.execute(() -> delivered.addAndGet(1));
                executor.execute(() -> delivered.addAndGet(10));
                executor.execute(() -> { delivered.addAndGet(100); finished.countDown(); });
                assertEquals(2, run.audit.snapshot().outstanding(), "one entry for each accepted task");
                release.countDown();
                blocker.get(5, TimeUnit.SECONDS);
                await(finished);
                assertTrue(run.audit.await(1000), "both evictions must release their complete tracking entries");
                assertEquals(100, delivered.get());
                assertFalse(run.audit.snapshot().failed());
            } finally { release.countDown(); recorder.end(); }
        });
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_scheduler_decorator_and_tick_share_one_tracking_entry(boolean periodic) {
        runner(true).withBean(ThreadPoolTaskScheduler.class).run(context -> {
            assertNull(context.getStartupFailure());
            var recorder = context.getBean(ModuleCallRecorder.class);
            var scheduler = TopolithRecordingActivities.scheduler(context.getSourceApplicationContext(),
                    context.getBean(ThreadPoolTaskScheduler.class));
            var run = new ModuleCallRecorder.Run("scheduled-entry");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            recorder.begin(run, "registration");
            java.util.concurrent.ScheduledFuture<?> future;
            try (var ignored = TopolithRecordingActivities.scheduledScope(context.getSourceApplicationContext())) {
                Runnable tick = () -> { entered.countDown(); await(release); };
                future = periodic ? scheduler.scheduleAtFixedRate(tick, java.time.Duration.ofHours(1))
                        : scheduler.schedule(tick, java.time.Instant.now());
            }
            try {
                await(entered);
                assertEquals(1, run.audit.snapshot().outstanding(), "the tick must not be tracked twice");
                release.countDown();
                assertTrue(run.audit.await(1000));
            } finally { release.countDown(); future.cancel(false); recorder.end(); }
        });
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    static final class FinalSimple extends SimpleAsyncTaskExecutor { }
    static final class FinalScheduler extends ThreadPoolTaskScheduler { }
    static class HiddenSimple extends SimpleAsyncTaskExecutor { }

    @Configuration(proxyBeanMethods = false)
    static class InterfaceHost {
        @Bean AsyncTaskExecutor taskExecutor() { return new HiddenSimple(); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class DiscardAsyncHost {
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            return pool(new ThreadPoolExecutor.DiscardPolicy());
        }
        @Bean AsyncWork asyncWork() { return new AsyncWork(); }
    }

    static class AsyncWork { @Async public void run(Runnable task) { task.run(); } }

    @Configuration(proxyBeanMethods = false)
    static class OldestHost {
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            return pool(new ThreadPoolExecutor.DiscardOldestPolicy());
        }
    }

    private static ThreadPoolTaskExecutor pool(java.util.concurrent.RejectedExecutionHandler policy) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(policy);
        return executor;
    }
}
