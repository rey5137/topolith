package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.tooling.internal.AdoptionChecks;
import io.github.rey5137.topolith.tooling.internal.AdoptionChecks.MigrationHistory;
import io.github.rey5137.topolith.tooling.internal.BytecodeIndex;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Build-time adoption analysis (R-ADOPT-01). */
@Incubating
public final class AdoptionReport {
    private static final String BOOT = "Lorg/springframework/boot/autoconfigure/SpringBootApplication;";
    private static final String BOOT_CONFIGURATION = "Lorg/springframework/boot/SpringBootConfiguration;";

    private final String moduleId;
    private final String apiPackage;
    private final InputsSummary inputs;
    private final List<Diagnostic> diagnostics;
    private final List<Step> steps;
    private final MigrationHistory history;
    private final AdoptionApply.Plan applyPlan;

    AdoptionReport(String moduleId, String apiPackage, InputsSummary inputs, List<Diagnostic> diagnostics,
                   List<Step> steps) {
        this(moduleId, apiPackage, inputs, diagnostics, steps, new MigrationHistory(null, false, null, null), null);
    }

    private AdoptionReport(String moduleId, String apiPackage, InputsSummary inputs, List<Diagnostic> diagnostics,
                           List<Step> steps, MigrationHistory history, AdoptionApply.Plan applyPlan) {
        this.moduleId = moduleId;
        this.apiPackage = apiPackage;
        this.inputs = inputs;
        this.diagnostics = List.copyOf(diagnostics);
        this.steps = List.copyOf(steps);
        this.history = history;
        this.applyPlan = applyPlan;
    }

    public String moduleId() { return moduleId; }
    public String apiPackage() { return apiPackage; }
    public InputsSummary inputs() { return inputs; }
    public List<Diagnostic> diagnostics() { return diagnostics; }
    public List<Step> steps() { return steps; }

    /** Returns the report with an additional diagnostic from the goal that ran the analysis. */
    public AdoptionReport withDiagnostic(Diagnostic diagnostic) {
        var all = new ArrayList<>(diagnostics);
        all.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        return new AdoptionReport(moduleId, apiPackage, inputs, all, steps, history, applyPlan);
    }

    AdoptionApply.Plan applyPlan() { return applyPlan; }

    AdoptionReport withFinding(int stepNumber, Finding finding) {
        var updated = steps.stream().map(step -> {
            if (step.step() != stepNumber) return step;
            var all = new ArrayList<>(step.findings());
            all.add(finding);
            return new Step(step.step(), step.name(), Status.TODO, all);
        }).toList();
        return new AdoptionReport(moduleId, apiPackage, inputs, diagnostics, updated, history, applyPlan);
    }

    /** History-copy SQL, or {@code null} when no script can be generated. */
    public String historySql() { return history.sql(); }

    /** History-copy SQL for tools with migrations in the module directory after this run. */
    public String historySqlForReport(boolean migrationsMoved) {
        return migrationsMoved ? history.appliedSql() : history.existingSql();
    }

    /** Whether the analysis found scripts already under the module migration directory. */
    public boolean hasMovedScripts() { return history.hasMovedScripts(); }

    @Incubating
    public record Options(String apiPackage, String dialect) {
        public static Options defaults() { return new Options(null, null); }
    }

    @Incubating
    public record InputsSummary(int classes, int resources, int migrations, List<String> unreadable) {
        public InputsSummary {
            unreadable = unreadable.stream().distinct().sorted().toList();
        }
    }

    @Incubating
    public enum Status { DONE, TODO, NOT_APPLICABLE }

    @Incubating
    public record Step(int step, String name, Status status, List<Finding> findings) {
        public Step {
            findings = List.copyOf(findings);
        }
    }

    @Incubating
    public record Finding(String kind, Map<String, String> evidence, String message, String fix) {
        public Finding {
            evidence = Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
        }
    }

    /** Reads compiled reactor outputs and resources without loading application classes. */
    public static AdoptionReport analyze(List<Path> classPath, AdoptionPom effectivePom, String moduleId,
                                         Options options) throws IOException {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(effectivePom, "effectivePom");
        ClassPathModel model = ClassPathModel.readForAdoption(classPath);
        AdoptionPom pom = withInferredOutput(effectivePom, classPath);
        AdoptionReport report = analyzePackages(model, pom, moduleId, options);
        if (report.diagnostics.isEmpty() || looksLikePath(moduleId)) return report;
        var history = AdoptionChecks.migrationHistory(model, pom, moduleId, options.dialect(),
                new TreeSet<>(report.inputs.unreadable()));
        return new AdoptionReport(moduleId, report.apiPackage, report.inputs, report.diagnostics, report.steps,
                history, null);
    }

    private static AdoptionPom withInferredOutput(AdoptionPom pom, List<Path> classPath) {
        var missing = pom.projects().stream()
                .filter(project -> !"pom".equals(project.packaging()) && project.output() == null).toList();
        if (missing.size() != 1) return pom;
        var owned = pom.projects().stream().map(AdoptionPom.Project::output)
                .filter(Objects::nonNull).map(AdoptionReport::normalized).collect(Collectors.toSet());
        var candidates = classPath.stream().filter(Files::isDirectory).map(AdoptionReport::normalized)
                .filter(path -> !owned.contains(path)).distinct().toList();
        if (candidates.size() != 1) return pom;

        var project = missing.getFirst();
        var projects = new ArrayList<>(pom.projects());
        projects.set(projects.indexOf(project), new AdoptionPom.Project(project.artifactId(), project.packaging(),
                project.bootRepackage(), project.bootMainClass(), project.bootVersion(), project.compilerArguments(),
                project.resourceProperties(), project.dependencies(), candidates.getFirst()));
        return new AdoptionPom(projects, pom.bomBootVersion(), pom.bomOverrides());
    }

    private static AdoptionReport analyzePackages(ClassPathModel model, AdoptionPom effectivePom, String moduleId,
                                                  Options options) throws IOException {
        BytecodeIndex index = new BytecodeIndex(model);
        Map<String, ClassNode> classes = new TreeMap<>();
        Map<String, ClassPathModel.CompiledClass> firstEntries = new TreeMap<>();
        for (var compiled : model.classes()) {
            firstEntries.putIfAbsent(compiled.name(), compiled);
            ClassNode type = index.get(compiled.name());
            if (type != null) classes.put(type.name, type);
        }
        var projectOutputs = effectivePom.projects().stream().map(AdoptionPom.Project::output)
                .filter(Objects::nonNull).map(AdoptionReport::normalized).toList();
        Map<String, ClassNode> applicationClasses = new TreeMap<>();
        Map<Path, List<String>> outputPackages = new TreeMap<>();
        for (var compiled : model.classes()) {
            Path output = normalized(compiled.resource().entry());
            if (!projectOutputs.contains(output)) continue;
            ClassNode type = firstEntries.get(compiled.name()) == compiled
                    ? classes.get(compiled.name()) : index.read(compiled);
            if (type == null) continue;
            applicationClasses.putIfAbsent(type.name, type);
            if (!packageInfo(type)) {
                outputPackages.computeIfAbsent(output, unused -> new ArrayList<>()).add(packageName(type));
            }
        }
        var unreadable = new TreeSet<>(index.unreadableClasses());
        unreadable.addAll(model.unreadableMigrations());
        var inputs = new InputsSummary(model.classes().size(), model.resources().size(), model.migrations().size(),
                List.copyOf(unreadable));
        if (looksLikePath(moduleId)) {
            return unresolved("", null, inputs, "The module id is a path.", "Fix -Dtopolith.module.");
        }
        if (looksLikePath(options.apiPackage())) {
            return unresolved(moduleId, null, inputs, "The contract package is a path.",
                    "Fix -Dtopolith.adopt.api.");
        }
        List<String> packages = classes.values().stream().filter(type -> !packageInfo(type))
                .map(AdoptionReport::packageName).distinct().sorted().toList();
        var libraries = AdoptionChecks.moduleLibraries(effectivePom, moduleId);
        Path libraryOutput = libraries.size() == 1 && libraries.getFirst().output() != null
                ? normalized(libraries.getFirst().output()) : null;
        List<String> libraryPackages = libraryOutput == null ? List.of()
                : outputPackages.getOrDefault(libraryOutput, List.of()).stream().distinct().sorted().toList();
        List<String> libraryRoots = libraryRoots(libraryPackages, options.apiPackage());
        var declarations = declaredRoots(model, effectivePom, moduleId, index, firstEntries);
        List<String> roots = declarations.packages();
        if (roots.isEmpty()) {
            roots = libraryRoots.size() == 1 ? libraryRoots : applicationRoots(effectivePom, applicationClasses);
        }
        if (roots.size() != 1 || roots.getFirst().isEmpty() || !packages.contains(roots.getFirst())) {
            return unresolved(moduleId, options.apiPackage(), inputs,
                    "Cannot identify the root package for module '" + moduleId + "'. Candidates: " + roots + ".",
                    "Fix -Dtopolith.module.");
        }
        String root = roots.getFirst();
        String api = options.apiPackage();
        if (api == null) {
            List<String> candidates = packages.stream()
                    .filter(name -> name.startsWith(root + ".") && name.endsWith(".api")).toList();
            if (candidates.size() != 1) {
                return unresolved(moduleId, null, inputs,
                        "Cannot identify the contract package for module '" + moduleId + "' under '" + root
                                + "'. Candidates: " + candidates + ".", "Pass -Dtopolith.adopt.api.");
            }
            api = candidates.getFirst();
        } else if (!packages.contains(api)) {
            return unresolved(moduleId, api, inputs, "Contract package '" + api + "' holds no class.",
                    "Fix -Dtopolith.adopt.api.");
        }
        List<String> mains = applicationClasses.values().stream().filter(AdoptionReport::hasMain).map(type -> type.name)
                .toList();
        if (mains.isEmpty()) {
            mains = applicationClasses.values().stream().filter(AdoptionReport::bootApplication).map(type -> type.name)
                    .toList();
        }
        var checks = AdoptionChecks.analyze(model, index, effectivePom, moduleId, root, api, mains, unreadable,
                options.dialect());
        inputs = new InputsSummary(inputs.classes(), inputs.resources(), inputs.migrations() + checks.extraMigrations(),
                List.copyOf(unreadable));
        boolean libraryOwnsRoot = libraryPackages.contains(root)
                && (declarations.outputs().contains(libraryOutput) || libraryRoots.equals(List.of(root)));
        var owners = outputPackages.entrySet().stream().filter(entry -> entry.getValue().contains(root))
                .map(Map.Entry::getKey)
                .filter(output -> declarations.packages().isEmpty() || declarations.outputs().contains(output))
                .toList();
        Path descriptorOutput = null;
        if (libraries.isEmpty() && owners.size() == 1) descriptorOutput = owners.getFirst();
        if (libraryOwnsRoot) descriptorOutput = libraryOutput;
        var plan = new AdoptionApply.Plan(checks.descriptorMissing() ? root : null, descriptorOutput,
                checks.migrationMoves(), checks.referencesNeedingEdits());
        return new AdoptionReport(moduleId, api, inputs, List.of(), checks.steps(), checks.history(), plan);
    }

    private record DeclaredRoots(List<String> packages, List<Path> outputs) { }

    private static DeclaredRoots declaredRoots(ClassPathModel model, AdoptionPom pom, String moduleId,
                                                BytecodeIndex index,
                                                Map<String, ClassPathModel.CompiledClass> firstEntries)
            throws IOException {
        List<ModuleDescriptor> descriptors = model.modules().stream()
                .filter(module -> module.id().equals(moduleId)).toList();
        if (!descriptors.isEmpty()) {
            var outputs = new ArrayList<Path>();
            for (var descriptor : descriptors) {
                String source = descriptor.source();
                int separator = source.lastIndexOf("!/");
                if (separator >= 0) outputs.add(normalized(Path.of(source.substring(0, separator))));
            }
            return new DeclaredRoots(descriptors.stream().map(ModuleDescriptor::packageName).sorted().toList(),
                    outputs);
        }

        var libraryOutputs = pom.projects().stream()
                .filter(project -> moduleId.equals(project.artifactId()) || (moduleId + "-module")
                        .equals(project.artifactId()) && !project.bootRepackage())
                .map(AdoptionPom.Project::output).filter(Objects::nonNull)
                .map(path -> path.toAbsolutePath().normalize()).toList();
        // Before descriptors exist, only project outputs identified by the POM establish library or API ownership.
        var apiOutputs = pom.projects().stream()
                .filter(project -> project.artifactId().endsWith("-api") && project.output() != null)
                .map(project -> project.output().toAbsolutePath().normalize()).toList();
        var packages = new TreeSet<String>();
        var outputs = new ArrayList<Path>();
        for (var compiled : model.classes()) {
            if (!compiled.name().equals("package-info") && !compiled.name().endsWith("/package-info")) continue;
            Path output = normalized(compiled.resource().entry());
            if (libraryOutputs.isEmpty() ? apiOutputs.contains(output) : !libraryOutputs.contains(output)) continue;
            ClassNode type = firstEntries.get(compiled.name()) == compiled
                    ? index.get(compiled.name()) : index.read(compiled);
            if (type != null && moduleId.equals(BytecodeIndex.value(
                    BytecodeIndex.annotation(type, BytecodeIndex.MODULE), "id"))) {
                packages.add(packageName(type));
                outputs.add(output);
            }
        }
        return new DeclaredRoots(List.copyOf(packages), outputs);
    }

    private static List<String> applicationRoots(AdoptionPom pom, Map<String, ClassNode> classes) {
        List<String> configured = pom.projects().stream().map(AdoptionPom.Project::bootMainClass)
                .filter(name -> name != null && !name.isBlank()).distinct().sorted().toList();
        if (!configured.isEmpty()) {
            return configured.stream().map(name -> classes.get(name.replace('.', '/')))
                    .filter(Objects::nonNull).map(AdoptionReport::packageName).distinct().sorted().toList();
        }
        List<String> applications = classes.values().stream()
                .filter(AdoptionReport::bootApplication)
                .map(AdoptionReport::packageName).distinct().sorted().toList();
        if (!applications.isEmpty()) return applications;
        return classes.values().stream().filter(AdoptionReport::hasMain)
                .map(AdoptionReport::packageName).distinct().sorted().toList();
    }

    private static List<String> libraryRoots(List<String> packages, String api) {
        List<String> contracts = api == null ? packages.stream().filter(name -> name.endsWith(".api")).toList()
                : List.of(api);
        return packages.stream().filter(name -> !name.isEmpty())
                .filter(name -> contracts.stream().noneMatch(contract -> name.equals(contract)
                        || name.startsWith(contract + ".")))
                .filter(name -> packages.stream().noneMatch(parent -> name.startsWith(parent + "."))).toList();
    }

    private static Path normalized(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static boolean hasMain(ClassNode type) {
        int publicStatic = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        return type.methods.stream().anyMatch(method -> method.name.equals("main")
                && method.desc.equals("([Ljava/lang/String;)V") && (method.access & publicStatic) == publicStatic);
    }

    private static boolean bootApplication(ClassNode type) {
        return BytecodeIndex.annotation(type, BOOT) != null
                || BytecodeIndex.annotation(type, BOOT_CONFIGURATION) != null;
    }

    private static String packageName(ClassNode type) {
        return BytecodeIndex.pkg(type.name);
    }

    private static boolean packageInfo(ClassNode type) {
        return type.name.equals("package-info") || type.name.endsWith("/package-info");
    }

    private static boolean looksLikePath(String value) {
        return value != null && (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0);
    }

    private static AdoptionReport unresolved(String moduleId, String apiPackage, InputsSummary inputs, String message,
                                             String fix) {
        var diagnostic = new Diagnostic(TopolithCode.TL0097, message, fix);
        return new AdoptionReport(moduleId, apiPackage, inputs, List.of(diagnostic), List.of());
    }
}
