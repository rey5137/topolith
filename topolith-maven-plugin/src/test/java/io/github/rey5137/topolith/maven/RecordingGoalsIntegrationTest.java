package io.github.rey5137.topolith.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RecordingGoalsIntegrationTest {
    @TempDir Path temp;

    @Test
    @Timeout(value = 115)
    void ac_test_50_51_real_offline_two_fork_build_seals_and_a_plain_fork_exit_fails() throws Exception {
        long started = System.nanoTime();
        temp = temp.toRealPath();
        Path repository = temp.resolve("repository");
        installReactor(repository);
        Path settings = temp.resolve("settings.xml");
        Files.writeString(settings, "<settings xmlns=\"http://maven.apache.org/SETTINGS/1.0.0\"/>");
        Path normal = fixture("normal");
        build(normal, repository, settings, false, 0);
        Map<String, Object> complete = manifest(normal);
        assertEquals("complete", complete.get("status"));
        assertEquals(List.of("example.PlainTest", "example.SpringRecordingTest"), complete.get("expected-classes"));
        List<?> participants = (List<?>) complete.get("participants");
        assertEquals(2, participants.size());
        for (Object participant : participants) {
            assertEquals("complete", RecordingBuild.object(participant).get("status"));
        }
        forks(normal, complete);

        Path crash = fixture("crash");
        build(crash, repository, settings, true, 1);
        Map<String, Object> failed = manifest(crash);
        assertEquals("failed", failed.get("status"));
        assertTrue(Files.readString(crash.resolve("build.log")).contains("TL0084:"));
        assertTrue(Files.readString(crash.resolve("build.log")).contains("Process Exit Code: 17"));
        assertTrue(((List<?>) failed.get("participants")).stream()
                .map(RecordingBuild::object).anyMatch(item -> item.get("status").equals("open")),
                "The launcher must register the plain fork before a Spring recorder attaches");
        forks(crash, failed);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(elapsed.compareTo(Duration.ofMinutes(2)) < 0);
        System.out.println("Recording goals integration elapsed: " + elapsed.toMillis() + " ms");
    }

    private void forks(Path project, Map<String, Object> manifest) throws Exception {
        Properties spring = properties(project, "spring");
        Properties plain = properties(project, "plain");
        assertNotEquals(spring.getProperty("pid"), plain.getProperty("pid"));
        assertNotEquals(spring.getProperty("fork"), plain.getProperty("fork"));
        for (Properties fork : List.of(spring, plain)) {
            assertEquals(manifest.get("run-id"), fork.getProperty("id"));
            assertEquals(project.resolve("fixture-build/topolith/calls").toString(), fork.getProperty("directory"));
        }
    }

    private Properties properties(Path project, String name) throws IOException {
        var result = new Properties();
        try (var in = Files.newInputStream(project.resolve("fixture-build/" + name + ".properties"))) {
            result.load(in);
        }
        return result;
    }

    private Map<String, Object> manifest(Path project) throws Exception {
        Path runs = project.resolve("fixture-build/topolith/calls/runs");
        try (var directories = Files.list(runs)) {
            List<Path> paths = directories.toList();
            assertEquals(1, paths.size());
            return RecordingBuild.object(RecordingFiles.parse(
                    Files.readString(paths.getFirst().resolve("manifest.json"))));
        }
    }

    private Path fixture(String name) throws IOException {
        Path project = temp.resolve(name);
        Path sources = project.resolve("src/test/java/example");
        Files.createDirectories(sources);
        for (String file : List.of("pom.xml", "SpringRecordingTest.java", "PlainTest.java")) {
            try (var in = getClass().getResourceAsStream("/recording-it/" + file)) {
                assertNotNull(in, file);
                String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                        .replace("@topolithVersion@", required("version"));
                for (String key : List.of("bootVersion", "surefireVersion", "junitVersion", "launcherVersion",
                        "observationVersion", "contextVersion")) {
                    content = content.replace("@" + key + "@", required(key));
                }
                Files.writeString(file.equals("pom.xml") ? project.resolve(file) : sources.resolve(file), content);
            }
        }
        return project;
    }

    private void build(Path project, Path repository, Path settings, boolean crash, int expected) throws Exception {
        List<String> command = List.of(Path.of(required("mavenHome"), "bin/mvn").toString(), "-o", "-B",
                "-s", settings.toString(), "-gs", settings.toString(), "-Dmaven.repo.local=" + repository,
                "-Dmaven.repo.local.tail=" + required("localRepository"),
                "-Dmaven.repo.local.tail.ignoreAvailability=true", "-Dtopolith.test.record-calls=true",
                "-Dfixture.crash=" + crash, "verify");
        var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(project.resolve("build.log").toFile());
        Map<String, String> inherited = Map.copyOf(builder.environment());
        builder.environment().clear();
        for (String key : List.of("PATH", "JAVA_HOME", "TMPDIR")) {
            if (inherited.containsKey(key)) { builder.environment().put(key, inherited.get(key)); }
        }
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "Offline Maven fixture timed out");
            assertEquals(expected, process.exitValue(), () -> tail(project.resolve("build.log")));
            String log = Files.readString(project.resolve("build.log"));
            for (String testClass : List.of("PlainTest", "SpringRecordingTest")) {
                assertTrue(log.contains("Running example." + testClass), () -> tail(project.resolve("build.log")));
            }
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
        } catch (IOException failure) { return failure.toString(); }
    }

    private static String required(String key) {
        String value = java.util.Objects.requireNonNull(System.getProperty("recording.it." + key), key).trim();
        assertTrue(!value.isEmpty() && !value.contains("${"), "Unresolved recording fixture property: " + key);
        return value;
    }

    private void installReactor(Path repository) throws IOException {
        Path reactor = Path.of(required("reactor"));
        String version = required("version");
        for (String module : List.of("core", "tooling", "spring-boot", "spring-test", "maven-plugin")) {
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

}
