package io.github.rey5137.topolith.spring.test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/** Brackets method fixtures, retains failed starts and verifies before releasing class state (D-233). */
final class TopolithCallRecordingTestExecutionListener extends AbstractTestExecutionListener {
    private final Map<Class<?>, Recording> classes = new ConcurrentHashMap<>();
    private final Map<Class<?>, Thread> classThreads = new ConcurrentHashMap<>();

    @Override
    public int getOrder() { return 3500; }

    @Override
    public void beforeTestClass(TestContext context) {
        classThreads.put(context.getTestClass(), Thread.currentThread());
        if (context.hasApplicationContext()) { fixture(context); }
    }

    @Override
    public void prepareTestInstance(TestContext context) { fixture(context); }

    private void fixture(TestContext context) {
        ModuleCallRecorder recorder = recorder(context);
        if (recorder == null) { return; }
        recording(context, recorder);
        recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE);
    }

    private Recording recording(TestContext context, ModuleCallRecorder recorder) {
        var session = recorder.recording(context.getApplicationContext().getEnvironment());
        return classes.computeIfAbsent(context.getTestClass(), testClass ->
                new Recording(session.testClass(testClass.getName()), session));
    }

    @Override
    public void beforeTestMethod(TestContext context) {
        ModuleCallRecorder recorder = recorder(context);
        if (recorder == null) { return; }
        recorder.begin(recording(context, recorder).run, context.getTestMethod().getName());
    }

    @Override
    public void afterTestMethod(TestContext context) {
        Recording recording = classes.get(context.getTestClass());
        if (recording == null) { return; }
        ModuleCallRecorder recorder = recorder(context);
        if (recorder != null) { recorder.end(); }
        // Only the class container thread resumes its fixture scope through @AfterAll.
        // Parallel method workers must leave no fixture marker for another class.
        if (recorder != null && Thread.currentThread() == classThreads.get(context.getTestClass())) {
            recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE);
        }
        recording.session.publishClass(recording.run, "open");
    }

    private ModuleCallRecorder recorder(TestContext context) {
        var application = context.getApplicationContext();
        if (!application.getEnvironment().getProperty("topolith.test.record-calls", Boolean.class, false)
                || !application.containsBean(ModuleCallRecorder.class.getName())) { return null; }
        return application.getBean(ModuleCallRecorder.class.getName(), ModuleCallRecorder.class);
    }

    @Override
    public void afterTestClass(TestContext context) {
        classThreads.remove(context.getTestClass());
        Recording recording = classes.remove(context.getTestClass());
        if (recording == null) { return; }
        ModuleCallRecorder recorder = recorder(context);
        if (recorder != null) { recorder.end(); }
        recording.session.verify(recording.run);
    }

    private record Recording(ModuleCallRecorder.Run run, RecordingSession.Run session) { }
}
