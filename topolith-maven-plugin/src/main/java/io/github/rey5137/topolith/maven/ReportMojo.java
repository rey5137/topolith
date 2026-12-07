package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.ExtractionReport;
import io.github.rey5137.topolith.tooling.ReportWriters;
import org.apache.maven.execution.MavenSession;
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

    @Parameter(property = "topolith.target")
    String target;

    @Parameter(property = "topolith.topology.file")
    File topologyFile;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    MavenSession session;

    @Parameter(property = "topolith.report.fail-on", defaultValue = "none")
    String failOn = "none";

    @Parameter(property = "topolith.report.chatty-threshold", defaultValue = "10")
    String chattyThreshold = "10";

    @Parameter(property = "topolith.report.recorded-format", defaultValue = "v2")
    String recordedFormat = "v2";

    @Parameter(property = RecordingBuild.ID)
    String recordingRunId;

    @Parameter(property = RecordingBuild.DIRECTORY)
    String recordingDirectory;

    @Parameter(property = RecordingBuild.FLAG, defaultValue = "false")
    boolean recordCalls;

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
        var reportTarget = target == null ? null
                : ExtractionReport.withTarget(GenerateMojo.topologyPath(session, topologyFile), target);
        ExtractionReport.Options options = ExtractionReport.Options.defaults().withChattyThreshold(threshold);
        try {
            if ("v1".equals(recordedFormat)) {
                if (recordingRunId != null || recordingDirectory == null) {
                    throw new MojoFailureException("v1 requires a recording directory and no run id.");
                }
                options = options.withRecordedCalls(Path.of(recordingDirectory));
            } else if ("v2".equals(recordedFormat)) {
                if (recordingRunId != null && recordingDirectory != null) {
                    options = options.withRecordingRun(Path.of(recordingDirectory), recordingRunId);
                } else if (recordCalls || recordingRunId != null || recordingDirectory != null) {
                    throw persistFailure(classpath, options, reportTarget, new TopolithException(new Diagnostic(
                            TopolithCode.TL0084, "A recording run id and root are required.",
                            "Supply both recording properties.")));
                }
            } else {
                throw new MojoFailureException("Invalid topolith.report.recorded-format: " + recordedFormat);
            }
            ExtractionReport report;
            try {
                report = ExtractionReport.analyze(classpath, module, options, reportTarget);
            } catch (TopolithException failure) {
                if (options.runId() != null && !isTargetFailure(failure)) {
                    throw persistFailure(classpath, options, reportTarget, failure);
                }
                throw failure;
            }
            Path directory = writeReports(report);
            Path markdown = directory.resolve(module + ".md");
            Path json = directory.resolve(module + ".json");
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
            if (reportTarget != null && isTargetFailure(e)) {
                try {
                    persistTargetFailure(classpath, options, reportTarget.deployable(), e.code());
                } catch (IOException outputFailure) {
                    throw new MojoExecutionException("Could not create extraction report", outputFailure);
                }
            }
            throw new MojoFailureException(e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException("Could not create extraction report", e);
        }
    }

    private static boolean isTargetFailure(TopolithException failure) {
        return failure.code() == TopolithCode.TL0085 || failure.code() == TopolithCode.TL0088;
    }

    private Diagnostic targetDiagnostic(TopolithCode code, String deployable) {
        boolean plainName = deployable.matches("[A-Za-z0-9][A-Za-z0-9_-]*");
        if (code == TopolithCode.TL0085) {
            String description = plainName ? "Could not select deployable '" + deployable + "' from the topology file."
                    : "The requested target is not a deployable in the topology file.";
            return new Diagnostic(code, description, "Check the topology file and select a listed deployable.");
        }
        String selected = plainName ? "The report target '" + deployable + "'" : "The requested target";
        return new Diagnostic(code, selected + " does not run module '" + module + "' internally.",
                "Select a deployable that runs the module internally or set its mode to internal.");
    }

    private void persistTargetFailure(List<Path> classpath, ExtractionReport.Options options,
                                      String deployable, TopolithCode code)
            throws IOException {
        String diagnostic = targetDiagnostic(code, deployable).toString();
        String scope = "unknown";
        String status = "unknown";
        Path manifest = recordingManifest(options);
        if (manifest != null) {
            try {
                Object parsed = io.github.rey5137.topolith.core.internal.RecordingFiles.parse(
                        Files.readString(manifest));
                if (parsed instanceof Map<?, ?> map && Long.valueOf(2).equals(map.get("format-version"))
                        && options.runId().equals(map.get("run-id"))) {
                    if (map.get("coverage-scope") instanceof String value
                            && List.of("launcher-session", "maven-executions").contains(value)) scope = value;
                    if (map.get("status") instanceof String value
                            && List.of("complete", "open", "failed").contains(value)) status = value;
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // Target diagnostics can be written even when recording metadata is unavailable.
            }
        }
        Integer format = options.recordedCalls() == null ? null : 1;
        if ("v2".equals(recordedFormat) && (recordCalls || recordingRunId != null || recordingDirectory != null)) {
            format = 2;
        }
        var recording = new ExtractionReport.Recording(format, manifest == null ? null : options.runId(),
                format == null ? "not-requested" : "unknown", scope, status, "unknown", List.of(),
                Map.of("diagnostic", diagnostic, "class-audits", List.of()));
        writeReports(ExtractionReport.forFailedTarget(classpath, module, recording));
    }

    private static Path recordingManifest(ExtractionReport.Options options) {
        String id = options.runId();
        if (id == null || id.isBlank() || id.contains("/") || id.contains("\\") || id.equals(".") || id.equals("..")) {
            return null;
        }
        return options.recordingRoot().resolve("runs").resolve(id).resolve("manifest.json");
    }

    private TopolithException persistFailure(List<Path> classpath, ExtractionReport.Options options,
                                              ExtractionReport.Target reportTarget, TopolithException failure)
            throws IOException {
        String status = "unknown";
        String scope = "unknown";
        List<java.util.Map<String, Object>> contexts = new ArrayList<>();
        List<java.util.Map<String, Object>> classAudits = new ArrayList<>();
        Path manifest = recordingManifest(options);
        try {
            if (manifest == null) throw new IllegalArgumentException();
            Object parsed = io.github.rey5137.topolith.core.internal.RecordingFiles.parse(Files.readString(manifest));
            if (parsed instanceof java.util.Map<?, ?> map) {
                if (map.get("status") instanceof String value) status = value;
                if (map.get("coverage-scope") instanceof String value) scope = value;
                if (map.get("files") instanceof List<?> files) {
                    for (Object file : files) {
                        if (!(file instanceof String name) || !name.endsWith(".jsonl")
                                || name.contains("/") || name.contains("\\")) continue;
                        try {
                            List<String> lines = Files.readAllLines(manifest.getParent().resolve(name));
                            if (!lines.isEmpty()) {
                                Object audit = io.github.rey5137.topolith.core.internal.RecordingFiles
                                        .parse(lines.getLast());
                                if (audit instanceof java.util.Map<?, ?> row && "audit".equals(row.get("type"))) {
                                    classAudits.add(java.util.Map.of("file", name, "audit", row));
                                }
                            }
                        } catch (IOException | IllegalArgumentException ignored) {
                            // Unreadable class evidence is already described by the diagnostic.
                        }
                    }
                }
                if (map.get("contexts") instanceof List<?> values) {
                    for (Object value : values) {
                        if (value instanceof java.util.Map<?, ?> context
                                && context.get("id") instanceof String contextId) {
                            var entry = new java.util.LinkedHashMap<String, Object>();
                            entry.put("id", contextId);
                            for (String key : List.of("policy", "capabilities", "audit")) {
                                if (context.containsKey(key)) entry.put(key, context.get(key));
                            }
                            contexts.add(entry);
                        }
                    }
                }
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // The failure itself identifies an unreadable or missing manifest.
        }
        String diagnostic = failure.getMessage();
        if (options.recordingRoot() != null) {
            diagnostic = diagnostic.replace(options.recordingRoot().toString(), "calls");
        }
        var recording = new ExtractionReport.Recording(2, options.runId(), "unknown", scope, status, "unknown",
                contexts, java.util.Map.of("diagnostic", diagnostic, "class-audits", classAudits));
        List<String> unreadable = failure.diagnostics().stream()
                .filter(item -> item.code() == TopolithCode.TL0083)
                .map(Diagnostic::description).filter(value -> value.startsWith("Malformed recording: calls/"))
                .map(value -> value.substring("Malformed recording: ".length())).toList();
        ExtractionReport report = ExtractionReport.analyze(classpath, module, options.withRecordedCalls(null),
                reportTarget)
                .withRecording(recording).withUnreadable(unreadable);
        Path directory = writeReports(report);
        long blockers = report.findings().stream()
                .filter(finding -> finding.severity() == ExtractionReport.Severity.BLOCKER).count();
        if (blockers == 0 || !"blocker".equals(failOn)) return failure;
        List<Diagnostic> failures = new ArrayList<>(failure.diagnostics());
        failures.add(new Diagnostic(TopolithCode.TL0082, blockers + " blocker(s) under fail-on=blocker.",
                "Resolve the blockers in the report: " + directory.resolve(module + ".md")));
        return new TopolithException(failures);
    }

    private Path writeReports(ExtractionReport report) throws IOException {
        Path directory = buildDirectory.toPath().resolve("topolith/report");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(module + ".md"), ReportWriters.markdown(report));
        Files.writeString(directory.resolve(module + ".json"), ReportWriters.json(report));
        return directory;
    }

}
