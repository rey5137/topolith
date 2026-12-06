package io.github.rey5137.topolith.spring.test;

import org.springframework.context.ConfigurableApplicationContext;

/** Safe to load without any optional recording dependencies. */
final class RecordingSupport {
    static final String RECORDER = "io.github.rey5137.topolith.spring.test.ModuleCallRecorder";

    private RecordingSupport() { }

    static boolean enabled(ConfigurableApplicationContext context) {
        return context.getBeanFactory().containsSingleton(RECORDER);
    }
}
