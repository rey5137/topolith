package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;

final class RecordingMojoFixture {
    final Path temp;
    final MavenProject project = new MavenProject();
    final MavenSession session;
    final PrepareRecordingMojo prepare = new PrepareRecordingMojo();
    final FinalizeRecordingMojo finish = new FinalizeRecordingMojo();
    RecordingBuild run;

    RecordingMojoFixture(Path temp) throws Exception {
        this.temp = temp;
        Files.createDirectories(temp);
        project.setFile(temp.resolve("pom.xml").toFile());
        Build build = new Build();
        build.setDirectory(temp.resolve("custom-build").toString());
        project.setBuild(build);
        var request = new DefaultMavenExecutionRequest();
        session = new MavenSession(null, null, request, new DefaultMavenExecutionResult());
        session.setCurrentProject(project);
        prepare.project = project;
        prepare.session = session;
        prepare.recording = true;
        finish.project = project;
        finish.session = session;
        finish.recording = true;
    }

    void prepare() throws Exception { prepare.execute(); run = RecordingBuild.current(project, session); }

    MojoExecution execution(String plugin, Path reports) {
        Plugin definition = new Plugin();
        definition.setGroupId("org.apache.maven.plugins");
        definition.setArtifactId("maven-" + plugin + "-plugin");
        MojoExecution execution = new MojoExecution(definition, plugin.equals("surefire") ? "test" : "integration-test",
                "recording-tests");
        Xpp3Dom config = new Xpp3Dom("configuration");
        child(config, "reportsDirectory", reports.toString());
        child(config, "summaryFile", reports.resolve("summary.xml").toString());
        child(config, "workingDirectory", temp.resolve("different-working-directory").toString());
        Xpp3Dom properties = new Xpp3Dom("systemPropertyVariables");
        config.addChild(properties);
        child(properties, RecordingBuild.FLAG, "true");
        child(properties, RecordingBuild.ID, "${" + RecordingBuild.ID + "}");
        child(properties, RecordingBuild.DIRECTORY, "${" + RecordingBuild.DIRECTORY + "}");
        execution.setConfiguration(config);
        return execution;
    }

    static void child(Xpp3Dom parent, String name, String value) {
        Xpp3Dom child = new Xpp3Dom(name);
        child.setValue(value);
        parent.addChild(child);
    }

    void event(MojoExecution mojo, ExecutionEvent.Type type, Exception failure) {
        ExecutionEvent event = new ExecutionEvent() {
            public Type getType() { return type; }
            public MavenSession getSession() { return session; }
            public MavenProject getProject() { return type == Type.SessionEnded ? null : project; }
            public MojoExecution getMojoExecution() { return mojo; }
            public Exception getException() { return failure; }
        };
        var listener = session.getRequest().getExecutionListener();
        switch (type) {
            case MojoStarted -> listener.mojoStarted(event);
            case MojoSucceeded -> listener.mojoSucceeded(event);
            case MojoFailed -> listener.mojoFailed(event);
            case SessionEnded -> listener.sessionEnded(event);
            default -> throw new IllegalArgumentException();
        }
    }

    void report(Path reports, String name) throws Exception {
        Files.createDirectories(reports);
        Files.writeString(reports.resolve("TEST-" + name + ".xml"),
                "<testsuite name=\"" + name + "\"><testcase classname=\"" + name
                        + "\" name=\"test\"/></testsuite>");
    }

    void executed(String... classes) throws Exception {
        Path reports = temp.resolve("custom-reports");
        MojoExecution execution = execution("surefire", reports);
        event(execution, ExecutionEvent.Type.MojoStarted, null);
        for (String name : classes) report(reports, name);
        event(execution, ExecutionEvent.Type.MojoSucceeded, null);
    }

    Map<String, Object> audit() {
        Map<String, Object> value = new LinkedHashMap<>();
        for (String key : List.of("eligible-starts", "attributed", "unattributed", "late", "fixture", "autonomous",
                "linkage-gaps", "outstanding", "unlinked-attributed")) value.put(key, 0L);
        value.put("reasons", List.of());
        return value;
    }

    Map<String, Object> provenance() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("policy", "causal");
        Map<String, Object> capabilities = new LinkedHashMap<>();
        for (String name : List.of("http-servlet", "http-reactive", "test-rest-template", "web-test-client",
                "mock-mvc", "spring-executor", "completable-future", "scheduled", "in-process-listener",
                "broker", "reactor", "exclusive-context")) capabilities.put(name, false);
        value.put("capabilities", capabilities);
        return value;
    }

    void participant(String participant, String status, String... classes) throws Exception {
        Map<String, Object> manifest = manifest();
        List<String> files = new ArrayList<>();
        for (String name : classes) {
            files.add(name + ".jsonl");
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("type", "header");
            header.put("format-version", 2);
            header.put("run-id", run.id);
            header.put("test-class", name);
            Map<String, Object> audit = new LinkedHashMap<>();
            audit.put("type", "audit");
            audit.put("run-id", run.id);
            audit.put("status", "complete");
            audit.putAll(provenance());
            audit.putAll(audit());
            Files.writeString(run.directory.resolve(name + ".jsonl"),
                    RecordingFiles.encode(header) + "\n" + RecordingFiles.encode(audit) + "\n");
        }
        List<Object> participants = new ArrayList<>((List<?>) manifest.get("participants"));
        participants.add(Map.of("id", participant, "status", status, "files", files));
        manifest.put("participants", participants);
        List<String> all = new ArrayList<>();
        for (Object item : participants) all.addAll(strings(RecordingBuild.object(item).get("files")));
        manifest.put("files", all.stream().sorted().toList());
        Map<String, Object> context = provenance();
        context.put("id", participant);
        context.put("audit", audit());
        List<Object> contexts = new ArrayList<>((List<?>) manifest.get("contexts"));
        contexts.add(context);
        manifest.put("contexts", contexts);
        manifest(manifest);
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object value) { return (List<String>) value; }

    Map<String, Object> manifest() throws Exception {
        return RecordingBuild.object(RecordingFiles.parse(Files.readString(run.directory.resolve("manifest.json"))));
    }

    void manifest(Map<String, Object> value) throws Exception {
        Files.writeString(run.directory.resolve("manifest.json"), RecordingFiles.encode(value) + "\n");
    }
}
