package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.ExtractionReport;
import io.github.rey5137.topolith.tooling.ReportWriters;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/** Reports the consequences of extracting a module from the host. */
@Incubating
@Mojo(name = "report", threadSafe = true, requiresDependencyResolution = ResolutionScope.RUNTIME)
public final class ReportMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    File classesDirectory;

    @Parameter(defaultValue = "${project.runtimeClasspathElements}", readonly = true, required = true)
    List<String> runtimeClasspathElements;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    File buildDirectory;

    @Parameter(property = "topolith.module")
    String module;

    @Parameter(property = "topolith.report.fail-on", defaultValue = "none")
    String failOn = "none";

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (module == null || module.isBlank()) {
            throw new MojoFailureException("Property topolith.module is required.");
        }
        if (!"none".equals(failOn) && !"blocker".equals(failOn)) {
            throw new MojoFailureException("topolith.report.fail-on must be none or blocker.");
        }
        List<Path> classpath = new ArrayList<>();
        classpath.add(classesDirectory.toPath());
        runtimeClasspathElements.stream().map(Path::of).filter(path -> !classpath.contains(path))
                .forEach(classpath::add);
        try {
            ExtractionReport report = ExtractionReport.analyze(classpath, module, ExtractionReport.Options.defaults());
            Path directory = buildDirectory.toPath().resolve("topolith/report");
            Files.createDirectories(directory);
            Path markdown = directory.resolve(module + ".md");
            Path json = directory.resolve(module + ".json");
            Files.writeString(markdown, ReportWriters.markdown(report));
            Files.writeString(json, ReportWriters.json(report));
            getLog().info("Extraction reports: " + markdown + ", " + json);
            long blockers = report.findings().stream()
                    .filter(finding -> finding.severity() == ExtractionReport.Severity.BLOCKER).count();
            if (blockers > 0) {
                if ("blocker".equals(failOn)) {
                    throw new MojoFailureException("TL0082: " + blockers + " blocker(s); report: " + markdown);
                }
                getLog().warn(blockers + " blocker(s); report: " + markdown);
            }
        } catch (TopolithException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException("Could not create extraction report", e);
        }
    }
}
