package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if ("pom".equals(packaging)) {
            getLog().info("Skipping topology generation: pom packaging has no classes; run with -pl <host>.");
            return;
        }
        Path file = topologyPath(session, topologyFile);
        try {
            Files.deleteIfExists(classesDirectory.toPath().resolve("META-INF/topolith/topology.properties"));
            TopologyFile topology = TopologyFile.read(file);
            topology.deployable(deployable);
            var classPath = new ArrayList<Path>();
            if (Files.exists(classesDirectory.toPath())) classPath.add(classesDirectory.toPath());
            runtimeClasspathElements.stream().map(Path::of).filter(path -> !path.equals(classesDirectory.toPath()))
                    .filter(path -> !classPath.contains(path)).forEach(classPath::add);
            Path output = TopologyGeneration.write(topology, deployable, ClassPathModel.read(classPath),
                    classesDirectory.toPath());
            getLog().info("Generated topology for '" + deployable + "': " + output);
        } catch (TopolithException failure) {
            throw new MojoFailureException(failure.getMessage(), failure);
        } catch (IOException failure) {
            throw new MojoExecutionException("Could not generate topology from '" + file + "' for deployable '"
                    + deployable + "'", failure);
        }
    }
}
