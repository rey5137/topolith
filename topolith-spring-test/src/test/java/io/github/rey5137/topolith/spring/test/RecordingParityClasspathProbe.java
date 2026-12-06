package io.github.rey5137.topolith.spring.test;

import java.util.List;

/** A separate JVM keeps Tomcat's URL factory out of the calling test's class loader. */
final class RecordingParityClasspathProbe {
    private RecordingParityClasspathProbe() { }

    public static void main(String[] args) throws Exception {
        ModuleCallRecordingParityTest.isolated(List.of("org.springframework.transaction.", "org.springframework.kafka.",
                "org.springframework.amqp.", "org.springframework.modulith.", "reactor.",
                "org.springframework.web.reactive.", "io.micrometer.tracing."),
                ModuleCallRecordingParityTest.class.getName(), "withoutOptionalLibraries");
        System.out.println("Optional classpath parity: PASS");
    }
}
