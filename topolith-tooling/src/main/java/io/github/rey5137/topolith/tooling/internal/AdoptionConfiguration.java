package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

final class AdoptionConfiguration {
    private static final String CONFIG_NAME = "spring.config.name";
    private static final String CONFIG = "config/";

    private AdoptionConfiguration() { }

    static Step check(List<ClassPathModel.Resource> resources, Map<String, String> pomProperties, String id,
                      Set<String> unreadable) throws IOException {
        var application = new LinkedHashMap<ClassPathModel.Resource, Map<String, Set<String>>>();
        var names = new TreeSet<String>();
        addNames(names, pomProperties.get(CONFIG_NAME));
        for (var resource : resources) {
            if (!applicationFile(resource.path())) continue;
            var values = read(resource, unreadable);
            application.put(resource, values);
            if (!resource.path().contains("/")) {
                values.getOrDefault(CONFIG_NAME, Set.of()).forEach(value -> addNames(names, value));
            }
        }
        for (var resource : resources) {
            if (!application.containsKey(resource)
                    && names.stream().anyMatch(name -> namedFile(resource.path(), name))) {
                application.put(resource, read(resource, unreadable));
            }
        }

        String module = "config/modules/" + id + ".yml";
        String runner = "config/" + id + "-service/";
        List<Finding> findings = new ArrayList<>();
        for (var entry : application.entrySet()) {
            String file = entry.getKey().path();
            if (entry.getValue().isEmpty()) {
                findings.add(AdoptionChecks.finding("application-config", "The library contains " + file + ".",
                        "Review and move the application configuration to " + runner + ".",
                        "file", file, "key", "", "target", runner));
            }
            for (String key : new TreeSet<>(entry.getValue().keySet())) {
                String target = key.startsWith(id + ".") ? module : runner;
                findings.add(AdoptionChecks.finding("application-config", "The library configures " + key + ".",
                        "Move the setting to " + target + ".", "file", file, "key", key, "target", target));
            }
        }
        boolean moved = resources.stream().anyMatch(resource -> resource.path().equals(module));
        return AdoptionChecks.step(3, "Configuration", moved, findings);
    }

    static boolean applicationFile(String path) {
        if (path.startsWith(CONFIG)) {
            String name = path.substring(CONFIG.length());
            return name.startsWith("application") && !name.contains("/");
        }
        return namedFile(path, "application");
    }

    private static boolean namedFile(String path, String name) {
        String basename = path.startsWith(CONFIG) ? path.substring(CONFIG.length()) : path;
        if (basename.contains("/")) return false;
        return basename.startsWith(name + ".")
                || (basename.startsWith(name + "-") && basename.indexOf('.', name.length() + 1) >= 0);
    }

    private static void addNames(Set<String> names, String value) {
        if (value == null) return;
        for (String part : value.split(",")) {
            String name = part.trim();
            if (!name.isEmpty() && !name.contains("/") && !name.contains("\\") && !name.contains("${")) {
                names.add(name);
            }
        }
    }

    static Map<String, Set<String>> read(ClassPathModel.Resource resource, Set<String> unreadable)
            throws IOException {
        String file = resource.path();
        var values = new LinkedHashMap<String, Set<String>>();
        try {
            if (file.endsWith(".properties")) {
                var properties = new Properties();
                properties.load(new ByteArrayInputStream(resource.bytes()));
                properties.forEach((key, value) -> add(values, key.toString(), value.toString()));
            } else if (file.endsWith(".yml") || file.endsWith(".yaml")) {
                var parser = new Yaml(new SafeConstructor(new LoaderOptions()));
                var input = new ByteArrayInputStream(resource.bytes());
                Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
                for (Object document : parser.loadAll(input)) flatten("", document, values, active);
            }
        } catch (YAMLException | IllegalArgumentException malformed) {
            unreadable.add(file);
            return Map.of();
        }
        return values;
    }

    private static void flatten(String key, Object value, Map<String, Set<String>> values, Set<Object> active) {
        if (value instanceof Map<?, ?> map) {
            if (!active.add(map)) throw new IllegalArgumentException("Recursive YAML mapping");
            map.forEach((name, child) -> flatten(key.isEmpty() ? String.valueOf(name) : key + "." + name,
                    child, values, active));
            active.remove(map);
        } else if (value instanceof List<?> list) {
            if (!active.add(list)) throw new IllegalArgumentException("Recursive YAML sequence");
            for (int i = 0; i < list.size(); i++) flatten(key + "[" + i + "]", list.get(i), values, active);
            active.remove(list);
        } else if (!key.isEmpty()) {
            add(values, key, value == null ? "" : value.toString());
        }
    }

    private static void add(Map<String, Set<String>> values, String key, String value) {
        values.computeIfAbsent(key, ignored -> new TreeSet<>()).add(value);
    }
}
