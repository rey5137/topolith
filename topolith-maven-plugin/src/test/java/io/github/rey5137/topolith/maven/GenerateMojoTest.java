package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class GenerateMojoTest {
    @TempDir Path temp;

    @Test
    void ac_topo_06_goal_phase_resolution_and_parameter_defaults() throws Exception {
        try (var in = GenerateMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            assertNotNull(in);
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(in);
            var xpath = XPathFactory.newInstance().newXPath();
            String goal = "/plugin/mojos/mojo[goal='generate']/";
            assertEquals("process-classes", xpath.evaluate(goal + "phase", descriptor));
            assertEquals("runtime", xpath.evaluate(goal + "requiresDependencyResolution", descriptor));
            assertEquals("true", xpath.evaluate(goal + "threadSafe", descriptor));
            assertEquals(GenerateMojo.class.getName(), xpath.evaluate(goal + "implementation", descriptor));
            assertEquals("${project.artifactId}",
                    xpath.evaluate(goal + "configuration/deployable/@default-value", descriptor));
            assertEquals("${topolith.deployable}", xpath.evaluate(goal + "configuration/deployable", descriptor));
            assertEquals("${topolith.topology.file}", xpath.evaluate(goal + "configuration/topologyFile", descriptor));
            assertEquals("${project.build.outputDirectory}",
                    xpath.evaluate(goal + "configuration/classesDirectory/@default-value", descriptor));
        }
    }

    @Test
    void ac_topo_06_07_default_artifact_selection_root_file_and_own_descriptor_repeat_request() throws Exception {
        GenerateMojo mojo = fixture();
        topology(temp.resolve("topology.yml"), "host", "{user: internal}");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.execute();
        Path output = resource(mojo);
        assertTrue(Files.isRegularFile(output));
        byte[] first = Files.readAllBytes(output);
        assertEquals("host", load(output).getProperty("topolith.topology.deployable"));
        assertEquals("internal", load(output).getProperty("topolith.modules.user.mode"));
        mojo.execute();
        assertArrayEquals(first, Files.readAllBytes(output));
        assertFalse(Files.exists(temp.resolve("host/target/generated-resources")));
        assertTrue(mojo.session.getCurrentProject().getResources().isEmpty());
    }

    @Test
    void ac_topo_06_08_unlisted_host_defined_module_fails_with_tl0086() throws Exception {
        GenerateMojo mojo = fixture();
        topology(temp.resolve("topology.yml"), "host", "{}");
        module(mojo.classesDirectory.toPath(), "user", "");
        assertFailure(mojo, "TL0086", "user");
        assertFalse(Files.exists(resource(mojo)));
    }

    @Test
    void ac_topo_06_deployable_and_file_overrides() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("custom.yml");
        topology(file, "worker", "{user: internal}");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.topologyFile = file.toFile();
        mojo.deployable = "worker";
        mojo.execute();
        assertEquals("worker", load(resource(mojo)).getProperty("topolith.topology.deployable"));
    }

    @Test
    void ac_topo_06_pom_packaging_skips_all_input_and_output() throws Exception {
        var mojo = new GenerateMojo();
        mojo.packaging = "pom";
        assertDoesNotThrow(mojo::execute);
        try (var files = Files.list(temp)) { assertEquals(0, files.count()); }
    }

    @Test
    void ac_topo_06_empty_host_can_generate_before_an_output_directory_exists() throws Exception {
        GenerateMojo mojo = fixture();
        topology(temp.resolve("topology.yml"), "host", "{}");
        assertFalse(Files.exists(mojo.classesDirectory.toPath()));
        mojo.execute();
        assertEquals(2, load(resource(mojo)).size());
    }

    @Test
    void ac_topo_08_09_10_runtime_dependency_descriptors_and_failures_are_mojo_failures() throws Exception {
        GenerateMojo mojo = fixture();
        Path dependency = temp.resolve("dependency");
        module(dependency, "user", "payment");
        module(dependency, "payment", "");
        mojo.runtimeClasspathElements = List.of(mojo.classesDirectory.toString(), dependency.toString());
        Path file = temp.resolve("topology.yml");
        topology(file, "host", "{user: internal, payment: internal}");
        mojo.execute();
        assertTrue(Files.isRegularFile(resource(mojo)));
        topology(file, "host", "{user: internal, payment: none, absent: none}");
        MojoFailureException failure = assertFailure(mojo, "TL0087", "absent");
        assertTrue(failure.getMessage().contains("TL0089"));
        assertTrue(failure.getMessage().contains("module 'user'"));
        assertTrue(failure.getMessage().contains("payment"));
        assertFalse(Files.exists(resource(mojo)));
    }

    @Test
    void ac_topo_11_invalid_file_removes_previous_resource() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("topology.yml");
        topology(file, "host", "{}");
        mojo.execute();
        assertTrue(Files.isRegularFile(resource(mojo)));
        Files.writeString(file, """
                version: 1
                deployables:
                  host: {modules: {}}
                  other: {modules: {user: {mode: external, service: absent}}}
                """);
        assertFailure(mojo, "TL0088", "user");
        assertFalse(Files.exists(resource(mojo)));
    }

    @Test
    void ac_topo_11_file_and_selection_errors_are_mojo_failures() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("topology.yml");
        assertFailure(mojo, "TL0085", "topology.yml");
        topology(file, "other", "{}");
        assertFailure(mojo, "TL0085", "host");
        Files.writeString(file, """
                version: 1
                deployables:
                  host: {modules: {}}
                  other: {modules: {user: {mode: external, service: absent}}}
                """);
        assertFailure(mojo, "TL0088", "user");
        assertFalse(Files.exists(resource(mojo)));
    }

    private static final String SERVING = "modules: {user: {mode: internal, expose: true}}";

    @Test
    void ac_topo_22_stale_kubernetes_pair_is_removed_when_the_option_is_off() throws Exception {
        GenerateMojo mojo = fixture();
        topology(temp.resolve("topology.yml"), "host", "{user: {mode: internal, expose: true}}");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.kubernetes = true;
        mojo.execute();
        assertTrue(Files.isRegularFile(service(mojo, "host")));
        assertTrue(Files.isRegularFile(values(mojo, "host")));
        mojo.kubernetes = false;
        mojo.execute();
        assertFalse(Files.exists(service(mojo, "host")));
        assertFalse(Files.exists(values(mojo, "host")));
    }

    @Test
    void ac_topo_25_own_group_port_mismatch_fails_with_tl0092_and_removes_the_stale_pair() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("topology.yml");
        Files.writeString(file, "version: 1\ndeployables:\n  host: {service-id: x, " + SERVING + "}\n"
                + "  peer: {service-id: x, " + SERVING + "}\n");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.kubernetes = true;
        mojo.execute();
        assertTrue(Files.isRegularFile(service(mojo, "host")));
        Files.writeString(file, "version: 1\ndeployables:\n  host: {service-id: x, " + SERVING + "}\n"
                + "  peer: {service-id: x, port: 9090, " + SERVING + "}\n");
        assertFailure(mojo, "TL0092", "x");
        assertFalse(Files.exists(service(mojo, "host")));
        assertFalse(Files.exists(values(mojo, "host")));
    }

    @Test
    void ac_topo_25_another_groups_port_mismatch_does_not_fail_an_unrelated_selection() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("topology.yml");
        Files.writeString(file, "version: 1\ndeployables:\n  host: {" + SERVING + "}\n"
                + "  a: {service-id: x, " + SERVING + "}\n  b: {service-id: x, port: 9090, " + SERVING + "}\n");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.kubernetes = true;
        mojo.execute();
        assertTrue(Files.isRegularFile(service(mojo, "host")));
        assertTrue(Files.isRegularFile(values(mojo, "host")));
        Files.writeString(file, "version: 1\ndeployables:\n  host: {modules: {user: internal}}\n"
                + "  a: {service-id: x, " + SERVING + "}\n  b: {service-id: x, port: 9090, " + SERVING + "}\n");
        mojo.execute();
        assertFalse(Files.exists(service(mojo, "host")));
        assertFalse(Files.exists(values(mojo, "host")));
    }

    @Test
    void ac_topo_11_unreadable_topology_file_removes_the_stale_pair() throws Exception {
        GenerateMojo mojo = fixture();
        Path file = temp.resolve("topology.yml");
        topology(file, "host", "{user: {mode: internal, expose: true}}");
        module(mojo.classesDirectory.toPath(), "user", "");
        mojo.kubernetes = true;
        mojo.execute();
        Files.writeString(file, "version: [unclosed");
        assertFailure(mojo, "TL0085", "topology.yml");
        assertFalse(Files.exists(service(mojo, "host")));
        assertFalse(Files.exists(values(mojo, "host")));
        Files.delete(file);
        assertFailure(mojo, "TL0085", "topology.yml");
    }

    @Test
    void ac_topo_25_invalid_deployable_name_deletes_nothing_and_fails_cleanly() throws Exception {
        GenerateMojo mojo = fixture();
        Path outside = Files.createDirectories(temp.resolve("host/target/topolith")).resolve("x-service.yaml");
        Files.writeString(outside, "keep");
        topology(temp.resolve("topology.yml"), "host", "{}");
        for (String name : List.of("../x", "..\\x", "a/b")) {
            mojo.deployable = name;
            var failure = assertThrows(MojoFailureException.class, mojo::execute);
            assertTrue(failure.getMessage().contains("TL0085"), failure::getMessage);
            assertEquals("keep", Files.readString(outside));
        }
    }

    private Path service(GenerateMojo mojo, String name) {
        return mojo.buildDirectory.toPath().resolve("topolith/kubernetes/" + name + "-service.yaml");
    }

    private Path values(GenerateMojo mojo, String name) {
        return mojo.buildDirectory.toPath().resolve("topolith/helm/" + name + "-values.yaml");
    }

    private GenerateMojo fixture() throws Exception {
        var root = new MavenProject();
        root.setFile(temp.resolve("pom.xml").toFile());
        root.setExecutionRoot(true);
        var host = new MavenProject();
        host.setFile(temp.resolve("host/pom.xml").toFile());
        host.setArtifactId("host");
        var session = new MavenSession(null, null, new DefaultMavenExecutionRequest(),
                new DefaultMavenExecutionResult());
        session.setProjects(List.of(root, host));
        session.setCurrentProject(host);
        var mojo = new GenerateMojo();
        mojo.session = session;
        mojo.classesDirectory = temp.resolve("host/target/classes").toFile();
        mojo.runtimeClasspathElements = List.of(mojo.classesDirectory.toString());
        mojo.buildDirectory = temp.resolve("host/target").toFile();
        mojo.deployable = host.getArtifactId();
        return mojo;
    }

    private void topology(Path file, String deployable, String modules) throws Exception {
        Files.writeString(file, "version: 1\ndeployables:\n  " + deployable + ": {modules: " + modules + "}\n");
    }

    private void module(Path classes, String id, String requires) throws Exception {
        Path file = classes.resolve("META-INF/topolith/modules/" + id + ".properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "format-version=1\napi-version=1\nid=" + id + "\npackage=example." + id
                + "\nrequires=" + requires + "\n");
    }

    private MojoFailureException assertFailure(GenerateMojo mojo, String code, String module) {
        var failure = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(failure.getMessage().contains(code), failure::getMessage);
        assertTrue(failure.getMessage().contains(module), failure::getMessage);
        assertTrue(failure.getMessage().contains("topology.yml"), failure::getMessage);
        assertTrue(failure.getMessage().contains(". "), failure::getMessage);
        return failure;
    }

    private Path resource(GenerateMojo mojo) {
        return mojo.classesDirectory.toPath().resolve("META-INF/topolith/topology.properties");
    }

    private Properties load(Path file) throws Exception {
        var properties = new Properties();
        try (var in = Files.newInputStream(file)) { properties.load(in); }
        return properties;
    }
}
