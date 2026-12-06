package io.github.rey5137.topolith.spring.test;

import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertSame;

/** Loaded without observation dependencies, independently of the test runner's class loader. */
final class RecordingOffClasspathProbe {
    private RecordingOffClasspathProbe() { }

    static void check() {
        try (var context = new GenericApplicationContext()) {
            context.registerBean(InMemoryEventTransport.class, () -> new InMemoryEventTransport(new JsonMapper()));
            context.refresh();
            context.getBean(InMemoryEventTransport.class);
            Runnable task = () -> { };
            Executor executor = Runnable::run;
            Supplier<String> supplier = () -> "value";
            Function<String, String> function = Function.identity();
            var scheduler = new ThreadPoolTaskScheduler();
            assertSame(executor, TopolithRecordingExecutors.executor(context, executor));
            assertSame(task, TopolithRecordingExecutors.runnable(context, task));
            assertSame(supplier, TopolithRecordingExecutors.supplier(context, supplier));
            assertSame(function, TopolithRecordingExecutors.function(context, function));
            assertSame(scheduler, TopolithRecordingActivities.scheduler(context, scheduler));
            assertSame(task, TopolithRecordingActivities.consumer(context, task));
            TopolithRecordingActivities.exclusiveContext(context);
            try (var ignored = TopolithRecordingActivities.scheduledScope(context)) { task.run(); }
            try (var ignored = TopolithRecordingActivities.brokerScope(context)) { task.run(); }
        }
    }
}
