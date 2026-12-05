package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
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

    @Parameter(defaultValue = "${project.packaging}", readonly = true, required = true)
    String packaging = "jar";

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    File buildDirectory;

    @Parameter(property = "topolith.module")
    String module;

    @Parameter(property = "topolith.report.fail-on", defaultValue = "none")
    String failOn = "none";

    @Parameter(property = "topolith.report.chatty-threshold", defaultValue = "10")
    String chattyThreshold = "10";

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (module == null || module.isBlank()) {
            throw new MojoFailureException("Property topolith.module is required.");
        }
        if (!"none".equals(failOn) && !"blocker".equals(failOn)) {
            throw new MojoFailureException("topolith.report.fail-on must be none or blocker.");
        }
        int threshold;
        try {
            if (chattyThreshold == null || !chattyThreshold.matches("[0-9]+")) throw new NumberFormatException();
            threshold = Integer.parseInt(chattyThreshold);
        } catch (NumberFormatException e) {
            throw new MojoFailureException("Invalid topolith.report.chatty-threshold: " + chattyThreshold);
        }
        if ("pom".equals(packaging)) {
            getLog().info("Skipping extraction report: pom packaging has no classes; run with -pl <host>.");
            return;
        }
        if (!Files.isDirectory(classesDirectory.toPath())) {
            throw new MojoFailureException("Host classes directory " + classesDirectory
                    + " does not exist; compile the host first (for example mvn compile topolith:report).");
        }
        List<Path> classpath = new ArrayList<>();
        classpath.add(classesDirectory.toPath());
        runtimeClasspathElements.stream().map(Path::of).filter(path -> !classpath.contains(path))
                .forEach(classpath::add);
        try {
            ExtractionReport report = ExtractionReport.analyze(classpath, module, ExtractionReport.Options.defaults()
                    .withRecordedCalls(buildDirectory.toPath().resolve("topolith/calls"))
                    .withChattyThreshold(threshold));
            Path directory = buildDirectory.toPath().resolve("topolith/report");
            Files.createDirectories(directory);
            Path markdown = directory.resolve(module + ".md");
            Path json = directory.resolve(module + ".json");
            Files.writeString(markdown, ReportWriters.markdown(report));
            Files.writeString(json, ReportWriters.json(report));
            getLog().info("Extraction reports: " + markdown + ", " + json);
            long blockers = report.findings().stream()
                    .filter(finding -> finding.severity() == ExtractionReport.Severity.BLOCKER).count();
            List<String> unreadable = report.inputs().unreadable();
            List<Diagnostic> failures = new ArrayList<>();
            if (!unreadable.isEmpty()) {
                List<String> prioritized = unreadable.stream()
                        .sorted(java.util.Comparator.comparing((String name) -> !name.startsWith("calls/"))
                                .thenComparing(java.util.Comparator.naturalOrder())).toList();
                String names = String.join(", ", prioritized.subList(0, Math.min(10, prioritized.size())))
                        + (unreadable.size() > 10 ? " and " + (unreadable.size() - 10)
                        + " more; see inputs.unreadable in " + json : "");
                getLog().warn("Unreadable inputs were skipped, so the report may miss blockers: " + names);
                failures.add(new Diagnostic(TopolithCode.TL0083,
                        "The report could not read " + unreadable.size() + " input(s): " + names + ".",
                        (unreadable.stream().anyMatch(name -> !name.startsWith("calls/"))
                                ? "Fix or remove the malformed migrations and compile with a Java release ASM "
                                + "can read; " : "")
                                + (unreadable.stream().anyMatch(name -> name.startsWith("calls/"))
                                ? "ensure each test class matches its filename and "
                                + "rerun the tests that write target/topolith/calls; " : "")
                                + "report: " + markdown));
            }
            if (blockers > 0) {
                getLog().warn(blockers + " blocker(s); report: " + markdown);
                failures.add(new Diagnostic(TopolithCode.TL0082, blockers + " blocker(s) under fail-on=blocker.",
                        "Resolve the blockers in the report: " + markdown));
            }
            boolean badRecording = unreadable.stream().anyMatch(name -> name.startsWith("calls/"));
            if (("blocker".equals(failOn) || badRecording) && !failures.isEmpty()) {
                if (!"blocker".equals(failOn)) {
                    failures.removeIf(failure -> failure.code() == TopolithCode.TL0082);
                }
                throw new MojoFailureException(new TopolithException(failures).getMessage());
            }
        } catch (TopolithException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException("Could not create extraction report", e);
        }
    }
}
