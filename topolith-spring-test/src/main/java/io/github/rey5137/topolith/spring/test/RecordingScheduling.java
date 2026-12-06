package io.github.rey5137.topolith.spring.test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Function;

import io.micrometer.context.ContextSnapshot;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/** Identifies scheduling at registration without creating scheduling infrastructure. */
final class RecordingScheduling implements ApplicationListener<ContextRefreshedEvent>, Ordered {
    private static final ThreadLocal<ModuleCallRecorder> ticking = new ThreadLocal<>();
    private final ConfigurableApplicationContext context;
    private final ModuleCallRecorder recorder;

    private RecordingScheduling(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        this.context = context;
        this.recorder = recorder;
    }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        context.addApplicationListener(new RecordingScheduling(context, recorder));
        recorder.capability("scheduled");
    }

    static Runnable capture(ModuleCallRecorder recorder, Runnable task) {
        if (task instanceof Tick tick && tick.recorder == recorder) { return task; }
        try (var ignored = recorder.scheduling()) { return new Tick(recorder, recorder.capture(), task); }
    }

    @Override public int getOrder() { return HIGHEST_PRECEDENCE; }
    @Override public boolean supportsAsyncExecution() { return false; }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext() != context) { return; }
        var beans = context.getBeanFactory();
        if (!beans.containsSingleton(Configurer.class.getName())) {
            // Register last so equally ordered application configurers keep their scheduler selection.
            beans.registerSingleton(Configurer.class.getName(), new Configurer(recorder));
        }
    }

    private record Configurer(ModuleCallRecorder recorder) implements SchedulingConfigurer, Ordered {
        @Override public int getOrder() { return LOWEST_PRECEDENCE; }

        @Override
        public void configureTasks(ScheduledTaskRegistrar registrar) {
            TaskScheduler scheduler = registrar.getScheduler();
            if (scheduler == null) {
                throw ModuleCallRecorder.unavailable("Recording requires a scheduler for registered scheduled tasks");
            }
            registrar.setTaskScheduler(new Scheduler(recorder, scheduler));
        }
    }

    record Scheduler(ModuleCallRecorder recorder, TaskScheduler delegate) implements TaskScheduler {
        @Override public Clock getClock() { return delegate.getClock(); }

        private ScheduledFuture<?> submit(Runnable task, Function<Runnable, ScheduledFuture<?>> submit) {
            try (var ignored = recorder.scheduling()) { return submit.apply(capture(recorder, task)); }
        }

        @Override public ScheduledFuture<?> schedule(Runnable task, Trigger trigger) {
            return submit(task, tick -> delegate.schedule(tick, trigger));
        }
        @Override public ScheduledFuture<?> schedule(Runnable task, Instant startTime) {
            return submit(task, tick -> delegate.schedule(tick, startTime));
        }
        @Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Instant startTime, Duration period) {
            return submit(task, tick -> delegate.scheduleAtFixedRate(tick, startTime, period));
        }
        @Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Duration period) {
            return submit(task, tick -> delegate.scheduleAtFixedRate(tick, period));
        }
        @Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime, Duration delay) {
            return submit(task, tick -> delegate.scheduleWithFixedDelay(tick, startTime, delay));
        }
        @Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
            return submit(task, tick -> delegate.scheduleWithFixedDelay(tick, delay));
        }
    }

    private record Tick(ModuleCallRecorder recorder, ContextSnapshot snapshot, Runnable delegate)
            implements SchedulingAwareRunnable {
        @Override public String getQualifier() {
            return delegate instanceof SchedulingAwareRunnable aware ? aware.getQualifier() : null;
        }
        @Override public boolean isLongLived() {
            return delegate instanceof SchedulingAwareRunnable aware && aware.isLongLived();
        }
        @Override public void run() {
            ModuleCallRecorder previous = ticking.get();
            ticking.set(recorder);
            try (var ignored = snapshot.setThreadLocals();
                    ContextSnapshot.Scope complete = previous == recorder ? () -> { } : recorder.track(() -> false)) {
                delegate.run();
            } finally {
                if (previous == null) { ticking.remove(); }
                else { ticking.set(previous); }
            }
        }
    }
}
