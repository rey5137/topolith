package io.github.rey5137.topolith.maven;

import io.github.rey5137.topolith.tooling.AdoptionApply;
import io.github.rey5137.topolith.tooling.AdoptionPom;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.DefaultProjectBuildingRequest;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.ProjectBuilder;
import org.apache.maven.project.ProjectBuildingException;
import org.codehaus.plexus.util.xml.Xpp3Dom;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

final class AdoptionMavenModel {
    private static final String BOOT = "org.springframework.boot";
    private static final String CONFIG_NAME = "spring.config.name";

    private AdoptionMavenModel() { }

    static Map<Path, AdoptionApply.Layout> layouts(List<MavenProject> projects) {
        Map<Path, AdoptionApply.Layout> layouts = new LinkedHashMap<>();
        for (MavenProject project : projects) {
            var build = project.getBuild();
            if ("pom".equals(project.getPackaging()) || build.getOutputDirectory() == null) continue;
            var resources = build.getResources().stream().map(resource -> new AdoptionApply.Resources(
                    Path.of(resource.getDirectory()), resource.getTargetPath())).distinct().toList();
            Path output = Path.of(build.getOutputDirectory()).toAbsolutePath().normalize();
            var sources = project.getCompileSourceRoots().stream().map(Path::of).toList();
            layouts.put(output, new AdoptionApply.Layout(sources, resources));
        }
        return layouts;
    }

    static AdoptionPom read(List<MavenProject> reactor, MavenSession session, PluginDescriptor plugin,
                            ProjectBuilder builder) throws IOException, ProjectBuildingException {
        List<AdoptionPom.Project> projects = new ArrayList<>();
        for (MavenProject project : reactor) projects.add(readProject(project));
        if (projects.stream().noneMatch(project -> project.bootVersion() != null)) {
            return new AdoptionPom(projects, null, List.of());
        }
        MavenProject bom = reactor.stream().filter(project -> "topolith-bom".equals(project.getArtifactId())
                && plugin.getGroupId().equals(project.getGroupId()) && plugin.getVersion().equals(project.getVersion()))
                .findFirst().orElse(null);
        if (bom == null) {
            var artifact = new DefaultArtifact(plugin.getGroupId(), "topolith-bom", plugin.getVersion(), null,
                    "pom", null, new DefaultArtifactHandler("pom"));
            var request = new DefaultProjectBuildingRequest(session.getProjectBuildingRequest());
            request.setResolveDependencies(false);
            bom = builder.build(artifact, request).getProject();
        }
        return new AdoptionPom(projects, bootVersion(bom), managed(bom).stream()
                .map(dependency -> dependency(dependency, false)).toList());
    }

    private static AdoptionPom.Project readProject(MavenProject project) throws IOException {
        Plugin boot = project.getPlugin(BOOT + ":spring-boot-maven-plugin");
        Xpp3Dom bootConfig = boot == null ? null : (Xpp3Dom) boot.getConfiguration();
        String mainClass = value(bootConfig, "mainClass");
        boolean repackage = false;
        if (boot != null) {
            for (var execution : boot.getExecutions()) {
                if (!execution.getGoals().contains("repackage") || "none".equals(execution.getPhase())) continue;
                Xpp3Dom config = (Xpp3Dom) execution.getConfiguration();
                String skip = value(config, "skip");
                if (Boolean.parseBoolean(skip == null ? value(bootConfig, "skip") : skip)) continue;
                repackage = true;
                if (value(config, "mainClass") != null) mainClass = value(config, "mainClass");
            }
        }
        String output = project.getBuild().getOutputDirectory();
        String configName = project.getProperties().getProperty(CONFIG_NAME);
        return new AdoptionPom.Project(project.getArtifactId(), project.getPackaging(), repackage, mainClass,
                bootVersion(project), compilerArguments(project),
                configName == null ? Map.of() : Map.of(CONFIG_NAME, configName), dependencies(project),
                output == null ? null : Path.of(output));
    }

    private static List<String> compilerArguments(MavenProject project) {
        Plugin compiler = project.getPlugin("org.apache.maven.plugins:maven-compiler-plugin");
        if (compiler == null) return List.of();
        List<String> arguments = new ArrayList<>();
        addCompilerArguments(arguments, (Xpp3Dom) compiler.getConfiguration());
        for (var execution : compiler.getExecutions()) {
            if (execution.getGoals().contains("compile") && !"none".equals(execution.getPhase())) {
                addCompilerArguments(arguments, (Xpp3Dom) execution.getConfiguration());
            }
        }
        return arguments;
    }

    private static void addCompilerArguments(List<String> arguments, Xpp3Dom config) {
        if (config == null) return;
        String argument = value(config, "compilerArgument");
        if (argument != null) arguments.add(argument);
        Xpp3Dom args = config.getChild("compilerArgs");
        if (args != null) {
            for (Xpp3Dom arg : args.getChildren()) {
                if (arg.getValue() != null) arguments.add(arg.getValue());
            }
        }
        Xpp3Dom options = config.getChild("compilerArguments");
        String apiVersion = value(options, "Atopolith.apiVersion");
        if (apiVersion != null) arguments.add("-Atopolith.apiVersion=" + apiVersion);
    }

    private static String value(Xpp3Dom config, String key) {
        Xpp3Dom child = config == null ? null : config.getChild(key);
        return child == null ? null : child.getValue();
    }

    private static String bootVersion(MavenProject project) {
        return managed(project).stream().filter(d -> BOOT.equals(d.getGroupId())
                && "spring-boot".equals(d.getArtifactId())).map(Dependency::getVersion).findFirst().orElseGet(() -> {
            for (var parent = project.getParent(); parent != null; parent = parent.getParent()) {
                if (BOOT.equals(parent.getGroupId()) && ("spring-boot-starter-parent".equals(parent.getArtifactId())
                        || "spring-boot-dependencies".equals(parent.getArtifactId()))) return parent.getVersion();
            }
            return null;
        });
    }

    private static List<Dependency> managed(MavenProject project) {
        var management = project.getDependencyManagement();
        return management == null ? List.of() : management.getDependencies();
    }

    private static List<AdoptionPom.Dependency> dependencies(MavenProject project) throws IOException {
        Map<String, AdoptionPom.Dependency> dependencies = new LinkedHashMap<>();
        for (Dependency dependency : project.getDependencies()) {
            dependencies.put(dependency.getManagementKey(), dependency(dependency, false));
        }
        for (Artifact artifact : project.getArtifacts()) {
            String key = artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getType();
            if (artifact.hasClassifier()) key += ":" + artifact.getClassifier();
            dependencies.put(key, new AdoptionPom.Dependency(artifact.getGroupId(), artifact.getArtifactId(),
                    artifact.getVersion(), artifact.getScope(), declaresDriver(artifact.getFile())));
        }
        return List.copyOf(dependencies.values());
    }

    private static AdoptionPom.Dependency dependency(Dependency dependency, boolean driver) {
        return new AdoptionPom.Dependency(dependency.getGroupId(), dependency.getArtifactId(),
                dependency.getVersion(), dependency.getScope(), driver);
    }

    private static boolean declaresDriver(File file) throws IOException {
        if (file == null || !file.getName().endsWith(".jar") || !Files.isRegularFile(file.toPath())) return false;
        try (JarFile jar = new JarFile(file)) {
            return jar.getJarEntry("META-INF/services/java.sql.Driver") != null;
        }
    }
}
