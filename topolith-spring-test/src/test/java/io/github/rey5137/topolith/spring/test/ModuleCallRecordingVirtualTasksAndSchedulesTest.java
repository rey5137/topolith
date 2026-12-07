package io.github.rey5137.topolith.spring.test;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingVirtualTasksAndSchedulesTest {
    @Test
    void ac_test_41_virtual_zero_concurrency_rejection_leaves_no_outstanding_work() {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var run = new ModuleCallRecorder.Run("virtual-zero-concurrency");
        var executor = new SimpleAsyncTaskExecutor();
        executor.setVirtualThreads(true);
        executor.setConcurrencyLimit(SimpleAsyncTaskExecutor.NO_CONCURRENCY);
        recorder.postProcessBeforeInitialization(executor, "applicationTaskExecutor");
        recorder.begin(run, "rejection");
        try {
            assertThrows(TaskRejectedException.class, () -> executor.execute(() -> fail("rejected task ran")));
            assertEquals(0, run.audit.snapshot().outstanding());
            assertEquals(0, recorder.contextAudit().outstanding());
            assertFalse(run.audit.snapshot().failed());
        } finally {
            recorder.end();
            executor.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_trigger_resubmissions_remain_scheduled(boolean explicit) throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = registry(recorder);
        var run = new ModuleCallRecorder.Run("trigger-resubmissions");
        var scheduler = new ThreadPoolTaskScheduler();
        recorder.postProcessBeforeInitialization(scheduler, "scheduler");
        scheduler.initialize();
        recorder.begin(run, "registration");
        try {
            var firings = new AtomicInteger();
            var ticks = new AtomicInteger();
            var secondTick = new CompletableFuture<Void>();
            Future<?> future;
            try (ContextSnapshot.Scope ignored = explicit ? recorder.scheduledScope() : () -> { }) {
                future = scheduler.schedule(() -> {
                    call(registry).stop();
                    if (ticks.incrementAndGet() == 2) { secondTick.complete(null); }
                }, context -> Instant.now().plusSeconds(firings.incrementAndGet() <= 2 ? 0 : 3600));
            }
            try {
                secondTick.get(5, TimeUnit.SECONDS);
                // The single worker finishes rescheduling before it can execute this barrier.
                scheduler.submit(() -> { }).get(5, TimeUnit.SECONDS);
                assertTrue(run.audit.await(1000), "dormant trigger firings must not block verification");
                assertEquals(3, firings.get());
                assertEquals(0, run.audit.snapshot().outstanding());
                assertEquals(0, recorder.contextAudit().outstanding());
                assertEquals(explicit ? 2 : 0, run.count());
                assertEquals(explicit ? 0 : 2, recorder.contextAudit().autonomous());
                assertFalse(run.audit.snapshot().failed());
                assertFalse(recorder.contextAudit().failed());
            } finally { future.cancel(false); }
        } finally {
            recorder.end();
            scheduler.shutdown();
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false,false", "false,true,false", "true,false,false",
            "false,false,true", "false,true,true", "true,false,true"})
    void ac_test_41_accepted_virtual_tasks_are_outstanding_before_start(
            boolean throttle, boolean reject, boolean cancel) throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = registry(recorder);
        var run = new ModuleCallRecorder.Run("virtual-acceptance");
        var executor = new DeferredVirtualExecutor();
        executor.setVirtualThreads(true);
        if (throttle) { executor.setConcurrencyLimit(1); }
        executor.setRejectTasksWhenLimitReached(reject);
        recorder.postProcessBeforeInitialization(executor, "applicationTaskExecutor");
        try {
            recorder.begin(run, "accepted");
            Future<Boolean> future = executor.submit(() -> {
                call(registry).stop();
                return Thread.currentThread().isVirtual();
            });
            assertEquals(1, run.audit.snapshot().outstanding(), "accepted work must be visible before it starts");
            if (cancel) {
                assertTrue(future.cancel(true));
                assertTrue(run.audit.await(1000));
                assertEquals(0, run.audit.snapshot().outstanding());
            }
            executor.start();
            if (!cancel) { assertTrue(future.get(5, TimeUnit.SECONDS)); }
            assertTrue(run.audit.await(1000));
            assertEquals(cancel ? 0 : 1, run.count());
            assertFalse(run.audit.snapshot().failed());
        } finally {
            recorder.end();
            executor.start();
            executor.close();
        }
    }

    @ParameterizedTest
    @CsvSource({"instant,false", "instant,true", "trigger,false", "trigger,true"})
    void ac_test_42_direct_one_shot_and_trigger_registrations_are_scheduled(String route, boolean explicit)
            throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = registry(recorder);
        var run = new ModuleCallRecorder.Run("direct-" + route);
        var scheduler = new ThreadPoolTaskScheduler();
        recorder.postProcessBeforeInitialization(scheduler, "scheduler");
        scheduler.initialize();
        recorder.begin(run, "registration");
        try {
            try (ContextSnapshot.Scope ignored = explicit ? recorder.scheduledScope() : () -> { }) {
                var dormant = schedule(scheduler, route, () -> fail("dormant task ran"),
                        Instant.now().plusSeconds(3600));
                try {
                    assertEquals(0, run.audit.snapshot().outstanding(),
                            "dormant registrations are not outstanding work");
                    assertEquals(0, recorder.contextAudit().outstanding());
                } finally { dormant.cancel(false); }
                var tick = new CompletableFuture<Void>();
                var future = schedule(scheduler, route, () -> {
                    call(registry).stop();
                    tick.complete(null);
                }, Instant.now());
                try { tick.get(5, TimeUnit.SECONDS); }
                finally { future.cancel(false); }
            }
            assertTrue(run.audit.await(1000));
            assertEquals(explicit ? 1 : 0, run.count());
            assertEquals(explicit ? 0 : 1, recorder.contextAudit().unattributed());
            assertEquals(explicit ? 0 : 1, recorder.contextAudit().autonomous());
            assertFalse(run.audit.snapshot().failed());
            assertFalse(recorder.contextAudit().failed());
        } finally {
            recorder.end();
            scheduler.shutdown();
        }
    }

    private static java.util.concurrent.ScheduledFuture<?> schedule(ThreadPoolTaskScheduler scheduler,
            String route, Runnable task, Instant when) {
        if (route.equals("instant")) { return scheduler.schedule(task, when); }
        Trigger trigger = context -> context.lastCompletion() == null ? when : null;
        return scheduler.schedule(task, trigger);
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

    private static final class DeferredVirtualExecutor extends SimpleAsyncTaskExecutor {
        private final AtomicReference<Runnable> accepted = new AtomicReference<>();

        @Override protected void doExecute(Runnable task) { assertTrue(accepted.compareAndSet(null, task)); }

        void start() {
            Runnable task = accepted.getAndSet(null);
            if (task != null) { super.doExecute(task); }
        }
    }
}
