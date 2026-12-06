package io.github.rey5137.topolith.maven;

import io.github.rey5137.topolith.core.Incubating;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/** Seals recording coverage against completed test executions' independent reports. */
@Incubating
@Mojo(name = "finalize-recording", defaultPhase = LifecyclePhase.VERIFY, threadSafe = true)
public final class FinalizeRecordingMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    MavenSession session;

    @Parameter(property = "topolith.test.record-calls", defaultValue = "false")
    boolean recording;

    @Override
    public void execute() throws MojoFailureException {
        if (!recording) return;
        try {
            RecordingBuild.current(project, session).seal();
        } catch (Exception failure) {
            throw RecordingBuild.failure(failure);
        }
    }
}
