package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.ModuleGraph;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology.ModuleConfig;
import io.github.rey5137.topolith.spring.boot.internal.RunnerModuleConfiguration;
import org.springframework.aot.AotDetector;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceInfo;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NativeDetector;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.UrlResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** Loads defaults from each active module's own classpath root (R-CONF-01). */
final class ModuleConfiguration implements RunnerModuleConfiguration {
    private static final String DIRECTORY = "config/modules/";
    private static final List<String> EXTENSIONS = List.of(".properties", ".yml", ".yaml");
    private static final Set<String> RESERVED_PREFIXES = Set.of(
            "spring", "server", "management", "logging", "debug", "trace", "topolith");
    private static final String SELECTION = "topolithModuleConfigSelection";

    private ModuleConfiguration() {
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        ConfigurableEnvironment environment = context.getEnvironment();
        if (selection(environment) == null) {
            load(environment, context.getClassLoader(), Set.of(), null, NativeDetector.inNativeImage());
        }
    }

    static void load(ConfigurableEnvironment environment, ClassLoader loader, Set<String> hostRoots, String mainRoot,
            boolean nativeImage) {
        var sources = environment.getPropertySources();
        sources.stream().filter(ModuleSource.class::isInstance).map(PropertySource::getName).toList()
                .forEach(sources::remove);

        Binder binder = Binder.get(environment);
        String standalone = TopologyResolver.standalone(environment);
        Map<String, String> modes = new TreeMap<>();
        Set<String> shipsConfiguration = new TreeSet<>();
        List<ModuleSource> selected = new ArrayList<>();
        String[] activeProfiles = environment.getActiveProfiles();
        List<String> profiles = Arrays.asList(activeProfiles.length == 0 ? environment.getDefaultProfiles()
                : activeProfiles).reversed();
        if (nativeImage) {
            var inventory = NativeModuleConfiguration.read(loader);
            inventory.modules().forEach(id -> modes.put(id, mode(binder, standalone, id)));
            for (var module : inventory.candidates().entrySet()) {
                String id = module.getKey();
                if (active(modes.get(id))) {
                    // The recorded inventory already leaves out files that longer ids own (D-267).
                    loadModule(id, profiles, Set.of(), path -> NativeModuleConfiguration.resource(loader, path,
                            module.getValue().get(path)), selected);
                }
            }
        } else {
            Collection<ModuleDescriptor> modules;
            if (AotDetector.useGeneratedArtifacts()) {
                // A generated JVM host looks the recorded ids up by name instead of enumerating descriptor
                // directories. Every recorded id keeps its selection mode, even when its descriptor is now missing.
                List<String> recorded = NativeModuleConfiguration.read(loader).modules();
                modules = DescriptorDiscovery.runtime(loader, Set.copyOf(recorded)).modules();
                recorded.forEach(id -> modes.put(id, mode(binder, standalone, id)));
            } else {
                modules = ModuleGraph.of(DescriptorDiscovery.discover(loader).modules()).modules();
            }
            var resolver = new PathMatchingResourcePatternResolver(loader);
            DescriptorDiscovery.checkApplicationConfiguration(resolver, modules, hostRoots);
            for (ModuleDescriptor module : modules) {
                String id = module.id();
                modes.put(id, mode(binder, standalone, id));
            }
            shipsConfiguration.addAll(checkConfiguration(resolver, modules, mainRoot));
            for (ModuleDescriptor module : inHostOrder(modules, modes)) {
                String root = root(module, mainRoot);
                loadModule(module.id(), profiles, longerIds(module.id(), root, modules, mainRoot),
                        path -> resource(loader, root, path), selected);
            }
        }
        for (ModuleSource source : selected) {
            if (sources.contains(DefaultPropertiesPropertySource.NAME)) {
                sources.addBefore(DefaultPropertiesPropertySource.NAME, source);
            } else {
                sources.addLast(source);
            }
        }
        // Replace in place: a repeated run must not move the selection ahead of sources Boot attached first.
        if (modes.isEmpty()) {
            sources.remove(SELECTION);
        } else if (sources.contains(SELECTION)) {
            sources.replace(SELECTION, new Selection(modes, shipsConfiguration, selected, mainRoot));
        } else {
            sources.addFirst(new Selection(modes, shipsConfiguration, selected, mainRoot));
        }
    }

    static void checkModes(Environment environment, ClassLoader loader, Collection<ModuleDescriptor> modules,
            ModuleConfig recorded) {
        Selection selection = selection(environment);
        Binder binder = Binder.get(environment);
        String standalone = TopologyResolver.standalone(environment);
        Set<String> shipsConfiguration = new TreeSet<>();
        if (recorded != null) {
            recorded.presence().forEach((id, present) -> {
                if (present) {
                    shipsConfiguration.add(id);
                }
            });
        } else if (selection != null) {
            shipsConfiguration.addAll(selection.shipsConfiguration);
        } else {
            var resolver = new PathMatchingResourcePatternResolver(loader);
            shipsConfiguration.addAll(checkConfiguration(resolver, modules, null));
        }
        List<Diagnostic> problems = new ArrayList<>();
        for (String id : shipsConfiguration) {
            String activated = mode(binder, standalone, id);
            if (selection == null && !active(activated)) {
                continue;
            }
            String selected = selection == null ? "<not selected>" : selection.modes.getOrDefault(id, "<absent>");
            if (!selected.equals(activated)) {
                String advice = selection == null
                        ? "Use SpringApplication or a Topolith runner helper to load module configuration."
                        : "Set topolith.modules." + id + ".mode before module configuration selection.";
                problems.add(new Diagnostic(TopolithCode.TL0095, "module '" + id + "' has mode '" + selected
                        + "' at module configuration selection and '" + activated + "' at context refresh.", advice));
            }
        }
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    static ModuleConfig capture(Topology topology, Environment environment) {
        var resolver = new PathMatchingResourcePatternResolver();
        String mainRoot = mainRoot(environment);
        Map<String, Boolean> presence = new TreeMap<>();
        Map<String, List<String>> inventory = new TreeMap<>();
        var modules = topology.graph().modules();
        for (ModuleDescriptor module : modules) {
            String id = module.id();
            List<String> paths = candidates(resolver, module, modules, mainRoot);
            presence.put(id, !paths.isEmpty());
            if (active(topology.mode(id).id())) {
                inventory.put(id, paths);
            }
        }
        Map<String, List<String>> selected = selected(environment);
        return new ModuleConfig(presence, inventory, List.copyOf(selected.keySet()), selected);
    }

    static Map<String, List<String>> selected(Environment environment) {
        Selection selection = selection(environment);
        return selection == null ? Map.of() : selection.selected;
    }

    static String mainRoot(Environment environment) {
        Selection selection = selection(environment);
        return selection == null ? null : selection.mainRoot;
    }

    private static Selection selection(Environment environment) {
        return environment instanceof ConfigurableEnvironment configurable
                && configurable.getPropertySources().get(SELECTION) instanceof Selection selection ? selection : null;
    }

    private static boolean active(String mode) {
        return Mode.INTERNAL.id().equals(mode) || Mode.LOOPBACK.id().equals(mode);
    }

    private static String mode(Binder binder, String standalone, String id) {
        String value = binder.bind(TopologyResolver.MODES + "." + id + ".mode", String.class)
                .orElse(id.equals(standalone) ? Mode.INTERNAL.id() : "<absent>");
        return Mode.parse(value).map(Mode::id).orElse(value);
    }

    private static List<String> candidates(PathMatchingResourcePatternResolver resolver, ModuleDescriptor module,
            Collection<ModuleDescriptor> modules, String mainRoot) {
        String root = root(module, mainRoot);
        String id = module.id();
        Set<String> longer = longerIds(id, root, modules, mainRoot);
        Set<String> paths = new TreeSet<>();
        try {
            // Start at the classpath root so a JAR need not have directory entries for config/modules.
            for (var resource : resolver.getResources(root + "?onfig/modules/" + id + "*")) {
                String name = resource.getFilename();
                if (candidate(id, name, longer)) {
                    String path = DIRECTORY + name;
                    if (root.equals(DescriptorDiscovery.root(resource.getURL().toExternalForm(), path))) {
                        paths.add(path);
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot inventory module configuration for '" + id + "' in " + root, e);
        }
        return List.copyOf(paths);
    }

    private static Set<String> checkConfiguration(PathMatchingResourcePatternResolver resolver,
            Collection<ModuleDescriptor> modules, String mainRoot) {
        Set<String> shipsConfiguration = new TreeSet<>();
        for (ModuleDescriptor module : modules) {
            if (!candidates(resolver, module, modules, mainRoot).isEmpty()) {
                shipsConfiguration.add(module.id());
            }
        }
        checkMisplacedConfiguration(resolver, modules, shipsConfiguration, mainRoot);
        return shipsConfiguration;
    }

    private static void checkMisplacedConfiguration(PathMatchingResourcePatternResolver resolver,
            Collection<ModuleDescriptor> modules, Set<String> shipsConfiguration, String mainRoot) {
        var withoutConfiguration = modules.stream().filter(module -> !shipsConfiguration.contains(module.id()))
                .toList();
        if (withoutConfiguration.isEmpty()) {
            return;
        }
        try {
            // Start at classpath roots so jars without directory entries can contribute matches.
            var resources = resolver.getResources("classpath*:?onfig/modules/*");
            for (ModuleDescriptor module : withoutConfiguration) {
                String id = module.id();
                String root = root(module, mainRoot);
                Set<String> longer = longerIds(id, root, modules, mainRoot);
                Set<String> misplaced = new TreeSet<>();
                for (var resource : resources) {
                    String name = resource.getFilename();
                    if (candidate(id, name, longer) && resource.isReadable()) {
                        String url = resource.getURL().toExternalForm();
                        String path = DIRECTORY + name;
                        String resourceRoot = DescriptorDiscovery.root(url, path);
                        if (url.equals(resourceRoot + path) && !root.equals(resourceRoot)
                                && !owned(name, resourceRoot, modules, mainRoot)) {
                            misplaced.add(url);
                        }
                    }
                }
                if (!misplaced.isEmpty()) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0096,
                            "Module '" + id + "' has module configuration outside its root " + root + ": " + misplaced,
                            "Move the module configuration to " + root + DIRECTORY + "."));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot check for misplaced module configuration", e);
        }
    }

    private static boolean owned(String name, String root, Collection<ModuleDescriptor> modules, String mainRoot) {
        return modules.stream().anyMatch(module -> candidate(module.id(), name, Set.of())
                && root.equals(root(module, mainRoot)));
    }

    private static boolean candidate(String id, String name, Set<String> longer) {
        return name != null && EXTENSIONS.stream().anyMatch(ext -> variantOf(id, name, ext))
                && !claimed(baseName(name), longer);
    }

    private static String baseName(String name) {
        return name.substring(0, name.lastIndexOf('.'));
    }

    /** Longer ids in the same configuration root own their own files (D-267). */
    private static Set<String> longerIds(String id, String root, Collection<ModuleDescriptor> modules,
            String mainRoot) {
        Set<String> longer = new TreeSet<>();
        for (ModuleDescriptor other : modules) {
            if (other.id().startsWith(id + "-") && root.equals(root(other, mainRoot))) {
                longer.add(other.id());
            }
        }
        return longer;
    }

    /** Whether a resource base name is a longer id's file rather than a profile variant (D-267). */
    private static boolean claimed(String name, Set<String> longer) {
        return longer.stream().anyMatch(other -> name.equals(other) || name.startsWith(other + "-"));
    }

    static String root(ModuleDescriptor module, String mainRoot) {
        String descriptorRoot = DescriptorDiscovery.root(module.source(), DescriptorDiscovery.MODULES);
        return TopologyEnvironmentPostProcessor.isRepackagedArchiveRoot(descriptorRoot, mainRoot)
                ? mainRoot : descriptorRoot;
    }

    private static boolean variantOf(String id, String name, String extension) {
        return name.equals(id + extension) || name.startsWith(id + "-") && name.endsWith(extension)
                && name.length() > id.length() + 1 + extension.length();
    }

    static List<ModuleDescriptor> inHostOrder(Iterable<ModuleDescriptor> modules, Map<String, String> modes) {
        Map<String, ModuleDescriptor> active = new TreeMap<>();
        for (ModuleDescriptor module : modules) {
            if (active(modes.get(module.id()))) {
                active.put(module.id(), module);
            }
        }
        List<ModuleDescriptor> ordered = new ArrayList<>();
        Set<String> remaining = new HashSet<>(active.keySet());
        while (!remaining.isEmpty()) {
            var next = active.values().stream().filter(module -> remaining.contains(module.id()))
                    .filter(module -> Collections.disjoint(module.requires(), remaining)).findFirst()
                    .orElseThrow(() -> {
                        ModuleGraph.of(active.values());
                        return new IllegalStateException("Cannot order active modules");
                    });
            ordered.add(next);
            remaining.remove(next.id());
        }
        return ordered;
    }

    static UrlResource resource(ClassLoader loader, String root, String path) throws IOException {
        for (URL url : Collections.list(loader.getResources(path))) {
            if (root.equals(DescriptorDiscovery.root(url.toExternalForm(), path))) {
                return new UrlResource(url);
            }
        }
        return null;
    }

    private interface ResourceLookup {
        UrlResource find(String path) throws IOException;
    }

    private static void loadModule(String id, List<String> profiles, Set<String> longer, ResourceLookup resources,
            List<ModuleSource> selected) {
        List<String> names = new ArrayList<>();
        profiles.stream().map(profile -> id + "-" + profile).filter(name -> !claimed(name, longer))
                .forEach(names::add);
        names.add(id);
        for (String name : names) {
            for (String extension : EXTENSIONS) {
                loadCandidate(id, DIRECTORY + name + extension, resources, selected);
            }
        }
    }

    private static void loadCandidate(String id, String path, ResourceLookup resources, List<ModuleSource> selected) {
        try {
            UrlResource resource = resources.find(path);
            if (resource != null) {
                loadResource(id, path, resource, selected);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load configuration '" + path + "' for module '" + id + "'", e);
        }
    }

    private static void loadResource(String id, String path, UrlResource resource, List<ModuleSource> selected)
            throws IOException {
        String name = "topolith module config '" + id + "' [" + path + "]";
        var loader = path.endsWith(".properties") ? new PropertiesPropertySourceLoader()
                : new YamlPropertySourceLoader();
        List<PropertySource<?>> documents = loader.load(name, resource);
        String prefix = id + ".";
        boolean reserved = RESERVED_PREFIXES.contains(id);
        for (PropertySource<?> document : documents) {
            for (String key : ((OriginTrackedMapPropertySource) document).getPropertyNames()) {
                if (reserved || !key.startsWith(prefix)) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0093,
                            "Module configuration '" + path + "' at " + resource.getURL()
                                    + " sets disallowed key '" + key + "'.",
                            "Move '" + key + "' to the runner's or host's configuration."));
                }
            }
        }
        if (path.endsWith(".properties") || documents.isEmpty()) {
            Map<String, Object> entries = new LinkedHashMap<>();
            documents.forEach(document -> entries.putAll(((OriginTrackedMapPropertySource) document).getSource()));
            selected.add(new ModuleSource(id, path, name, entries));
            return;
        }
        for (int index = documents.size() - 1; index >= 0; index--) {
            String documentName = index == 0 ? name : name + " (document " + (index + 1) + ")";
            var document = (OriginTrackedMapPropertySource) documents.get(index);
            selected.add(new ModuleSource(id, path, documentName, document.getSource()));
        }
    }

    private static final class ModuleSource extends MapPropertySource
            implements OriginLookup<String>, PropertySourceInfo {
        private final OriginTrackedMapPropertySource loaded;
        private final String module;
        private final String path;

        ModuleSource(String module, String path, String name, Map<String, Object> source) {
            super(name, source);
            this.module = module;
            this.path = path;
            this.loaded = new OriginTrackedMapPropertySource(name, source, true);
        }

        @Override
        public Object getProperty(String name) {
            return loaded.getProperty(name);
        }

        @Override
        public Origin getOrigin(String name) {
            return loaded.getOrigin(name);
        }

        @Override
        public boolean isImmutable() {
            return loaded.isImmutable();
        }
    }

    /** Selection metadata has no environment keys, even for modules that contribute defaults. */
    private static final class Selection extends MapPropertySource {
        private final Map<String, String> modes;
        private final Set<String> shipsConfiguration;
        private final String mainRoot;
        private final Map<String, List<String>> selected;

        Selection(Map<String, String> modes, Set<String> shipsConfiguration, List<ModuleSource> sources,
                String mainRoot) {
            super(SELECTION, Map.of());
            this.modes = Map.copyOf(modes);
            this.shipsConfiguration = Set.copyOf(shipsConfiguration);
            this.mainRoot = mainRoot;
            Map<String, Set<String>> byModule = new LinkedHashMap<>();
            sources.forEach(source -> byModule.computeIfAbsent(source.module, key -> new LinkedHashSet<>())
                    .add(source.path));
            Map<String, List<String>> ordered = new LinkedHashMap<>();
            byModule.forEach((id, paths) -> ordered.put(id, List.copyOf(paths)));
            this.selected = Collections.unmodifiableMap(ordered);
        }
    }
}
