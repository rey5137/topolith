package io.github.rey5137.topolith.spring.test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.rey5137.topolith.core.Incubating;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.springframework.core.env.StandardEnvironment;

/** Keeps late recording work visible until the participating launcher session closes. */
@Incubating
public final class TopolithRecordingLauncherSessionListener implements LauncherSessionListener {
    private final Map<LauncherSession, RecordingSession> sessions = new ConcurrentHashMap<>();

    @Override
    public void launcherSessionOpened(LauncherSession session) {
        RecordingSession recording = RecordingSession.open();
        sessions.put(session, recording);
        session.getLauncher().registerTestExecutionListeners(new TestExecutionListener() {
            @Override
            public void testPlanExecutionStarted(TestPlan testPlan) {
                // Discovery may run in Maven itself; only the executing launcher owns a participant.
                if (Boolean.getBoolean("topolith.test.record-calls")) {
                    recording.attach(new StandardEnvironment(), null);
                }
            }

            @Override
            public void executionSkipped(TestIdentifier test, String reason) { publish(test); }

            @Override
            public void executionFinished(TestIdentifier test,
                    org.junit.platform.engine.TestExecutionResult result) { publish(test); }

            private void publish(TestIdentifier test) {
                if (!test.isContainer()) { return; }
                test.getSource().filter(ClassSource.class::isInstance).map(ClassSource.class::cast)
                        .ifPresent(source -> recording.publishUnrecorded(source.getClassName()));
            }
        });
    }

    @Override
    public void launcherSessionClosed(LauncherSession session) {
        RecordingSession recording = sessions.remove(session);
        if (recording != null) { recording.close(); }
    }
}
