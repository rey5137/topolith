package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Incubating;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Effective reactor values supplied by the caller (R-ADOPT-01).
 * The BOM overrides carry the managed versions from {@code topolith-bom}.
 */
@Incubating
public record AdoptionPom(List<Project> projects, String bomBootVersion, List<Dependency> bomOverrides) {
    public AdoptionPom {
        projects = List.copyOf(projects);
        bomOverrides = List.copyOf(bomOverrides);
    }

    /** The output identifies the project's class-path entry, when supplied. */
    @Incubating
    public record Project(String artifactId, String packaging, boolean bootRepackage, String bootMainClass,
                          String bootVersion, List<String> compilerArguments, Map<String, String> resourceProperties,
                          List<Dependency> dependencies, Path output) {
        public Project(String artifactId, String packaging, boolean bootRepackage, String bootMainClass,
                       String bootVersion, List<String> compilerArguments, Map<String, String> resourceProperties,
                       List<Dependency> dependencies) {
            this(artifactId, packaging, bootRepackage, bootMainClass, bootVersion, compilerArguments,
                    resourceProperties, dependencies, null);
        }

        public Project {
            compilerArguments = List.copyOf(compilerArguments);
            resourceProperties = Map.copyOf(resourceProperties);
            dependencies = List.copyOf(dependencies);
        }
    }

    /** The driver marker records a JDBC service declaration in the resolved artifact, when known. */
    @Incubating
    public record Dependency(String groupId, String artifactId, String version, String scope,
                             boolean declaresJdbcDriver) {
        public Dependency(String groupId, String artifactId, String version, String scope) {
            this(groupId, artifactId, version, scope, false);
        }
    }
}
