package io.github.rey5137.topolith.spring.test;

import io.github.rey5137.topolith.core.Incubating;
import io.micrometer.context.ContextSnapshot;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.TaskScheduler;

/** Explicit R-TEST-07 boundaries for scheduled work and broker consumers. */
@Incubating
public final class TopolithRecordingActivities {
    private TopolithRecordingActivities() { }

    /** Adapts a privately constructed scheduler; ordinary registrations are autonomous. */
    public static TaskScheduler scheduler(ConfigurableApplicationContext context, TaskScheduler scheduler) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.scheduler(context, scheduler) : scheduler;
    }

    /** Attributes test-controlled scheduling within this bounded scope to the current recorder identity. */
    public static ContextSnapshot.Scope scheduledScope(ConfigurableApplicationContext context) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.scheduledScope(context) : () -> { };
    }

    /** Captures recorder-only correlation now and restores it only during consumer delivery. */
    public static Runnable consumer(ConfigurableApplicationContext context, Runnable delivery) {
        return TopolithRecordingExecutors.runnable(context, delivery);
    }

    /** Positively identifies an uncorrelated broker delivery; unknown work must not use this scope. */
    public static ContextSnapshot.Scope brokerScope(ConfigurableApplicationContext context) {
        return RecordingSupport.enabled(context) ? RecordingAdapters.brokerScope(context) : () -> { };
    }

}
