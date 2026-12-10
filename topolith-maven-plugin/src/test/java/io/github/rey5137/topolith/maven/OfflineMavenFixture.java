package io.github.rey5137.topolith.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class OfflineMavenFixture {
    private OfflineMavenFixture() { }

    static String required(String key) {
        String value = Objects.requireNonNull(System.getProperty("recording.it." + key), key).trim();
        assertTrue(!value.isEmpty() && !value.contains("${"), "Unresolved Maven fixture property: " + key);
        return value;
    }

    static void installReactor(Path repository, List<String> modules) throws IOException {
        Path reactor = Path.of(required("reactor"));
        String version = required("version");
        for (String module : modules) {
            String artifact = "topolith-" + module;
            Path target = reactor.resolve(artifact + "/target");
            Path installed = repository.resolve("io/github/rey5137/" + artifact + "/" + version);
            Files.createDirectories(installed);
            Files.copy(target.resolve(".flattened-pom.xml"), installed.resolve(artifact + "-" + version + ".pom"));
            Path artifactJar = installed.resolve(artifact + "-" + version + ".jar");
            try (var jar = new JarOutputStream(Files.newOutputStream(artifactJar));
                 var files = Files.walk(target.resolve("classes"))) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    jar.putNextEntry(new JarEntry(target.resolve("classes").relativize(file).toString()));
                    Files.copy(file, jar);
                    jar.closeEntry();
                }
            }
        }
    }

    static void build(Path project, Path repository, Path settings, Path log, int expected, List<String> goals)
            throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(Path.of(required("mavenHome"), "bin/mvn").toString(), "-o", "-B",
                "-s", settings.toString(), "-gs", settings.toString(), "-Dmaven.repo.local=" + repository,
                "-Dmaven.repo.local.tail=" + required("localRepository"),
                "-Dmaven.repo.local.tail.ignoreAvailability=true"));
        command.addAll(goals);
        var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        Map<String, String> inherited = Map.copyOf(builder.environment());
        builder.environment().clear();
        for (String key : List.of("PATH", "JAVA_HOME", "TMPDIR")) {
            if (inherited.containsKey(key)) { builder.environment().put(key, inherited.get(key)); }
        }
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "Offline Maven fixture timed out");
            assertEquals(expected, process.exitValue(), () -> tail(log));
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
        } catch (IOException failure) { return failure.toString(); }
    }
}
