package io.github.rey5137.topolith.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TopologyGenerationIntegrationTest {
    @TempDir Path temp;

    @Test
    @Timeout(110)
    void ac_topo_06_compiled_host_module_is_seen_resource_reaches_jar_and_without_goal_is_unchanged()
            throws Exception {
        Path repository = temp.resolve("repository");
        installReactor(repository);
        Path settings = Files.writeString(temp.resolve("settings.xml"), "<settings/>");
        for (boolean configured : List.of(true, false)) {
            Path host = fixture(configured);
            build(host, repository, settings, "package");
            Path resource = host.resolve("target/classes/META-INF/topolith/topology.properties");
            assertEquals(configured, Files.exists(resource));
            assertFalse(Files.exists(host.resolve("target/generated-resources/topolith")));
            try (var jar = new JarFile(host.resolve("target/host-1.jar").toFile())) {
                assertNotNull(jar.getJarEntry("META-INF/topolith/modules/user.properties"));
                var entry = jar.getJarEntry("META-INF/topolith/topology.properties");
                assertEquals(configured, entry != null);
                if (configured) {
                    var properties = new Properties();
                    try (var in = jar.getInputStream(entry)) { properties.load(in); }
                    assertEquals("host", properties.getProperty("topolith.topology.deployable"));
                    assertEquals("internal", properties.getProperty("topolith.modules.user.mode"));
                    try (var in = jar.getInputStream(entry)) {
                        assertArrayEquals(Files.readAllBytes(resource), in.readAllBytes());
                    }
                }
            }
        }
    }

    @Test
    @Timeout(110)
    void ac_topo_22_kubernetes_is_opt_in_and_writes_both_files_to_the_build_directory() throws Exception {
        Path repository = temp.resolve("repository");
        installReactor(repository);
        Path settings = Files.writeString(temp.resolve("settings.xml"), "<settings/>");
        Path host = fixture(true);
        Path topolith = host.resolve("target/topolith");
        build(host, repository, settings, "process-classes");
        assertFalse(Files.exists(topolith.resolve("kubernetes")));
        assertFalse(Files.exists(topolith.resolve("helm")));
        build(host, repository, settings, "process-classes", "-Dtopolith.kubernetes=true");
        assertTrue(Files.isRegularFile(topolith.resolve("kubernetes/host-service.yaml")));
        assertTrue(Files.isRegularFile(topolith.resolve("helm/host-values.yaml")));
    }

    private Path fixture(boolean configured) throws IOException {
        Path host = temp.resolve(configured ? "configured" : "without-goal");
        Path sources = host.resolve("src/main/java/example/user");
        Files.createDirectories(sources);
        Files.writeString(sources.resolve("package-info.java"), """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "user")
                package example.user;
                """);
        Files.writeString(host.resolve("topology.yml"), configured ? """
                version: 1
                deployables:
                  host: {modules: {user: {mode: internal, expose: true}}}
                """ : "invalid without a goal");
        String goal = configured ? """
                <plugin>
                    <groupId>io.github.rey5137</groupId>
                    <artifactId>topolith-maven-plugin</artifactId>
                    <version>%s</version>
                    <executions><execution><goals><goal>generate</goal></goals></execution></executions>
                </plugin>
                """.formatted(required("version")) : "";
        Files.writeString(host.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>example</groupId><artifactId>host</artifactId><version>1</version>
                    <properties><maven.compiler.release>21</maven.compiler.release></properties>
                    <dependencies>
                        <dependency>
                            <groupId>io.github.rey5137</groupId><artifactId>topolith-core</artifactId>
                            <version>%s</version>
                        </dependency>
                    </dependencies>
                    <build><plugins>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId><artifactId>maven-resources-plugin</artifactId>
                            <version>3.5.0</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId>
                            <version>3.16.0</version>
                            <configuration>
                            <compilerArgs><arg>-Atopolith.apiVersion=${project.version}</arg></compilerArgs>
                            <annotationProcessorPaths><path>
                                <groupId>io.github.rey5137</groupId><artifactId>topolith-processor</artifactId>
                                <version>%s</version>
                            </path></annotationProcessorPaths></configuration>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId>
                            <version>%s</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId><artifactId>maven-jar-plugin</artifactId>
                            <version>3.5.1</version>
                        </plugin>
                        %s
                    </plugins></build>
                </project>
                """.formatted(required("version"), required("version"), required("surefireVersion"), goal));
        return host;
    }

    private void build(Path host, Path repository, Path settings, String... arguments) throws Exception {
        Path log = host.resolve("build.log");
        var command = new ArrayList<>(List.of(Path.of(required("mavenHome"), "bin/mvn").toString(), "-o", "-B",
                "-s", settings.toString(), "-gs", settings.toString(), "-Dmaven.repo.local=" + repository,
                "-Dmaven.repo.local.tail=" + required("localRepository"),
                "-Dmaven.repo.local.tail.ignoreAvailability=true"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command)
                .directory(host.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        Map<String, String> inherited = Map.copyOf(builder.environment());
        builder.environment().clear();
        for (String key : List.of("PATH", "JAVA_HOME", "TMPDIR")) {
            if (inherited.containsKey(key)) builder.environment().put(key, inherited.get(key));
        }
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "Offline topology build timed out");
            assertEquals(0, process.exitValue(), () -> tail(log));
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private void installReactor(Path repository) throws IOException {
        Path reactor = Path.of(required("reactor"));
        String version = required("version");
        for (String module : List.of("core", "tooling", "processor", "maven-plugin")) {
            String artifact = "topolith-" + module;
            Path target = reactor.resolve(artifact + "/target");
            Path installed = repository.resolve("io/github/rey5137/" + artifact + "/" + version);
            Files.createDirectories(installed);
            Files.copy(target.resolve(".flattened-pom.xml"), installed.resolve(artifact + "-" + version + ".pom"));
            try (var jar = new JarOutputStream(Files.newOutputStream(installed.resolve(artifact + "-" + version
                    + ".jar"))); var files = Files.walk(target.resolve("classes"))) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    jar.putNextEntry(new JarEntry(target.resolve("classes").relativize(file).toString()));
                    Files.copy(file, jar);
                    jar.closeEntry();
                }
            }
        }
    }

    private static String required(String key) {
        String value = java.util.Objects.requireNonNull(System.getProperty("recording.it." + key), key).trim();
        assertTrue(!value.isEmpty() && !value.contains("${"), "Unresolved topology fixture property: " + key);
        return value;
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
        } catch (IOException failure) { return failure.toString(); }
    }
}
