package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.tooling.AdoptionPom;
import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Status;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Checklist checks shared by the adoption report renderings (R-ADOPT-02). */
@Incubating
public final class AdoptionChecks {
    private AdoptionChecks() { }

    @Incubating
    public record Result(List<Step> steps, MigrationHistory history, int extraMigrations,
                         boolean descriptorMissing, List<MigrationMove> migrationMoves,
                         List<String> referencesNeedingEdits) { }

    public record MigrationHistory(String sql, boolean hasMovedScripts, String existingSql, String appliedSql) { }

    @Incubating
    public record MigrationMove(Path output, String source, String target, MoveKind kind) { }

    @Incubating
    public enum MoveKind { FILE, FLYWAY_SCRIPT }

    public static MigrationHistory migrationHistory(ClassPathModel model, AdoptionPom pom, String id, String dialect,
                                                     Set<String> unreadable) throws IOException {
        var resources = model.resources().stream().filter(resource -> Files.isDirectory(resource.entry())).toList();
        var history = AdoptionMigrations.check(resources, pom, id, dialect, unreadable).history();
        return history.hasMovedScripts() ? history : new MigrationHistory(null, false, null, null);
    }

    public static List<AdoptionPom.Project> moduleLibraries(AdoptionPom pom, String id) {
        return pom.projects().stream().filter(project -> !"pom".equals(project.packaging()))
                .filter(project -> (id + "-module").equals(project.artifactId()) && !project.bootRepackage()).toList();
    }

    public static Result analyze(ClassPathModel model, BytecodeIndex index, AdoptionPom pom, String id, String root,
                                 String api, List<String> mains, Set<String> unreadable, String dialect)
            throws IOException {
        var projects = pom.projects().stream().filter(project -> !"pom".equals(project.packaging())).toList();
        var libraries = moduleLibraries(pom, id);
        var runners = projects.stream()
                .filter(project -> (id + "-service").equals(project.artifactId()) && project.bootRepackage()).toList();
        var library = selectedProject(projects, libraries);
        Path output = library == null ? null : library.output();
        if (output == null && libraries.size() == 1) {
            String packageInfo = root.replace('.', '/') + "/package-info";
            var entries = model.classes().stream().filter(type -> type.name().equals(packageInfo))
                    .filter(type -> Files.isDirectory(type.resource().entry()))
                    .map(type -> type.resource().entry()).distinct().toList();
            if (entries.size() == 1) output = entries.getFirst();
        }

        Path libraryOutput = output;
        var resources = model.resources().stream().filter(resource -> belongsTo(resource.entry(), libraryOutput))
                .toList();
        var classes = model.classes().stream().filter(type -> belongsTo(type.resource().entry(), libraryOutput))
                .map(ClassPathModel.CompiledClass::name).distinct().sorted().toList();
        var resourceProperties = library == null ? Map.<String, String>of() : library.resourceProperties();
        Path runnerOutput = runners.size() == 1 ? runners.getFirst().output() : null;
        var applicationResources = model.resources().stream()
                .filter(resource -> applicationEntry(resource.entry(), libraryOutput, runnerOutput)).toList();
        var applicationClasses = model.classes().stream()
                .filter(type -> applicationEntry(type.resource().entry(), libraryOutput, runnerOutput))
                .map(ClassPathModel.CompiledClass::name).distinct().sorted().toList();
        var migrations = AdoptionMigrations.check(applicationResources, pom, id, dialect, unreadable);
        String packageInfoName = root.replace('.', '/') + "/package-info";
        var packageInfo = classes.contains(packageInfoName) ? index.get(packageInfoName) : null;
        var declaration = packageInfo == null ? null : BytecodeIndex.annotation(packageInfo, BytecodeIndex.MODULE);
        boolean declared = id.equals(BytecodeIndex.value(declaration, "id"));
        var steps = List.of(layout(projects, libraries, runners, id, api, mains),
                descriptor(library, id, root, declared),
                AdoptionConfiguration.check(resources, resourceProperties, id, unreadable),
                AdoptionPersistence.check(index, classes, root, id), migrations.step(),
                index.adoptionPaths(applicationClasses, id, api), AdoptionBoot.check(pom));
        return new Result(steps, migrations.history(), migrations.extraInputs(), !declared,
                migrations.moves(), migrations.referencesNeedingEdits());
    }

    private static boolean applicationEntry(Path entry, Path libraryOutput, Path runnerOutput) {
        return belongsTo(entry, libraryOutput) || runnerOutput != null && belongsTo(entry, runnerOutput);
    }

    private static AdoptionPom.Project selectedProject(List<AdoptionPom.Project> projects,
                                                       List<AdoptionPom.Project> libraries) {
        if (libraries.size() == 1) return libraries.getFirst();
        if (projects.size() == 1) return projects.getFirst();
        var applications = projects.stream().filter(AdoptionPom.Project::bootRepackage).toList();
        return libraries.isEmpty() && applications.size() == 1 ? applications.getFirst() : null;
    }

    private static boolean belongsTo(Path entry, Path output) {
        return output == null ? Files.isDirectory(entry)
                : entry.toAbsolutePath().normalize().equals(output.toAbsolutePath().normalize());
    }

    private static Step layout(List<AdoptionPom.Project> projects, List<AdoptionPom.Project> libraries,
                               List<AdoptionPom.Project> runners, String id, String api, List<String> mains) {
        boolean applicable = projects.stream().anyMatch(AdoptionPom.Project::bootRepackage);
        List<Finding> findings = List.of();
        if (applicable && (libraries.size() != 1 || runners.size() != 1)) {
            String library = id + "-module";
            String runner = id + "-service";
            String contracts = id + "-api";
            var configured = projects.stream().filter(AdoptionPom.Project::bootRepackage)
                    .map(AdoptionPom.Project::bootMainClass).filter(Objects::nonNull)
                    .filter(name -> !name.isBlank() && !name.contains("/") && !name.contains("\\"))
                    .distinct().sorted().toList();
            String main = String.join(", ", configured.isEmpty()
                    ? mains.stream().map(name -> name.replace('/', '.')).toList() : configured);
            findings = List.of(finding("library-and-runner",
                    "Split the Boot application into the Topolith reactor layout.",
                    "Put contracts from " + api + " in " + contracts + ", the implementation in " + library
                            + " without Boot repackage, and the main class in " + runner + " with Boot repackage.",
                    "module", library, "runner", runner, "api", contracts, "class", main));
        }
        return step(1, "Library and runner", applicable, findings);
    }

    private static Step descriptor(AdoptionPom.Project library, String id, String root, boolean declared) {
        String option = "-Atopolith.apiVersion";
        boolean versioned = library != null && library.compilerArguments().stream()
                .anyMatch(argument -> argument.startsWith(option + "=")
                        && !argument.substring(option.length() + 1).isBlank());
        if (declared && versioned) return step(2, "Descriptor", true, List.of());

        String message;
        String fix;
        if (!declared && !versioned) {
            message = "The root package declaration and the processor API version are missing.";
            fix = "Declare @TopolithModule for " + id + " in " + root + " and set " + option + "=<version>.";
        } else if (!declared) {
            message = "The root package has no @TopolithModule declaration for " + id + ".";
            fix = "Declare @TopolithModule in " + root + ".";
        } else {
            message = "The annotation processor has no API version.";
            fix = "Set " + option + "=<version> for the module.";
        }
        return step(2, "Descriptor", true, List.of(finding("descriptor", message, fix,
                "package", root, "processor-option", option)));
    }

    static Step step(int number, String name, boolean applicable, List<Finding> findings) {
        Status status = findings.isEmpty() ? applicable ? Status.DONE : Status.NOT_APPLICABLE : Status.TODO;
        return new Step(number, name, status, findings);
    }

    static Finding finding(String kind, String message, String fix, String... evidence) {
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < evidence.length; i += 2) values.put(evidence[i], evidence[i + 1]);
        return new Finding(kind, values, message, fix);
    }
}
