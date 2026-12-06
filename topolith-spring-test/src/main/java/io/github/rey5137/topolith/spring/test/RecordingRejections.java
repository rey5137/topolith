package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Field;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.concurrent.ExecutorConfigurationSupport;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ReflectionUtils;

/** Keeps the configured rejection policy and observes the exact queue element a discard-oldest policy removes. */
final class RecordingRejections {
    private static final String SCHEDULED_TASK = "org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler"
            + "$DelegatingRunnableScheduledFuture";

    private RecordingRejections() { }

    static RejectedExecutionHandler handler(ExecutorConfigurationSupport executor, RecordingReflection reflection) {
        var field = reflection.field(ExecutorConfigurationSupport.class, "rejectedExecutionHandler",
                RejectedExecutionHandler.class);
        var decorated = executor instanceof ThreadPoolTaskScheduler
                ? reflection.field(SCHEDULED_TASK, "decoratedRunnable", Runnable.class) : null;
        var handler = (RejectedExecutionHandler) ReflectionUtils.getField(field, executor);
        return handler instanceof Cleanup ? handler : new Cleanup(handler, decorated);
    }

    private static void release(Runnable task, Field decorated) {
        if (task instanceof RecordingExecutors.Task recorded) { recorded.reject(); }
        else if (decorated != null && decorated.getDeclaringClass().isInstance(task)) {
            release((Runnable) ReflectionUtils.getField(decorated, task), decorated);
        }
    }

    private record Cleanup(RejectedExecutionHandler delegate, Field decorated) implements RejectedExecutionHandler {
        @Override public void rejectedExecution(Runnable task, ThreadPoolExecutor pool) {
            boolean retry = delegate.getClass() == ThreadPoolExecutor.DiscardOldestPolicy.class && !pool.isShutdown();
            try {
                // This JDK policy uses only isShutdown, getQueue().poll and execute. Observe poll atomically:
                // comparing queue snapshots can mistake a task taken by a worker for an evicted task.
                delegate.rejectedExecution(task, retry ? new Evictions(pool, decorated) : pool);
            } catch (RuntimeException | Error failure) {
                release(task, decorated);
                throw failure;
            }
            Class<?> policy = delegate.getClass();
            if (!retry && (policy == ThreadPoolExecutor.DiscardPolicy.class
                    || policy == ThreadPoolExecutor.DiscardOldestPolicy.class
                    || policy == ThreadPoolExecutor.CallerRunsPolicy.class)) {
                release(task, decorated);
            }
        }
    }

    private static final class Evictions extends ThreadPoolExecutor {
        private final ThreadPoolExecutor delegate;

        Evictions(ThreadPoolExecutor delegate, Field decorated) {
            super(0, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>() {
                @Override public Runnable poll() {
                    Runnable removed = delegate.getQueue().poll();
                    release(removed, decorated);
                    return removed;
                }
            });
            this.delegate = delegate;
        }

        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public void execute(Runnable task) { delegate.execute(task); }
    }
}
