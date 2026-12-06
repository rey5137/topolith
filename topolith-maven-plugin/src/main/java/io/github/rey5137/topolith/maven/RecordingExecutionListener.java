package io.github.rey5137.topolith.maven;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.maven.execution.AbstractExecutionListener;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.ExecutionListener;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.logging.Log;

/** Observes completed test goals while preserving the build's existing event listener. */
final class RecordingExecutionListener extends AbstractExecutionListener {
    private final ExecutionListener delegate;
    private final Map<RecordingBuild, Log> runs = new ConcurrentHashMap<>();

    private RecordingExecutionListener(ExecutionListener delegate) { this.delegate = delegate; }

    static void install(MavenSession session, RecordingBuild run, Log log) {
        synchronized (session.getRequest()) {
            ExecutionListener listener = session.getRequest().getExecutionListener();
            if (!(listener instanceof RecordingExecutionListener)) {
                listener = new RecordingExecutionListener(listener);
                session.getRequest().setExecutionListener(listener);
            }
            ((RecordingExecutionListener) listener).runs.putIfAbsent(run, log);
        }
    }

    private void fail(RecordingBuild run, String cause) {
        Log log = runs.get(run);
        try {
            if (run.abort(cause)) log.warn("TL0084: " + cause);
        } catch (Exception failure) {
            log.warn("TL0084: " + cause + "; cannot persist failed manifest " + run.directory.resolve("manifest.json"));
        }
    }

    private RecordingBuild run(ExecutionEvent event) {
        if (event.getProject() == null || event.getMojoExecution() == null) return null;
        var mojo = event.getMojoExecution();
        boolean test = "org.apache.maven.plugins".equals(mojo.getGroupId())
                && (("maven-surefire-plugin".equals(mojo.getArtifactId()) && "test".equals(mojo.getGoal()))
                || ("maven-failsafe-plugin".equals(mojo.getArtifactId()) && "integration-test".equals(mojo.getGoal())));
        return test ? RecordingBuild.find(event.getProject(), event.getSession()) : null;
    }

    @Override public void mojoStarted(ExecutionEvent event) {
        RecordingBuild run = run(event);
        if (run != null) run.started(event.getMojoExecution());
        if (delegate != null) delegate.mojoStarted(event);
    }

    @Override public void mojoSucceeded(ExecutionEvent event) {
        RecordingBuild run = run(event);
        if (run != null) run.ended(event.getMojoExecution(), null);
        if (delegate != null) delegate.mojoSucceeded(event);
    }

    @Override public void mojoFailed(ExecutionEvent event) {
        RecordingBuild run = run(event);
        if (run != null) {
            run.ended(event.getMojoExecution(), event.getException() == null
                    ? RecordingBuild.unavailable("Test execution failed") : event.getException());
            fail(run, "Test execution " + event.getMojoExecution().getExecutionId()
                    + " failed in project " + event.getProject().getId());
        }
        if (delegate != null) delegate.mojoFailed(event);
    }

    @Override public void projectDiscoveryStarted(ExecutionEvent event) {
        if (delegate != null) delegate.projectDiscoveryStarted(event);
    }

    @Override public void sessionStarted(ExecutionEvent event) {
        if (delegate != null) delegate.sessionStarted(event);
    }

    @Override public void sessionEnded(ExecutionEvent event) {
        for (RecordingBuild run : runs.keySet()) fail(run, "build ended before finalize-recording");
        if (delegate != null) delegate.sessionEnded(event);
    }

    @Override public void projectSkipped(ExecutionEvent event) {
        if (delegate != null) delegate.projectSkipped(event);
    }

    @Override public void projectStarted(ExecutionEvent event) {
        if (delegate != null) delegate.projectStarted(event);
    }

    @Override public void projectSucceeded(ExecutionEvent event) {
        if (delegate != null) delegate.projectSucceeded(event);
    }

    @Override public void projectFailed(ExecutionEvent event) {
        if (delegate != null) delegate.projectFailed(event);
    }

    @Override public void mojoSkipped(ExecutionEvent event) {
        if (delegate != null) delegate.mojoSkipped(event);
    }

    @Override public void forkStarted(ExecutionEvent event) {
        if (delegate != null) delegate.forkStarted(event);
    }

    @Override public void forkSucceeded(ExecutionEvent event) {
        if (delegate != null) delegate.forkSucceeded(event);
    }

    @Override public void forkFailed(ExecutionEvent event) {
        if (delegate != null) delegate.forkFailed(event);
    }

    @Override public void forkedProjectStarted(ExecutionEvent event) {
        if (delegate != null) delegate.forkedProjectStarted(event);
    }

    @Override public void forkedProjectSucceeded(ExecutionEvent event) {
        if (delegate != null) delegate.forkedProjectSucceeded(event);
    }

    @Override public void forkedProjectFailed(ExecutionEvent event) {
        if (delegate != null) delegate.forkedProjectFailed(event);
    }
}
