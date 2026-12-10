package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.tooling.AdoptionPom;
import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class AdoptionBoot {
    private AdoptionBoot() { }

    static Step check(AdoptionPom pom) {
        var projects = pom.projects().stream()
                .filter(project -> project.bootVersion() != null && !project.bootVersion().isBlank())
                .sorted(Comparator.comparing(AdoptionPom.Project::artifactId)).toList();
        Map<String, String> managed = new HashMap<>();
        for (var dependency : pom.bomOverrides()) managed.put(coordinate(dependency), dependency.version());
        List<Finding> findings = new ArrayList<>();
        for (var project : projects) {
            String boot = project.bootVersion();
            String bom = pom.bomBootVersion();
            if (bom != null && !major(boot).equals(major(bom))) {
                findings.add(AdoptionChecks.finding("boot-major", "Boot major differs in " + project.artifactId() + ".",
                        "Align the Spring Boot major with topolith-bom.", "boot", boot, "bom-boot", bom));
            }
        }
        if (!projects.isEmpty()) {
            for (var project : pom.projects().stream()
                    .sorted(Comparator.comparing(AdoptionPom.Project::artifactId)).toList()) {
                for (var dependency : project.dependencies().stream()
                        .sorted(Comparator.comparing(AdoptionBoot::coordinate)).toList()) {
                    var artifact = coordinate(dependency);
                    var version = managed.get(artifact);
                    if (version != null && dependency.version() != null && !version.equals(dependency.version())) {
                        findings.add(AdoptionChecks.finding("bom-override",
                                "topolith-bom changes the managed version in " + project.artifactId() + ".",
                                "Check compatibility with the version managed by topolith-bom.",
                                "artifact", artifact, "resolved", dependency.version(), "managed", version));
                    }
                }
            }
        }
        return AdoptionChecks.step(7, "Boot version", !projects.isEmpty(), findings);
    }

    private static String coordinate(AdoptionPom.Dependency dependency) {
        return dependency.groupId() + ":" + dependency.artifactId();
    }

    private static String major(String version) {
        return version.split("[.-]", 2)[0];
    }
}
