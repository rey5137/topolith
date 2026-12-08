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
import org.springframework.aot.AotDetector;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceInfo;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.UrlResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** Loads defaults from each active module's own classpath root (R-CONF-01). */
final class ModuleConfiguration {
    private static final String DIRECTORY = "config/modules/";
    private static final List<String> EXTENSIONS = List.of(".properties", ".yml");
    private static final Set<String> RESERVED_PREFIXES = Set.of(
            "spring", "server", "management", "logging", "debug", "trace", "topolith");
    private static final String SELECTION = "topolithModuleConfigSelection";

    private ModuleConfiguration() {
    }

    static void load(ConfigurableEnvironment environment, ClassLoader loader, Set<String> hostRoots,
            boolean nativeImage) {
        var sources = environment.getPropertySources();
        sources.stream().filter(ModuleSource.class::isInstance).map(PropertySource::getName).toList()
                .forEach(sources::remove);

        Binder binder = Binder.get(environment);
        String standalone = TopologyResolver.standalone(environment);
        Map<String, String> modes = new TreeMap<>();
        Set<String> shipsConfiguration = new TreeSet<>();
        List<ModuleSource> selected = new ArrayList<>();
        List<String> profiles = Arrays.asList(environment.getActiveProfiles()).reversed();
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
                recorded.forEach(id -> modes.put(id, mode(binder, standalone, id)));
                modules = DescriptorDiscovery.runtime(loader, Set.copyOf(recorded)).modules();
            } else {
                modules = ModuleGraph.of(DescriptorDiscovery.discover(loader).modules()).modules();
            }
            var resolver = new PathMatchingResourcePatternResolver(loader);
            DescriptorDiscovery.checkApplicationConfiguration(resolver, modules, hostRoots);
            for (ModuleDescriptor module : modules) {
                String id = module.id();
                modes.put(id, mode(binder, standalone, id));
                if (!candidates(resolver, module, modules).isEmpty()) {
                    shipsConfiguration.add(id);
                }
            }
            for (ModuleDescriptor module : inHostOrder(modules, modes)) {
                loadModule(module.id(), profiles, longerIds(module, modules), path -> resource(loader, module, path),
                        selected);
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
            sources.replace(SELECTION, new Selection(modes, shipsConfiguration, selected));
        } else {
            sources.addFirst(new Selection(modes, shipsConfiguration, selected));
        }
    }

    static void checkModes(Environment environment, ModuleConfig recorded) {
        Selection selection = selection(environment);
        if (selection == null) {
            return;
        }
        Set<String> shipsConfiguration = new TreeSet<>();
        if (recorded == null) {
            shipsConfiguration.addAll(selection.shipsConfiguration);
        } else {
            recorded.presence().forEach((id, present) -> {
                if (present) {
                    shipsConfiguration.add(id);
                }
            });
        }
        Binder binder = Binder.get(environment);
        String standalone = TopologyResolver.standalone(environment);
        List<Diagnostic> problems = new ArrayList<>();
        for (String id : shipsConfiguration) {
            String selected = selection.modes.getOrDefault(id, "<absent>");
            String activated = mode(binder, standalone, id);
            if (!selected.equals(activated)) {
                problems.add(new Diagnostic(TopolithCode.TL0095, "module '" + id + "' has mode '" + selected
                        + "' at module configuration selection and '" + activated + "' at context refresh.",
                        "Set topolith.modules." + id + ".mode before module configuration selection."));
            }
        }
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    static ModuleConfig capture(Topology topology, Environment environment) {
        var resolver = new PathMatchingResourcePatternResolver();
        Map<String, Boolean> presence = new TreeMap<>();
        Map<String, List<String>> inventory = new TreeMap<>();
        var modules = topology.graph().modules();
        for (ModuleDescriptor module : modules) {
            String id = module.id();
            List<String> paths = candidates(resolver, module, modules);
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
            Collection<ModuleDescriptor> modules) {
        String root = root(module);
        String id = module.id();
        Set<String> longer = longerIds(module, modules);
        Set<String> paths = new TreeSet<>();
        try {
            // Start at the classpath root so a JAR need not have directory entries for config/modules.
            for (var resource : resolver.getResources(root + "?onfig/modules/" + id + "*")) {
                String name = resource.getFilename();
                if (name != null && EXTENSIONS.stream().anyMatch(ext -> variantOf(id, name, ext))
                        && !claimed(name.substring(0, name.lastIndexOf('.')), longer)) {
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

    /** The ids in {@code module}'s descriptor root that extend its id, and so own their own files (D-267). */
    private static Set<String> longerIds(ModuleDescriptor module, Collection<ModuleDescriptor> modules) {
        String root = root(module);
        Set<String> longer = new TreeSet<>();
        for (ModuleDescriptor other : modules) {
            if (other.id().startsWith(module.id() + "-") && root.equals(root(other))) {
                longer.add(other.id());
            }
        }
        return longer;
    }

    /** Whether a resource base name is a longer id's file rather than a profile variant (D-267). */
    private static boolean claimed(String name, Set<String> longer) {
        return longer.stream().anyMatch(other -> name.equals(other) || name.startsWith(other + "-"));
    }

    private static String root(ModuleDescriptor module) {
        return DescriptorDiscovery.root(module.source(), DescriptorDiscovery.MODULES);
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
                    .filter(module -> Collections.disjoint(module.requires(), remaining)).findFirst().orElseThrow();
            ordered.add(next);
            remaining.remove(next.id());
        }
        return ordered;
    }

    static UrlResource resource(ClassLoader loader, ModuleDescriptor module, String path) throws IOException {
        String root = root(module);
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
        private final Map<String, List<String>> selected;

        Selection(Map<String, String> modes, Set<String> shipsConfiguration, List<ModuleSource> sources) {
            super(SELECTION, Map.of());
            this.modes = Map.copyOf(modes);
            this.shipsConfiguration = Set.copyOf(shipsConfiguration);
            Map<String, Set<String>> byModule = new LinkedHashMap<>();
            sources.forEach(source -> byModule.computeIfAbsent(source.module, key -> new LinkedHashSet<>())
                    .add(source.path));
            Map<String, List<String>> ordered = new LinkedHashMap<>();
            byModule.forEach((id, paths) -> ordered.put(id, List.copyOf(paths)));
            this.selected = Collections.unmodifiableMap(ordered);
        }
    }
}
