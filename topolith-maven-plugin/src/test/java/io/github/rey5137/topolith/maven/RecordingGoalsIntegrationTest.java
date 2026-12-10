package io.github.rey5137.topolith.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import io.github.rey5137.topolith.core.internal.RecordingFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static io.github.rey5137.topolith.maven.OfflineMavenFixture.required;
import static io.github.rey5137.topolith.maven.OfflineMavenFixture.tail;
import static org.junit.jupiter.api.Assertions.*;

class RecordingGoalsIntegrationTest {
    @TempDir Path temp;

    @Test
    @Timeout(value = 115)
    void ac_test_50_51_real_offline_two_fork_build_seals_and_a_plain_fork_exit_fails() throws Exception {
        long started = System.nanoTime();
        temp = temp.toRealPath();
        Path repository = temp.resolve("repository");
        OfflineMavenFixture.installReactor(repository, List.of("core", "tooling", "spring-boot", "spring-test",
                "maven-plugin"));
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
        Path log = project.resolve("build.log");
        OfflineMavenFixture.build(project, repository, settings, log, expected,
                List.of("-Dtopolith.test.record-calls=true", "-Dfixture.crash=" + crash, "verify"));
        String output = Files.readString(log);
        for (String testClass : List.of("PlainTest", "SpringRecordingTest")) {
            assertTrue(output.contains("Running example." + testClass), () -> tail(log));
        }
    }

}
