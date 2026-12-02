package io.github.rey5137.topolith.spring.test;

import java.util.Set;

import org.springframework.context.ConfigurableApplicationContext;

/** Shares the test opt-in with the package-private runtime integration fixture. */
public final class EventParitySupport {
    private EventParitySupport() { }

    public static void install(ConfigurableApplicationContext context) {
        ByValue.install(context, Set.of("publisher", "listener"));
    }

    public static void assertUnchanged(ConfigurableApplicationContext context) {
        var failures = context.getBean(ByValueRecorder.class).finish();
        if (!failures.isEmpty()) { throw failures.getFirst(); }
    }
}
