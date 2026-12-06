package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Field;
import java.util.concurrent.Executor;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.context.ContextSnapshot;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ExecutorConfigurationSupport;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ReflectionUtils;

/** Recorder-only submission capture; supported beans keep their Spring executor type. */
final class RecordingExecutors {
    private RecordingExecutors() { }

    static Object configure(ModuleCallRecorder recorder, Object bean, String beanName) {
        Class<?> owner = owner(bean);
        if (owner == null) { return bean; }
        recorder.reflection.configure(bean, beanName, () -> {
            var field = recorder.reflection.field(owner, "taskDecorator", TaskDecorator.class);
            var existing = (TaskDecorator) ReflectionUtils.getField(field, bean);
            if (existing instanceof Decorator decorator && decorator.recorder == recorder) { return; }
            if (bean instanceof SimpleAsyncTaskExecutor executor) {
                configureSimple(recorder, executor, existing);
            } else {
                var executor = (ExecutorConfigurationSupport) bean;
                var handler = RecordingRejections.handler(executor, recorder.reflection);
                var decorator = new Decorator(recorder, existing, true);
                if (bean instanceof ThreadPoolTaskExecutor pool) { pool.setTaskDecorator(decorator); }
                else { ((ThreadPoolTaskScheduler) bean).setTaskDecorator(decorator); }
                executor.setRejectedExecutionHandler(handler);
            }
        });
        return bean;
    }

    private static void configureSimple(ModuleCallRecorder recorder, SimpleAsyncTaskExecutor executor,
            TaskDecorator existing) {
        var reflection = recorder.reflection;
        var tracking = reflection.field(SimpleAsyncTaskExecutor.class.getName() + "$TaskTrackingRunnable",
                "task", Runnable.class);
        var virtual = reflection.field(SimpleAsyncTaskExecutor.class, "virtualThreadDelegate", Object.class);
        var rejecting = reflection.field(SimpleAsyncTaskExecutor.class, "rejectTasksWhenLimitReached", boolean.class);
        boolean virtualThreads = ReflectionUtils.getField(virtual, executor) != null;
        boolean canReject = executor.getConcurrencyLimit() == SimpleAsyncTaskExecutor.NO_CONCURRENCY
                || executor.isThrottleActive() && Boolean.TRUE.equals(ReflectionUtils.getField(rejecting, executor));
        // Virtual threads bypass the factory. Only a rejecting throttle needs deferred tracking in that mode.
        executor.setTaskDecorator(new Decorator(recorder, existing, virtualThreads && !canReject));
        if (!virtualThreads) { configureThreadFactory(executor, tracking); }
    }

    private static void configureThreadFactory(SimpleAsyncTaskExecutor executor, Field tracking) {
        var existing = executor.getThreadFactory();
        executor.setThreadFactory(task -> {
            Task captured = simpleTask(task, tracking);
            var thread = existing == null ? executor.createThread(task) : existing.newThread(task);
            // Spring invokes this factory only after the concurrency throttle accepts the task.
            if (thread != null && captured != null) { captured.accepted(); }
            return thread;
        });
    }

    private static Task simpleTask(Runnable task, Field tracking) {
        if (tracking.getDeclaringClass().isInstance(task)) {
            task = (Runnable) ReflectionUtils.getField(tracking, task);
        }
        return task instanceof Task captured ? captured : null;
    }

    private static Class<?> owner(Object bean) {
        if (bean instanceof ThreadPoolTaskExecutor) { return ThreadPoolTaskExecutor.class; }
        if (bean instanceof SimpleAsyncTaskExecutor) { return SimpleAsyncTaskExecutor.class; }
        if (bean instanceof ThreadPoolTaskScheduler) { return ThreadPoolTaskScheduler.class; }
        return null;
    }

    private static boolean scheduledSubmission() {
        // Spring decorates the same future type for schedule, execute and submit. Identify the submitting API.
        return StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> frame.getClassName().equals(ThreadPoolTaskScheduler.class.getName())
                        || frame.getClassName()
                                .equals("org.springframework.scheduling.concurrent.ReschedulingRunnable"))
                .map(StackWalker.StackFrame::getMethodName)
                .filter(name -> name.equals("schedule") || name.equals("execute") || name.equals("submit"))
                .findFirst().map("schedule"::equals).orElse(false));
    }

    private record Decorator(ModuleCallRecorder recorder, TaskDecorator existing,
                             boolean trackAtSubmission) implements TaskDecorator {
        @Override
        public Runnable decorate(Runnable task) {
            if (task instanceof Task captured && captured.recorder == recorder) { return task; }
            var snapshot = recorder.capture();
            Runnable decorated = existing == null ? task : existing.decorate(task);
            if (task instanceof RunnableScheduledFuture<?> future
                    && (future.isPeriodic() || scheduledSubmission())) {
                return RecordingScheduling.capture(recorder, decorated);
            }
            return new Task(recorder, snapshot, decorated, task, trackAtSubmission);
        }
    }

    record Adapter(ModuleCallRecorder recorder, Executor delegate) implements Executor {
        @Override
        public void execute(Runnable command) {
            var task = new Task(recorder, recorder.capture(), command, command);
            try { delegate.execute(task); }
            catch (RuntimeException | Error failure) {
                task.reject();
                throw failure;
            }
        }
    }

    static Executor adapt(ModuleCallRecorder recorder, Executor executor) {
        Class<?> owner = owner(executor);
        if (owner != null && recorder.reflection.configured(executor)) { return executor; }
        if (executor instanceof Adapter adapter && adapter.recorder == recorder
                || executor instanceof AsyncAdapter async && async.recorder == recorder) { return executor; }
        if (executor instanceof AsyncTaskExecutor async) { return new AsyncAdapter(recorder, async); }
        return new Adapter(recorder, executor);
    }

    record AsyncAdapter(ModuleCallRecorder recorder, AsyncTaskExecutor delegate) implements AsyncTaskExecutor {
        @Override public void execute(Runnable command) {
            var task = new Task(recorder, recorder.capture(), command, command);
            try { delegate.execute(task); }
            catch (RuntimeException | Error failure) { task.reject(); throw failure; }
        }
        @Override public void execute(Runnable command, long timeout) {
            var task = new Task(recorder, recorder.capture(), command, command);
            try { delegate.execute(task, timeout); }
            catch (RuntimeException | Error failure) { task.reject(); throw failure; }
        }
        @Override public Future<?> submit(Runnable task) { return RecordingExecutors.submit(recorder, delegate, task); }
        @Override public <T> Future<T> submit(Callable<T> task) {
            return RecordingExecutors.submit(recorder, delegate, task);
        }
        @Override public CompletableFuture<Void> submitCompletable(Runnable command) {
            var task = new Task(recorder, recorder.capture(), command, command);
            try { return task.future(delegate.submitCompletable(task)); }
            catch (RuntimeException | Error failure) { task.reject(); throw failure; }
        }
        @Override public <T> CompletableFuture<T> submitCompletable(Callable<T> command) {
            var task = new Task(recorder, recorder.capture(), () -> { }, null);
            try { return task.future(delegate.submitCompletable(() -> task.call(command))); }
            catch (RuntimeException | Error failure) { task.reject(); throw failure; }
        }
    }

    static Future<?> submit(ModuleCallRecorder recorder, AsyncTaskExecutor executor, Runnable command) {
        var task = new Task(recorder, recorder.capture(), command, command);
        try { return task.future(executor.submit(task)); }
        catch (RuntimeException | Error failure) { task.reject(); throw failure; }
    }

    static <T> Future<T> submit(ModuleCallRecorder recorder, AsyncTaskExecutor executor, Callable<T> command) {
        var task = new Task(recorder, recorder.capture(), () -> { }, null);
        try { return task.future(executor.submit(() -> task.call(command))); }
        catch (RuntimeException | Error failure) { task.reject(); throw failure; }
    }

    static final class Task implements Runnable {
        private final ModuleCallRecorder recorder;
        private final ContextSnapshot snapshot;
        private final Runnable delegate;
        private ContextSnapshot.Scope complete;
        private final AtomicInteger phase = new AtomicInteger();
        private volatile Future<?> future;

        Task(ModuleCallRecorder recorder, ContextSnapshot snapshot, Runnable delegate, Runnable original) {
            this(recorder, snapshot, delegate, original, true);
        }

        private Task(ModuleCallRecorder recorder, ContextSnapshot snapshot, Runnable delegate, Runnable original,
                     boolean trackAtSubmission) {
            this.recorder = recorder;
            this.snapshot = snapshot;
            this.delegate = delegate;
            future = original instanceof Future<?> submitted ? submitted : null;
            if (trackAtSubmission) { accepted(); }
        }

        private synchronized void accepted() {
            if (complete != null || phase.get() == 2) { return; }
            try (var ignored = snapshot.setThreadLocals()) {
                complete = recorder.track(() -> {
                    var submitted = future;
                    return submitted != null && submitted.isCancelled() && phase.compareAndSet(0, 2);
                });
            }
        }

        <T extends Future<?>> T future(T submitted) { future = submitted; return submitted; }

        <T> T call(Callable<T> task) throws Exception {
            accepted();
            if (!phase.compareAndSet(0, 1)) { return null; }
            try (var ignored = snapshot.setThreadLocals()) { return task.call(); }
            finally { phase.set(2); complete.close(); }
        }

        synchronized void reject() {
            if (phase.compareAndSet(0, 2) && complete != null) { complete.close(); }
        }

        @Override
        public void run() {
            // A rejecting virtual-thread throttle exposes acceptance only at task start.
            accepted();
            if (!phase.compareAndSet(0, 1)) { return; }
            try (var ignored = snapshot.setThreadLocals()) { delegate.run(); }
            finally { phase.set(2); complete.close(); }
        }
    }
}
