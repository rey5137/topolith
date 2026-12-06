package io.github.rey5137.topolith.maven;

import io.github.rey5137.topolith.core.Incubating;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/** Claims a project-local recording run before test executions. */
@Incubating
@Mojo(name = "prepare-recording", defaultPhase = LifecyclePhase.INITIALIZE, threadSafe = true)
public final class PrepareRecordingMojo extends AbstractMojo {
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
            RecordingBuild run = RecordingBuild.prepare(project, session, getLog());
            getLog().info("Topolith recording run-id=" + run.id + " directory=" + run.root);
        } catch (Exception failure) {
            throw new MojoFailureException("TL0084: " + failure.getMessage(), failure);
        }
    }
}
