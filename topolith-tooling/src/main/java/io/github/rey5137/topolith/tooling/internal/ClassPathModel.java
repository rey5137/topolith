package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.core.Incubating;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.internal.BaselineRoots;
import io.github.rey5137.topolith.core.internal.MigrationTableNames;

/** Host inputs read without loading or initializing application classes (R-REP-01). */
@Incubating
public record ClassPathModel(List<ModuleDescriptor> modules, List<ApiDescriptor> apis,
                             List<Baseline> baselines, List<Migration> migrations,
                             List<CompiledClass> classes, List<Resource> resources) {
    private static final String MODULES = "META-INF/topolith/modules/";

    public ClassPathModel {
        modules = List.copyOf(modules);
        apis = List.copyOf(apis);
        baselines = List.copyOf(baselines);
        migrations = List.copyOf(migrations);
        classes = List.copyOf(classes);
        resources = List.copyOf(resources);
    }

    /** Paths of the migrations whose XML, YAML or JSON does not parse, so they contribute no tables. */
    public List<String> unreadableMigrations() {
        return migrations.stream().filter(migration -> MigrationTables.read(migration).isEmpty())
                .map(Migration::path).distinct().sorted().toList();
    }

    public record Baseline(String source, String moduleId, Set<BoundaryBaseline.Violation> violations,
                           Set<BoundaryBaseline.TablePair> tables, boolean acceptedRoot) {
        public Baseline {
            violations = Set.copyOf(violations);
            tables = Set.copyOf(tables);
        }

        public Baseline(String source, String moduleId, Set<BoundaryBaseline.Violation> violations) {
            this(source, moduleId, violations, Set.of(), false);
        }
    }

    /** Selects the baseline that startup would accept for the caller of a recorded SQL hit (D-63). */
    Set<BoundaryBaseline.TablePair> recordedBaseline(String module) {
        String name = BoundaryBaseline.resource(module);
        Baseline accepted = null;
        for (Baseline baseline : baselines) {
            if (!module.equals(baseline.moduleId()) || !baseline.source().endsWith("!/" + name)) continue;
            if (!baseline.acceptedRoot()) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                        "Baseline '" + baseline.source() + "' is not in the descriptor root of module '" + module
                                + "' or in a directory root without a module descriptor.",
                        "Remove the copy, or regenerate it in the module's own build with "
                                + "TopolithBaseline.generate(...)."));
            }
            if (accepted != null && !accepted.source().equals(baseline.source())) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                        "Baseline of module '" + module + "' exists twice: " + accepted.source()
                                + " and " + baseline.source() + ".",
                        "Keep one copy; baselines are never merged."));
            }
            accepted = baseline;
        }
        return accepted == null ? Set.of() : accepted.tables();
    }

    /** moduleId is null for scripts outside {@code db/modules/<id>/}. */
    public record Migration(String source, String path, String moduleId, String text) { }

    public record CompiledClass(Resource resource, String name, boolean hostOutput) {
        public String source() { return resource.source(); }
        public byte[] bytes() throws IOException { return resource.bytes(); }
    }

    /** A source reference; bytes are opened only when requested and no jar handle is retained. */
    public record Resource(Path entry, String path) {
        public String source() { return entry + "!/" + path; }

        public byte[] bytes() throws IOException {
            if (Files.isDirectory(entry)) return Files.readAllBytes(entry.resolve(path));
            try (JarFile jar = new JarFile(entry.toFile()); var in = jar.getInputStream(jar.getJarEntry(path))) {
                return in.readAllBytes();
            }
        }
    }

    /** Class-path order is retained; entries within each directory or jar are sorted by resource name. */
    public static ClassPathModel read(List<Path> classPath) throws IOException {
        return read(classPath, new Reader(false));
    }

    /** Keeps competing module descriptors available for the adoption diagnostic (R-ADOPT-01). */
    public static ClassPathModel readForAdoption(List<Path> classPath) throws IOException {
        return read(classPath, new Reader(true));
    }

    private static ClassPathModel read(List<Path> classPath, Reader reader) throws IOException {
        for (Path entry : classPath) {
            if (Files.isDirectory(entry)) {
                Path root = entry.toRealPath();
                try (var paths = Files.walk(root)) {
                    for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                        String name = root.relativize(path).toString().replace('\\', '/');
                        reader.add(new Resource(entry, name), true);
                    }
                }
            } else {
                try (JarFile jar = new JarFile(entry.toFile())) {
                    for (var file : jar.stream().filter(e -> !e.isDirectory())
                            .sorted(java.util.Comparator.comparing(java.util.jar.JarEntry::getName)).toList()) {
                        reader.add(new Resource(entry, file.getName()), false);
                    }
                }
            }
        }
        return new ClassPathModel(reader.modules, reader.apis, reader.readBaselines(), reader.migrations,
                reader.classes, reader.resources);
    }

    private static final class Reader {
        private final boolean adoption;
        private final List<ModuleDescriptor> modules = new ArrayList<>();
        private final List<ApiDescriptor> apis = new ArrayList<>();
        private final Map<Path, Set<String>> descriptorFiles = new LinkedHashMap<>();
        private final List<Resource> baselineFiles = new ArrayList<>();
        private final List<Migration> migrations = new ArrayList<>();
        private final List<CompiledClass> classes = new ArrayList<>();
        private final List<Resource> resources = new ArrayList<>();

        private Reader(boolean adoption) {
            this.adoption = adoption;
        }

        private void add(Resource resource, boolean hostOutput) throws IOException {
            String name = resource.path();
            if (name.startsWith("META-INF/versions/") || name.equals("module-info.class")
                    || name.endsWith("/module-info.class")) return;
            String source = resource.source();
            if (name.startsWith(MODULES) && name.endsWith(".properties")) {
                String file = name.substring(MODULES.length());
                if (!file.contains("/")) {
                    descriptorFiles.computeIfAbsent(resource.entry(), ignored -> new LinkedHashSet<>()).add(file);
                }
                ModuleDescriptor descriptor = Descriptors.parseModule(source,
                        new ByteArrayInputStream(resource.bytes()));
                if (adoption) {
                    if (!modules.contains(descriptor)) modules.add(descriptor);
                } else {
                    unique(modules, descriptor, descriptor.id(), modules.stream()
                            .filter(existing -> existing.id().equals(descriptor.id())).findFirst().orElse(null));
                }
            } else if (name.startsWith("META-INF/topolith/apis/") && name.endsWith(".properties")) {
                if (adoption) return;
                ApiDescriptor descriptor = Descriptors.parseApi(source, new ByteArrayInputStream(resource.bytes()));
                unique(apis, descriptor, descriptor.id(), apis.stream()
                        .filter(existing -> existing.id().equals(descriptor.id())).findFirst().orElse(null));
            } else if (name.startsWith(BoundaryBaseline.DIRECTORY)) {
                if (!adoption) baselineFiles.add(resource);
            } else if (name.endsWith(".class")) {
                classes.add(new CompiledClass(resource, name.substring(0, name.length() - 6), hostOutput));
            } else {
                resources.add(resource);
                if (migration(name)) {
                    migrations.add(new Migration(source, name, MigrationTableNames.moduleOf(name),
                            new String(resource.bytes(), StandardCharsets.UTF_8)));
                }
            }
        }

        private List<Baseline> readBaselines() throws IOException {
            List<Baseline> baselines = new ArrayList<>();
            for (Resource resource : baselineFiles) {
                String id = resource.path().substring(BoundaryBaseline.DIRECTORY.length());
                if (id.endsWith(".txt")) id = id.substring(0, id.length() - 4);
                Set<String> descriptors = descriptorFiles.getOrDefault(resource.entry(), Set.of());
                boolean acceptedRoot = BaselineRoots.accepts(descriptors.contains(id + ".properties"),
                        Files.isDirectory(resource.entry()), () -> !descriptors.isEmpty());
                var baseline = BoundaryBaseline.readContents(new ByteArrayInputStream(resource.bytes()),
                        resource.source());
                baselines.add(new Baseline(resource.source(), id, baseline.violations(), baseline.tables(),
                        acceptedRoot));
            }
            return baselines;
        }

        private static <T> void unique(List<T> descriptors, T descriptor, String id, T existing) {
            if (existing == null) descriptors.add(descriptor);
            else if (!existing.equals(descriptor)) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0006,
                        "Conflicting descriptors declare id '" + id + "'.",
                        "Keep one descriptor content for each id on the host class path."));
            }
        }

    }

    static boolean migration(String name) {
        return name.startsWith("db/") && migrationFormat(name);
    }

    static boolean migrationFormat(String name) {
        return MigrationTableNames.supported(name);
    }
}
