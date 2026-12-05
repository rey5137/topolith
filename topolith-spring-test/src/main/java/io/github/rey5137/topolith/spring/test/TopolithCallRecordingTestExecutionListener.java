package io.github.rey5137.topolith.spring.test;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/** Brackets per-method fixtures and publishes failed tests too (R-TEST-07, D-227). */
final class TopolithCallRecordingTestExecutionListener extends AbstractTestExecutionListener {
    private final Map<Class<?>, Recording> classes = new ConcurrentHashMap<>();

    @Override
    public int getOrder() { return 3500; }

    @Override
    public void beforeTestMethod(TestContext context) {
        ModuleCallRecorder recorder = recorder(context);
        if (recorder == null) { return; }
        Recording recording = classes.computeIfAbsent(context.getTestClass(), testClass -> {
            var file = new ModuleCallEvidenceFile(Path.of("target/topolith/calls"), testClass.getName());
            file.invalidate();
            return new Recording(new ModuleCallRecorder.Run(testClass.getName()), file);
        });
        recorder.begin(recording.run, context.getTestMethod().getName());
    }

    @Override
    public void afterTestMethod(TestContext context) {
        Recording recording = classes.get(context.getTestClass());
        if (recording == null) { return; }
        ModuleCallRecorder recorder = recorder(context);
        if (recorder != null) { recorder.end(); }
        synchronized (recording.run) { recording.file.publish(recording.run.jsonl()); }
    }

    private ModuleCallRecorder recorder(TestContext context) {
        var application = context.getApplicationContext();
        if (!application.getEnvironment().getProperty("topolith.test.record-calls", Boolean.class, false)
                || !org.springframework.util.ClassUtils.isPresent(
                        "io.micrometer.observation.ObservationHandler", application.getClassLoader())
                || !application.containsBean(ModuleCallRecorder.class.getName())) { return null; }
        return application.getBean(ModuleCallRecorder.class.getName(), ModuleCallRecorder.class);
    }

    @Override
    public void afterTestClass(TestContext context) { classes.remove(context.getTestClass()); }

    private record Recording(ModuleCallRecorder.Run run, ModuleCallEvidenceFile file) { }
}
