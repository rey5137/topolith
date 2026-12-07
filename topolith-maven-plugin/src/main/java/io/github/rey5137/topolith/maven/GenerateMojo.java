package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.tooling.internal.topology.TopologyFile;
import io.github.rey5137.topolith.tooling.internal.topology.TopologyGeneration;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/**
 * Generates topology properties after compilation, including host-defined module descriptors (D-245).
 * The default topology.yml is relative to {@code session.getTopLevelProject().getBasedir()}.
 */
@Incubating
@Mojo(name = "generate", defaultPhase = LifecyclePhase.PROCESS_CLASSES, threadSafe = true,
        requiresDependencyResolution = ResolutionScope.RUNTIME)
public final class GenerateMojo extends AbstractMojo {
    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    MavenSession session;

    @Parameter(property = "topolith.topology.file")
    File topologyFile;

    @Parameter(property = "topolith.deployable", defaultValue = "${project.artifactId}", required = true)
    String deployable;

    @Parameter(property = "topolith.kubernetes", defaultValue = "false")
    boolean kubernetes;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    File buildDirectory;

    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    File classesDirectory;

    @Parameter(defaultValue = "${project.runtimeClasspathElements}", readonly = true, required = true)
    List<String> runtimeClasspathElements;

    @Parameter(defaultValue = "${project.packaging}", readonly = true, required = true)
    String packaging = "jar";

    static Path topologyPath(MavenSession session, File override) {
        return override == null ? session.getTopLevelProject().getBasedir().toPath().resolve("topology.yml")
                : override.toPath();
    }

    static List<Path> runtimeClassPath(Path classes, List<String> runtimeElements, boolean includeClasses) {
        var classPath = new LinkedHashSet<Path>();
        classPath.add(classes);
        runtimeElements.stream().map(Path::of).forEach(classPath::add);
        if (!includeClasses) classPath.remove(classes);
        return List.copyOf(classPath);
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if ("pom".equals(packaging)) {
            getLog().info("Skipping topology generation: pom packaging has no classes; run with -pl <host>.");
            return;
        }
        Path file = topologyPath(session, topologyFile);
        try {
            Path classes = classesDirectory.toPath();
            Files.deleteIfExists(classes.resolve("META-INF/topolith/topology.properties"));
            Path topolithBuild = buildDirectory.toPath().resolve("topolith");
            if (TopologyGeneration.canHaveKubernetesOutput(deployable)) {
                Files.deleteIfExists(topolithBuild.resolve("kubernetes").resolve(deployable + "-service.yaml"));
                Files.deleteIfExists(topolithBuild.resolve("helm").resolve(deployable + "-values.yaml"));
            }
            TopologyFile topology = TopologyFile.read(file);
            topology.deployable(deployable);
            var classPath = runtimeClassPath(classes, runtimeClasspathElements, Files.exists(classes));
            Path topolithDirectory = kubernetes ? topolithBuild : null;
            Path output = TopologyGeneration.write(topology, deployable, ClassPathModel.read(classPath), classes,
                    topolithDirectory);
            getLog().info("Generated topology for '" + deployable + "': " + output);
        } catch (TopolithException failure) {
            throw new MojoFailureException(failure.getMessage(), failure);
        } catch (IOException failure) {
            throw new MojoExecutionException("Could not generate topology from '" + file + "' for deployable '"
                    + deployable + "'", failure);
        }
    }
}
