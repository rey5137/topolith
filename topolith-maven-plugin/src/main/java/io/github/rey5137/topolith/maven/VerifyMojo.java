package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.BytecodeIndex;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/** Verifies Topolith module descriptors against compiled classes. */
@Incubating
@Mojo(name = "verify", defaultPhase = LifecyclePhase.VERIFY, threadSafe = true,
        requiresDependencyResolution = ResolutionScope.COMPILE)
public final class VerifyMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    File classesDirectory;

    @Parameter(defaultValue = "${project.compileClasspathElements}", readonly = true, required = true)
    List<String> compileClasspathElements;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        Path output = classesDirectory.toPath();
        Path directory = output.resolve("META-INF/topolith/modules");
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<String> problems = new ArrayList<>();
        List<Path> classpath = compileClasspathElements.stream().map(Path::of).toList();
        try {
            BytecodeIndex index = new BytecodeIndex(output, classpath);
            Map<String, Set<String>> owners = apiOwners(output, classpath);
            try (var files = Files.list(directory)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".properties")).sorted().toList()) {
                    try (var in = Files.newInputStream(file)) {
                        check(Descriptors.parseModule(file.toString(), in), index, owners, problems);
                    }
                }
            }
        } catch (IOException | IllegalArgumentException | TopolithException e) {
            throw new MojoExecutionException("Cannot verify Topolith descriptors: " + e.getMessage(), e);
        }
        if (!problems.isEmpty()) {
            throw new MojoFailureException(String.join(System.lineSeparator(), problems));
        }
    }

    private void check(ModuleDescriptor module, BytecodeIndex index, Map<String, Set<String>> owners,
            List<String> problems) throws IOException {
        String root = module.packageName();
        var info = index.localClasses().get(root.replace('.', '/') + "/package-info");
        var declaration = info == null ? null : BytecodeIndex.annotation(info, BytecodeIndex.MODULE);
        boolean packageExists = index.localClasses().values().stream()
                .anyMatch(node -> BytecodeIndex.inside(node, root));
        for (var node : index.localClasses().values()) {
            var annotation = BytecodeIndex.annotation(node, BytecodeIndex.MODULE);
            if (node.name.endsWith("/package-info") && module.id().equals(BytecodeIndex.value(annotation, "id"))
                    && !BytecodeIndex.values(annotation, "api").contains(BytecodeIndex.pkg(node.name))
                    && !BytecodeIndex.pkg(node.name).equals(root)) {
                mismatch(module, "package", "compiled declaration=" + BytecodeIndex.pkg(node.name)
                        + ", descriptor=" + root, problems);
            }
        }
        if (!packageExists) {
            mismatch(module, "package", "no compiled classes in " + root, problems);
        }
        // D-110: annotation-listed factory contracts supplement inferred implementations.
        Set<String> listed = BytecodeIndex.values(declaration, "provides");
        if (declaration == null) {
            // A hand-written descriptor can declare factory contracts without a module annotation.
            for (String name : module.provides()) {
                if (index.contract(index.get(name.replace('.', '/')), module.apiPackages())) {
                    listed.add(name);
                }
            }
        }
        for (String name : new TreeSet<>(listed)) {
            if (!index.contract(index.get(name.replace('.', '/')), module.apiPackages())) {
                listed.remove(name);
                mismatch(module, "provides", "not a compiled API contract: " + name, problems);
            }
        }
        Set<String> provides = index.provides(root, module.apiPackages(), listed);
        if (!provides.equals(module.provides())) {
            mismatch(module, "provides", "compiled=" + provides + ", descriptor=" + module.provides(), problems);
        }
        if (declaration != null && !BytecodeIndex.values(declaration, "requires").equals(module.requires())) {
            mismatch(module, "requires", "compiled annotation=" + BytecodeIndex.values(declaration, "requires")
                    + ", descriptor=" + module.requires(), problems);
        }
        Set<String> dependencies = new TreeSet<>();
        for (String reference : index.references(root, module.apiPackages())) {
            dependencies.addAll(owners.getOrDefault(reference, Set.of()));
        }
        dependencies.remove(module.id());
        dependencies.removeAll(module.requires());
        dependencies.removeAll(module.optional());
        for (String missing : dependencies) {
            mismatch(module, "requires", "missing module " + missing, problems);
        }
        Set<String> publishes = index.publishes(root, module.apiPackages());
        Set<String> published = new TreeSet<>(publishes);
        published.addAll(module.publishes());
        for (String name : published) {
            var node = index.get(name.replace('.', '/'));
            String kind = node == null ? null : BytecodeIndex.disallowedKind(node);
            if (kind != null) {
                problems.add(new Diagnostic(TopolithCode.TL0068, "Event '" + name + "' in module '" + module.id()
                        + "' is " + kind + ".", "Mark only a record or a final, concrete top-level or static nested"
                        + " class with @TopolithEvent: events are routed by exact class (D-204).").toString());
            }
        }
        if (!publishes.equals(module.publishes())) {
            mismatch(module, "publishes", "compiled=" + publishes + ", descriptor=" + module.publishes(), problems);
        }
        Set<String> audiences = index.audiences(root);
        if (!audiences.equals(module.audiences())) {
            mismatch(module, "audiences", "compiled=" + audiences + ", descriptor=" + module.audiences(), problems);
        }
    }

    private static void mismatch(ModuleDescriptor module, String field, String detail, List<String> problems) {
        problems.add(new Diagnostic(TopolithCode.TL0066,
                "Module '" + module.id() + "' field " + field + ": " + detail,
                "Update the descriptor or compiled classes so this field matches.").toString());
    }

    private static Map<String, Set<String>> apiOwners(Path output, List<Path> classpath) throws IOException {
        Map<String, Set<String>> owners = new HashMap<>();
        for (Path entry : classpath) {
            if (entry.toAbsolutePath().normalize().equals(output.toAbsolutePath().normalize())) {
                continue;
            }
            if (Files.isDirectory(entry)) {
                Path directory = entry.resolve("META-INF/topolith/apis");
                if (Files.isDirectory(directory)) {
                    try (var files = Files.list(directory)) {
                        for (Path file : files.filter(p -> p.toString().endsWith(".properties")).sorted().toList()) {
                            try (var in = Files.newInputStream(file)) {
                                add(owners, Descriptors.parseApi(file.toString(), in));
                            }
                        }
                    }
                }
            } else if (Files.isRegularFile(entry)) {
                try (JarFile jar = new JarFile(entry.toFile())) {
                    for (var file : jar.stream().filter(e -> e.getName().startsWith("META-INF/topolith/apis/")
                            && e.getName().endsWith(".properties")).toList()) {
                        try (var in = jar.getInputStream(file)) {
                            add(owners, Descriptors.parseApi(entry + "!/" + file.getName(), in));
                        }
                    }
                }
            }
        }
        return owners;
    }

    private static void add(Map<String, Set<String>> owners, ApiDescriptor api) {
        for (String pkg : api.apiPackages()) {
            owners.computeIfAbsent(pkg, key -> new TreeSet<>()).add(api.id());
        }
    }
}
