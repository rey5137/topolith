package io.github.rey5137.topolith.spring.test;

import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

import io.micrometer.context.ContextSnapshot;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.TaskScheduler;

/** Loaded only after the dependency-free singleton guard succeeds. */
final class RecordingAdapters {
    private RecordingAdapters() { }

    static Executor executor(ConfigurableApplicationContext context, Executor executor) {
        var recorder = recorder(context);
        if (executor instanceof RecordingExecutors.Adapter adapter && adapter.recorder() == recorder
                || executor instanceof RecordingExecutors.AsyncAdapter async && async.recorder() == recorder) {
            return executor;
        }
        return RecordingExecutors.adapt(recorder, executor);
    }

    static Runnable runnable(ConfigurableApplicationContext context, Runnable task) {
        var snapshot = recorder(context).capture();
        return () -> {
            try (var ignored = snapshot.setThreadLocals()) { task.run(); }
        };
    }

    static <T> Supplier<T> supplier(ConfigurableApplicationContext context, Supplier<T> task) {
        var snapshot = recorder(context).capture();
        return () -> {
            try (var ignored = snapshot.setThreadLocals()) { return task.get(); }
        };
    }

    static <T, R> Function<T, R> function(ConfigurableApplicationContext context, Function<T, R> task) {
        var snapshot = recorder(context).capture();
        return value -> {
            try (var ignored = snapshot.setThreadLocals()) { return task.apply(value); }
        };
    }

    static TaskScheduler scheduler(ConfigurableApplicationContext context, TaskScheduler scheduler) {
        var recorder = recorder(context);
        return scheduler instanceof RecordingScheduling.Scheduler adapter && adapter.recorder() == recorder
                ? scheduler : new RecordingScheduling.Scheduler(recorder, scheduler);
    }

    static ContextSnapshot.Scope scheduledScope(ConfigurableApplicationContext context) {
        return recorder(context).scheduledScope();
    }

    static ContextSnapshot.Scope brokerScope(ConfigurableApplicationContext context) {
        return recorder(context).identify(ModuleCallRecorder.Activity.AUTONOMOUS_BROKER);
    }

    static void exclusiveContext(ConfigurableApplicationContext context) {
        recorder(context).exclusiveContext();
    }

    private static ModuleCallRecorder recorder(ConfigurableApplicationContext context) {
        return context.getBeanFactory().getBean(RecordingSupport.RECORDER, ModuleCallRecorder.class);
    }
}
