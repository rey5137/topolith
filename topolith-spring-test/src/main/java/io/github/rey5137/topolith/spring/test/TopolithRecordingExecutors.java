package io.github.rey5137.topolith.spring.test;

import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.context.ConfigurableApplicationContext;

/** Explicit R-TEST-07 adapters for private executors and CompletableFuture continuations. */
@Incubating
public final class TopolithRecordingExecutors {
    private TopolithRecordingExecutors() { }

    /** Captures recorder state separately for each submission, including AsyncConfigurer executors. */
    public static Executor executor(ConfigurableApplicationContext context, Executor executor) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.executor(context, executor) : executor;
    }

    /** Captures the current recorder identity and ancestry for a deferred runnable. */
    public static Runnable runnable(ConfigurableApplicationContext context, Runnable task) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.runnable(context, task) : task;
    }

    /** Captures the current recorder identity and ancestry for a CompletableFuture supplier. */
    public static <T> Supplier<T> supplier(ConfigurableApplicationContext context, Supplier<T> task) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.supplier(context, task) : task;
    }

    /** Captures the current recorder identity and ancestry for a CompletableFuture continuation. */
    public static <T, R> Function<T, R> function(ConfigurableApplicationContext context, Function<T, R> task) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.function(context, task) : task;
    }
}
