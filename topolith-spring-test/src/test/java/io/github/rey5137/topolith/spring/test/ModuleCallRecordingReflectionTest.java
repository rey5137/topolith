package io.github.rey5137.topolith.spring.test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.EventListenerMethodProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ExecutorConfigurationSupport;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ReflectionUtils;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingReflectionTest {
    @ParameterizedTest
    @CsvSource({"simple,taskDecorator", "simple,task", "simple,virtualThreadDelegate",
            "simple,rejectTasksWhenLimitReached", "pool,taskDecorator", "pool,rejectedExecutionHandler",
            "scheduler,taskDecorator", "scheduler,rejectedExecutionHandler", "scheduler,decoratedRunnable"})
    void ac_test_41_missing_executor_fields_skip_once_without_changing_delivery_or_rejection(String route,
            String missing) throws Exception {
        var lookups = new AtomicInteger();
        var recorder = recorder(missing, lookups);
        var registry = registry(recorder);
        var run = new ModuleCallRecorder.Run("missing-" + missing);
        var decorated = new AtomicInteger();
        AsyncTaskExecutor executor = executor(route, decorated);
        try (var logs = new Warnings(); var context = context(recorder)) {
            assertSame(executor, assertDoesNotThrow(() ->
                    recorder.postProcessBeforeInitialization(executor, "worker")));
            assertSame(executor, recorder.postProcessBeforeInitialization(executor, "worker"));
            logs.assertOne("worker");
            int setupLookups = lookups.get();
            if (executor instanceof ExecutorConfigurationSupport pool) { pool.initialize(); }
            recorder.begin(run, "delivery");
            executor.submit(() -> call(registry).stop()).get(5, TimeUnit.SECONDS);
            assertEquals(1, decorated.get(), "the original decorator must still run");
            assertEquals(0, run.count());
            assertEquals(1, recorder.contextAudit().unattributed());
            assertTrue(recorder.contextAudit().failed(), "unassigned starts must still fail audit");
            var explicit = TopolithRecordingExecutors.executor(context, executor);
            var delivered = new CompletableFuture<Void>();
            explicit.execute(() -> { call(registry).stop(); delivered.complete(null); });
            delivered.get(5, TimeUnit.SECONDS);
            assertTrue(run.audit.await(1000));
            assertEquals(1, run.count(), "the explicit adapter remains usable after automatic setup is skipped");
            assertEquals(0, run.audit.snapshot().outstanding());
            assertEquals(setupLookups, lookups.get(), "submission must never look up Spring fields");
            close(executor);
            assertThrows(TaskRejectedException.class, () -> executor.execute(() -> fail("rejected task ran")));
            logs.assertOne("worker");
        } finally { recorder.end(); close(executor); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"advisor", "defaultExecutor"})
    void ac_test_41_missing_async_fields_warn_once_and_preserve_async_delivery(String missing) throws Exception {
        var recorder = recorder(missing, new AtomicInteger());
        var registry = registry(recorder);
        var executor = new SimpleAsyncTaskExecutor();
        var run = new ModuleCallRecorder.Run("async-" + missing);
        try (var logs = new Warnings(); var context = context(recorder)) {
            var processor = new AsyncAnnotationBeanPostProcessor();
            processor.setExecutor(executor);
            processor.setBeanFactory(context.getBeanFactory());
            assertSame(processor, assertDoesNotThrow(() ->
                    recorder.postProcessAfterInitialization(processor, "asyncProcessor")));
            recorder.postProcessAfterInitialization(processor, "asyncProcessor");
            logs.assertOne("asyncProcessor");
            var service = (AsyncService) processor.postProcessAfterInitialization(
                    new AsyncService(registry), "service");
            recorder.begin(run, "delivery");
            assertTrue(service.call().get(5, TimeUnit.SECONDS));
            assertEquals(0, run.count());
            assertEquals(1, recorder.contextAudit().unattributed());
            assertTrue(recorder.contextAudit().failed());
            logs.assertOne("asyncProcessor");
        } finally { recorder.end(); executor.close(); }
    }

    @Test
    void ac_test_41_async_default_selection_keeps_skipped_managed_executor_unwrapped() throws Exception {
        var recorder = recorder("taskDecorator", new AtomicInteger());
        var registry = registry(recorder);
        var executor = new SimpleAsyncTaskExecutor();
        var run = new ModuleCallRecorder.Run("skipped-default");
        try (var logs = new Warnings(); var context = context(recorder)) {
            recorder.postProcessBeforeInitialization(executor, "applicationTaskExecutor");
            var processor = new AsyncAnnotationBeanPostProcessor();
            processor.setExecutor(executor);
            processor.setBeanFactory(context.getBeanFactory());
            recorder.postProcessAfterInitialization(processor, "asyncProcessor");
            var service = (AsyncService) processor.postProcessAfterInitialization(
                    new AsyncService(registry), "service");
            recorder.begin(run, "delivery");
            assertTrue(service.call().get(5, TimeUnit.SECONDS));
            assertEquals(0, run.count());
            assertEquals(1, recorder.contextAudit().unattributed());
            assertTrue(recorder.contextAudit().failed());
            logs.assertOne("applicationTaskExecutor");
        } finally { recorder.end(); executor.close(); }
    }

    @Test
    void ac_test_42_missing_listener_field_warns_once_and_preserves_delivery() {
        var recorder = recorder("eventListenerFactories", new AtomicInteger());
        var deliveries = new AtomicInteger();
        try (var logs = new Warnings(); var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(Listener.class, () -> new Listener(deliveries));
            context.refresh();
            assertDoesNotThrow(() -> RecordingTransactionalListeners.install(context, recorder));
            RecordingTransactionalListeners.install(context, recorder);
            String name = context.getBeanNamesForType(EventListenerMethodProcessor.class)[0];
            logs.assertOne(name);
            context.publishEvent("delivery");
            assertEquals(1, deliveries.get());
        }
    }

    private static ModuleCallRecorder recorder(String missing, AtomicInteger lookups) {
        var reflection = new RecordingReflection((owner, name) -> {
            lookups.incrementAndGet();
            return name.equals(missing) ? null : ReflectionUtils.findField(owner, name);
        });
        return new ModuleCallRecorder(id -> Mode.INTERNAL, ModuleCallRecordingReflectionTest.class.getClassLoader(),
                reflection);
    }

    private static AsyncTaskExecutor executor(String route, AtomicInteger decorated) {
        TaskDecorator decorator = task -> { decorated.incrementAndGet(); return task; };
        if (route.equals("simple")) {
            var executor = new SimpleAsyncTaskExecutor();
            // 2, not 1: a finished future can return before the throttle releases its permit, and the next
            // submission would then be rejected; the rejection this test checks comes from close()
            executor.setConcurrencyLimit(2);
            executor.setRejectTasksWhenLimitReached(true);
            executor.setTaskTerminationTimeout(5000);
            executor.setTaskDecorator(decorator);
            return executor;
        }
        if (route.equals("pool")) {
            var executor = new ThreadPoolTaskExecutor();
            executor.setTaskDecorator(decorator);
            return executor;
        }
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setTaskDecorator(decorator);
        return scheduler;
    }

    private static void close(AsyncTaskExecutor executor) {
        if (executor instanceof SimpleAsyncTaskExecutor simple) { simple.close(); }
        else { ((ExecutorConfigurationSupport) executor).shutdown(); }
    }

    private static GenericApplicationContext context(ModuleCallRecorder recorder) {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
        context.refresh();
        return context;
    }

    private static ObservationRegistry registry(ModuleCallRecorder recorder) {
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        return registry;
    }

    private static Observation call(ObservationRegistry registry) {
        var context = new ModuleCallContext("beta", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setCallerModule("alpha");
        return Observation.createNotStarted("topolith.module.call", () -> context, registry).start();
    }

    static class AsyncService {
        private final ObservationRegistry registry;
        AsyncService(ObservationRegistry registry) { this.registry = registry; }
        @Async public CompletableFuture<Boolean> call() {
            ModuleCallRecordingReflectionTest.call(registry).stop();
            return CompletableFuture.completedFuture(true);
        }
    }

    static class Listener {
        private final AtomicInteger deliveries;
        Listener(AtomicInteger deliveries) { this.deliveries = deliveries; }
        @EventListener public void event(String event) { deliveries.incrementAndGet(); }
    }

    private static final class Warnings implements AutoCloseable {
        private final Logger logger = (Logger) LoggerFactory.getLogger(RecordingReflection.class);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        Warnings() { appender.start(); logger.addAppender(appender); }

        void assertOne(String beanName) {
            assertEquals(1, appender.list.size());
            var entry = appender.list.getFirst();
            assertEquals(ch.qos.logback.classic.Level.WARN, entry.getLevel());
            assertTrue(entry.getFormattedMessage().contains(beanName));
            assertTrue(entry.getFormattedMessage().contains("TopolithRecordingExecutors"));
        }

        @Override public void close() { logger.detachAppender(appender); appender.stop(); }
    }
}
