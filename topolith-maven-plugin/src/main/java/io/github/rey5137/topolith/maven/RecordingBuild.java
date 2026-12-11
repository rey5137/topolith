package io.github.rey5137.topolith.maven;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;

/** Session-local ownership; never discovered from a directory or a caller-supplied run id. */
final class RecordingBuild {
    static final String FLAG = "topolith.test.record-calls";
    static final String ID = FLAG + ".run-id";
    static final String DIRECTORY = FLAG + ".directory";
    private static final String KEY = RecordingBuild.class.getName();
    final MavenProject project;
    final MavenSession session;
    final String id = UUID.randomUUID().toString();
    final Path root;
    final Path directory;
    final Map<MojoExecution, RecordingExecution> executions = new IdentityHashMap<>();
    private boolean finalized;
    private Exception result;

    private RecordingBuild(MavenProject project, MavenSession session, Path root) {
        this.project = project;
        this.session = session;
        this.root = root;
        directory = root.resolve("runs").resolve(id);
    }

    static RecordingBuild prepare(MavenProject project, MavenSession session, Log log) throws Exception {
        synchronized (project) {
            if (session.getUserProperties().containsKey(ID)) throw unavailable("Maven run-id overrides are forbidden");
            Object previous = project.getContextValue(KEY);
            if (previous instanceof RecordingBuild run && run.session == session) return run;
            String override = session.getUserProperties().getProperty(DIRECTORY,
                    project.getProperties().getProperty(DIRECTORY));
            if (project.getProperties().containsKey(ID)
                    && !(previous instanceof RecordingBuild run && run.id.equals(project.getProperties().get(ID)))) {
                throw unavailable("Maven run-id overrides are forbidden");
            }
            Path root = override == null ? Path.of(project.getBuild().getDirectory()).resolve("topolith/calls")
                    : Path.of(override);
            if (override != null && !root.isAbsolute()) throw unavailable("Recording directory must be absolute");
            RecordingBuild run = new RecordingBuild(project, session, root.toAbsolutePath().normalize());
            Files.createDirectories(run.directory);
            Files.writeString(run.directory.resolve("claim.json"),
                    RecordingFiles.encode(RecordingFiles.claim(run.id)) + "\n", StandardOpenOption.CREATE_NEW);
            Map<String, Object> manifest = RecordingFiles.manifest(run.id, "open", "maven-executions",
                    List.of(), List.of(), List.of(), List.of());
            RecordingFiles.atomic(run.directory.resolve("manifest.json"), RecordingFiles.encode(manifest) + "\n");
            project.getProperties().setProperty(ID, run.id);
            project.getProperties().setProperty(DIRECTORY, run.root.toString());
            project.setContextValue(KEY, run);
            RecordingExecutionListener.install(session, run, log);
            return run;
        }
    }

    static RecordingBuild find(MavenProject project, MavenSession session) {
        Object value = project.getContextValue(KEY);
        return value instanceof RecordingBuild run && run.session == session ? run : null;
    }

    static RecordingBuild current(MavenProject project, MavenSession session) {
        RecordingBuild run = find(project, session);
        if (run == null) throw unavailable("prepare-recording must run before tests in this Maven session");
        return run;
    }

    synchronized void started(MojoExecution mojo) {
        if (finalized) return;
        executions.put(mojo, new RecordingExecution(this, mojo));
    }

    synchronized void ended(MojoExecution mojo, Exception failure) {
        RecordingExecution execution = executions.get(mojo);
        if (execution != null) execution.finish(failure);
    }

    synchronized boolean abort(String cause) throws Exception {
        if (finalized) return false;
        finalized = true;
        result = unavailable(cause);
        try (var channel = FileChannel.open(directory.resolve("manifest.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE); var held = channel.lock()) {
            Map<String, Object> manifest = object(RecordingFiles.parse(
                    Files.readString(directory.resolve("manifest.json"))));
            if ("complete".equals(manifest.get("status"))) { result = null; return false; }
            manifest.put("status", "failed");
            RecordingFiles.atomic(directory.resolve("manifest.json"), RecordingFiles.encode(manifest) + "\n");
        }
        return true;
    }

    synchronized void seal() throws Exception {
        if (finalized) { if (result != null) throw result; return; }
        finalized = true;
        TreeSet<String> expected = new TreeSet<>();
        try (var channel = FileChannel.open(directory.resolve("manifest.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE); var held = channel.lock()) {
            Map<String, Object> manifest = RecordingFiles.manifest(id, "failed", "maven-executions",
                    List.of(), List.of(), List.of(), List.of());
            try {
                manifest = object(RecordingFiles.parse(Files.readString(directory.resolve("manifest.json"))));
                if (executions.isEmpty()) throw unavailable("No recording execution results are available");
                boolean interrupted = false;
                if (executions.values().stream().allMatch(RecordingExecution::finished)) {
                    interrupted = discardInterruptedFiles(directory);
                    Path sql = directory.resolve("sql");
                    if (Files.isDirectory(sql, LinkOption.NOFOLLOW_LINKS)) {
                        interrupted |= discardInterruptedFiles(sql);
                    }
                }
                for (RecordingExecution execution : executions.values()) expected.addAll(execution.inventory());
                manifest.put("expected-classes", new ArrayList<>(expected));
                if (interrupted) throw unavailable("Interrupted recording publication");
                RecordingVerification.verify(directory, id, manifest, expected);
                manifest.put("status", "complete");
            } catch (Exception failure) {
                result = failure;
                manifest.put("expected-classes", new ArrayList<>(expected));
                manifest.put("status", "failed");
            }
            RecordingFiles.atomic(directory.resolve("manifest.json"), RecordingFiles.encode(manifest) + "\n");
        } catch (Exception failure) { result = failure; }
        if (result != null) throw result;
    }

    private static boolean discardInterruptedFiles(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            List<Path> abandoned = files.filter(path -> path.toString().endsWith(".tmp")).toList();
            for (Path path : abandoned) Files.delete(path);
            return !abandoned.isEmpty();
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("Expected recording object");
        return (Map<String, Object>) value;
    }

    static IllegalStateException unavailable(String message) { return new IllegalStateException(message); }

    static MojoFailureException failure(Exception failure) {
        if (failure instanceof TopolithException) {
            return new MojoFailureException(failure.getMessage(), failure);
        }
        String code = failure instanceof IllegalArgumentException ? "TL0083" : "TL0084";
        return new MojoFailureException(code + ": " + failure.getMessage(), failure);
    }
}
