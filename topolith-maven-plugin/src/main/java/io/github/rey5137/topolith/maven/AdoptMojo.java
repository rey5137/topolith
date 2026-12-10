package io.github.rey5137.topolith.maven;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.tooling.AdoptionApply;
import io.github.rey5137.topolith.tooling.AdoptionReport;
import io.github.rey5137.topolith.tooling.ReportWriters;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.ProjectBuilder;
import org.apache.maven.project.ProjectBuildingException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/** Reports the work needed to adopt the compiled application as a Topolith module. */
@Incubating
@Mojo(name = "adopt", threadSafe = true, requiresDependencyResolution = ResolutionScope.RUNTIME)
public final class AdoptMojo extends AbstractMojo {
    @Parameter(property = "topolith.module")
    String module;

    @Parameter(property = "topolith.adopt.api")
    String api;

    @Parameter(property = "topolith.adopt.fail-on", defaultValue = "none")
    String failOn = "none";

    @Parameter(property = "topolith.adopt.apply", defaultValue = "false")
    boolean apply;

    @Parameter(property = "topolith.adopt.dialect")
    String dialect;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    MavenSession session;

    @Parameter(defaultValue = "${plugin}", readonly = true, required = true)
    PluginDescriptor plugin;

    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    File classesDirectory;

    @Parameter(defaultValue = "${project.runtimeClasspathElements}", readonly = true, required = true)
    List<String> runtimeClasspathElements;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    File buildDirectory;

    @Component
    ProjectBuilder projectBuilder;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if ("pom".equals(project.getPackaging())) {
            getLog().info("Skipping adoption report: pom packaging has no classes; run with -pl <application>.");
            return;
        }
        if (module == null || !module.matches("[a-z][a-z0-9]*(-[a-z0-9]+)*")) {
            throw new MojoFailureException("Property topolith.module requires a valid module id.");
        }
        if (!"none".equals(failOn) && !"todo".equals(failOn)) {
            throw new MojoFailureException("topolith.adopt.fail-on must be none or todo.");
        }
        Path classes = classesDirectory.toPath();
        if (!Files.isDirectory(classes)) {
            throw new MojoFailureException("Application classes directory " + classesDirectory
                    + " does not exist; compile the application first (for example mvn compile topolith:adopt).");
        }
        try {
            List<MavenProject> reactor = session.getProjects();
            List<MavenProject> projects = reactor == null || reactor.isEmpty() ? List.of(project) : reactor;
            var model = AdoptionMavenModel.read(projects, session, plugin, projectBuilder);
            var classPath = new LinkedHashSet<Path>();
            classPath.add(classes);
            model.projects().stream().map(p -> p.output()).filter(p -> p != null && Files.isDirectory(p))
                    .forEach(classPath::add);
            classPath.addAll(GenerateMojo.runtimeClassPath(classes, runtimeClasspathElements, true));
            var report = AdoptionReport.analyze(List.copyOf(classPath), model, module,
                    new AdoptionReport.Options(api, dialect));
            boolean migrationsMoved = false;
            if (apply && report.diagnostics().isEmpty()) {
                var result = AdoptionApply.apply(report, AdoptionMavenModel.layouts(projects));
                migrationsMoved = result.migrationsMoved();
                report = result.report();
                if (report.diagnostics().isEmpty()) {
                    getLog().info("Apply complete. Run mvn clean compile topolith:adopt to see the updated report.");
                }
            }
            String todos = report.steps().stream().filter(step -> step.status() == AdoptionReport.Status.TODO)
                    .map(step -> step.step() + " " + step.name()).collect(Collectors.joining(", "));
            if ("todo".equals(failOn) && !todos.isEmpty()) {
                report = report.withDiagnostic(new Diagnostic(TopolithCode.TL0099,
                        "Adoption steps TODO: " + todos + ".",
                        "Complete the listed steps."));
            }
            writeReports(report, migrationsMoved);
            if (!report.diagnostics().isEmpty()) {
                throw new MojoFailureException(report.diagnostics().getFirst().toString());
            }
        } catch (IOException | ProjectBuildingException e) {
            throw new MojoExecutionException("Could not complete adoption for " + module, e);
        }
    }

    private void writeReports(AdoptionReport report, boolean migrationsMoved) throws IOException {
        Path directory = buildDirectory.toPath().resolve("topolith/adopt");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(module + ".md"), ReportWriters.adoptionMarkdown(report));
        Files.writeString(directory.resolve(module + ".json"), ReportWriters.adoptionJson(report));
        String migrationDirectory = "db/modules/" + module + "/";
        boolean moved = report.steps().stream().filter(step -> step.step() == 5)
                .flatMap(step -> step.findings().stream())
                .anyMatch(finding -> finding.evidence().getOrDefault("path", "").startsWith(migrationDirectory));
        boolean unresolved = report.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.code() == TopolithCode.TL0097);
        Path history = directory.resolve(module + "-history.sql");
        if ((moved || migrationsMoved || unresolved) && report.historySql() != null) {
            Files.writeString(history, report.historySql());
        } else if (!unresolved) {
            Files.deleteIfExists(history);
        }
        getLog().info("Wrote adoption report to " + directory);
    }
}
