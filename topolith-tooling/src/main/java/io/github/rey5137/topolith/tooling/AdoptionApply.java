package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.internal.AdoptionChecks.MigrationMove;
import io.github.rey5137.topolith.tooling.internal.AdoptionChecks.MoveKind;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Applies the source changes that can be derived from the adoption analysis. */
@Incubating
public final class AdoptionApply {
    private AdoptionApply() { }

    record Plan(String rootPackage, Path descriptorOutput,
                List<MigrationMove> moves, List<String> referencesNeedingEdits) { }

    /** Source directories that produce a project's compiled output. */
    @Incubating
    public record Layout(List<Path> sources, List<Resources> resources) {
        public Layout {
            sources = List.copyOf(sources);
            resources = List.copyOf(resources);
        }
    }

    /** The resource directory and its build output prefix, if configured. */
    @Incubating
    public record Resources(Path directory, String prefix) {
        Path path(String resource) {
            String relative = resource;
            if (prefix != null && !prefix.isBlank()) {
                String parent = prefix.endsWith("/") ? prefix : prefix + "/";
                if (!resource.startsWith(parent)) return null;
                relative = resource.substring(parent.length());
            }
            Path base = directory.toAbsolutePath().normalize();
            Path path = base.resolve(relative).normalize();
            return path.startsWith(base) ? path : null;
        }
    }

    @Incubating
    public record Result(boolean migrationsMoved, AdoptionReport report) { }

    public static Result apply(AdoptionReport report, Map<Path, Layout> layouts) throws IOException {
        Plan plan = report.applyPlan();
        if (plan == null) return new Result(false, report);
        List<MigrationMove> moves = plan.moves();
        if (!moves.isEmpty() && !plan.referencesNeedingEdits().isEmpty()) {
            report = report.withFinding(5, new Finding("apply-skipped",
                    Map.of("references", String.join(", ", plan.referencesNeedingEdits())),
                    "Liquibase references need edits before moving the migrations.",
                    "Move the migrations and update the listed references manually."));
            moves = List.of();
        }
        Map<Path, Move> targets = new LinkedHashMap<>();
        var outputTargets = new HashSet<Path>();
        try {
            Descriptor descriptor = null;
            String root = plan.rootPackage();
            if (root != null) {
                String packagePath = root.replace('.', '/');
                var packages = layouts.values().stream().flatMap(layout -> layout.sources().stream())
                        .map(source -> source.toAbsolutePath().normalize().resolve(packagePath)).distinct()
                        .filter(Files::isDirectory).toList();
                if (packages.size() == 1
                        && containsPackage(layouts, plan.descriptorOutput(), packagePath, packages.getFirst())) {
                    descriptor = descriptor(report, root, packages.getFirst());
                } else {
                    boolean missing = packages.size() <= 1;
                    String message = missing ? "No selected project has the root package " + root
                            + " in its compile source roots."
                            : "Multiple selected compile source roots contain the root package " + root + ".";
                    if (packages.size() == 1 && plan.descriptorOutput() == null) {
                        message = "No single selected project output establishes ownership of the root package "
                                + root + ".";
                    }
                    String fix = missing ? "Run the goal on the owning project."
                            : "Run the goal on the owning project with a single source root for this package.";
                    report = report.withFinding(2, new Finding("apply-skipped", Map.of("package", root), message, fix));
                }
            }
            var planned = moves.stream().collect(Collectors.groupingBy(MigrationMove::output,
                    Collectors.mapping(MigrationMove::source, Collectors.toSet())));
            var unmapped = new TreeSet<String>();
            var candidates = new ArrayList<PreparedMove>();
            IOException sourceFailure = null;
            try {
                for (MigrationMove migration : moves) {
                    var layout = layout(layouts, migration.output(), migration.source());
                    Path source = prepareMove(layout.resources(), migration, candidates, unmapped);
                    String name = migration.source() + ".conf";
                    if (migration.kind() == MoveKind.FLYWAY_SCRIPT && !planned.get(migration.output()).contains(name)
                            && Files.exists(Path.of(source + ".conf"), NOFOLLOW_LINKS)) {
                        var extra = new MigrationMove(migration.output(), name, migration.target() + ".conf",
                                MoveKind.FILE);
                        prepareMove(layout.resources(), extra, candidates, unmapped);
                    }
                }
            } catch (IOException failure) {
                // Stale compiled resources can point to a source already moved to an occupied target.
                sourceFailure = failure;
            }
            if (!unmapped.isEmpty()) {
                report = report.withFinding(5, new Finding("apply-skipped",
                        Map.of("targets", String.join(", ", unmapped)),
                        "No unique resource root can supply the listed migration targets.",
                        "Move the migrations manually to a resource root that supplies those classpath paths."));
            } else {
                for (PreparedMove candidate : candidates) {
                    for (Path target : candidate.destinations()) requireVacant(target, candidate.name());
                    if (candidate.move() != null) {
                        addMove(targets, outputTargets, candidate.output(), candidate.move());
                    }
                }
            }
            if (sourceFailure != null) throw sourceFailure;
            write(descriptor, targets.values());
        } catch (FileAlreadyExistsException existing) {
            if (existing.getSuppressed().length != 0) throw existing;
            return new Result(false, report.withDiagnostic(new Diagnostic(TopolithCode.TL0098,
                    "Adoption target already exists: " + existing.getFile() + ".", "Clear the conflicting target.")));
        }
        return new Result(!targets.isEmpty(), report);
    }

    private static boolean containsPackage(Map<Path, Layout> layouts, Path output, String packagePath, Path target) {
        if (output == null) return false;
        return layouts.entrySet().stream().filter(entry -> entry.getKey().toAbsolutePath().normalize().equals(output))
                .flatMap(entry -> entry.getValue().sources().stream())
                .anyMatch(source -> source.toAbsolutePath().normalize().resolve(packagePath).equals(target));
    }

    private static void addMove(Map<Path, Move> targets, Set<Path> outputTargets, Path output, Move move)
            throws IOException {
        if (move.equals(targets.get(move.target()))) return;
        if (!outputTargets.add(output.resolve(move.name())) || targets.putIfAbsent(move.target(), move) != null) {
            throw new FileAlreadyExistsException(move.name());
        }
    }

    private static Descriptor descriptor(AdoptionReport report, String root, Path sourcePackage)
            throws IOException {
        String name = root.replace('.', '/') + "/package-info.java";
        Path target = sourcePackage.resolve("package-info.java");
        String contents = "@TopolithModule(id = \"" + report.moduleId() + "\", api = \"" + report.apiPackage() + "\")\n"
                + "package " + root + ";\n\nimport io.github.rey5137.topolith.annotation.TopolithModule;\n";
        // A repeat can still be reading the compiled output from before the first apply.
        if (Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.readString(target).equals(contents)) return null;
        requireVacant(target, name);
        return new Descriptor(target, name, contents);
    }

    private static Layout layout(Map<Path, Layout> layouts, Path output, String name) throws IOException {
        Layout layout = output == null && layouts.size() == 1 ? layouts.values().iterator().next()
                : output == null ? null : layouts.get(output.toAbsolutePath().normalize());
        if (layout == null) throw new IOException("Cannot identify the source layout for " + name);
        return layout;
    }

    private static Path prepareMove(List<Resources> resources, MigrationMove migration,
                                    List<PreparedMove> candidates, Set<String> unmapped) throws IOException {
        var destinations = resources.stream().map(root -> root.path(migration.target()))
                .filter(Objects::nonNull).distinct().toList();
        Resources root;
        try {
            root = sourceRoot(resources, migration.source());
        } catch (IOException failure) {
            candidates.add(new PreparedMove(migration.output(), migration.target(), destinations, null));
            throw failure;
        }
        Path source = root.path(migration.source());
        Path target = root.path(migration.target());
        if (target == null && destinations.size() == 1) target = destinations.getFirst();
        if (target == null) {
            unmapped.add(migration.target());
        } else {
            candidates.add(new PreparedMove(migration.output(), migration.target(), destinations,
                    new Move(source, target, migration.target())));
        }
        return source;
    }

    private static Resources sourceRoot(List<Resources> resources, String name) throws IOException {
        var sources = resources.stream().filter(root -> root.path(name) != null).toList();
        var present = sources.stream().filter(root -> Files.exists(root.path(name), NOFOLLOW_LINKS))
                .toList();
        if (present.size() > 1) throw new IOException("Multiple source files match " + name);
        if (present.isEmpty()) {
            throw new IOException("Migration source is missing: " + name);
        }
        Resources root = present.getFirst();
        if (!Files.isRegularFile(root.path(name), NOFOLLOW_LINKS)) {
            throw new IOException("Migration source is not a regular file: " + name);
        }
        return root;
    }

    private static void requireVacant(Path target, String name) throws IOException {
        if (Files.exists(target, NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(name);
        for (Path parent = target.getParent(); parent != null; parent = parent.getParent()) {
            if (Files.exists(parent, NOFOLLOW_LINKS) && !Files.isDirectory(parent)) {
                throw new FileAlreadyExistsException(name);
            }
        }
    }

    private static void write(Descriptor descriptor, Iterable<Move> moves) throws IOException {
        List<Path> directories = new ArrayList<>();
        List<Move> completed = new ArrayList<>();
        boolean wroteDescriptor = false;
        try {
            for (Move move : moves) {
                createDirectories(move.target().getParent(), directories);
                try {
                    Files.move(move.source(), move.target());
                } catch (FileAlreadyExistsException concurrent) {
                    throw new FileAlreadyExistsException(move.name());
                }
                completed.add(move);
            }
            if (descriptor != null) {
                createDirectories(descriptor.target().getParent(), directories);
                try {
                    Files.createFile(descriptor.target());
                    wroteDescriptor = true;
                } catch (FileAlreadyExistsException concurrent) {
                    throw new FileAlreadyExistsException(descriptor.name());
                }
                Files.writeString(descriptor.target(), descriptor.contents());
            }
        } catch (IOException failure) {
            if (wroteDescriptor) remove(descriptor.target(), failure);
            for (Move move : completed.reversed()) {
                try {
                    Files.move(move.target(), move.source());
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            for (Path directory : directories.reversed()) remove(directory, failure);
            throw failure;
        }
    }

    private static void createDirectories(Path directory, List<Path> created) throws IOException {
        if (Files.isDirectory(directory)) return;
        createDirectories(directory.getParent(), created);
        Files.createDirectory(directory);
        created.add(directory);
    }

    private static void remove(Path path, IOException failure) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException rollback) {
            failure.addSuppressed(rollback);
        }
    }

    private record Descriptor(Path target, String name, String contents) { }
    private record Move(Path source, Path target, String name) { }
    private record PreparedMove(Path output, String name, List<Path> destinations, Move move) { }
}
