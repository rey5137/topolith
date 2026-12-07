package io.github.rey5137.topolith.tooling.internal.topology;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

final class TopologyParser {
    private final Path file;

    TopologyParser(Path file) {
        this.file = file;
    }

    TopologyFile read() {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setWrappedToRootException(true);
        var constructor = new LocatedConstructor(options);
        Object document;
        try (var reader = Files.newBufferedReader(file)) {
            document = new Yaml(constructor).load(reader);
        } catch (IOException | YAMLException invalid) {
            throw invalid(constructor.failureLocation, "cannot read valid YAML: " + invalid.getMessage(),
                    "Make the file readable and correct its YAML. Remove duplicate keys and expand any merge keys.");
        }
        Map<?, ?> root = mapping(document, "root");
        keys(root, "root", Set.of("version", "deployables"));
        if (!Integer.valueOf(1).equals(root.get("version"))) {
            throw invalid("root", "version must be the integer 1", "Set version: 1.");
        }
        Map<?, ?> entries = mapping(root.get("deployables"), "deployables");
        var deployables = new LinkedHashMap<String, TopologyFile.Deployable>();
        var discoveryGroups = new LinkedHashMap<String, List<String>>();
        for (var entry : entries.entrySet()) {
            String name = text(entry.getKey(), "deployable name");
            String location = "deployable '" + name + "'";
            Map<?, ?> settings = mapping(entry.getValue(), location);
            TopologyFile.Deployable deployable = deployable(name, location, settings);
            deployables.put(name, deployable);
            if (deployable.url() == null || settings.containsKey("service-id")) {
                discoveryGroups.computeIfAbsent(deployable.serviceId(), id -> new ArrayList<>()).add(name);
            }
        }
        var topology = new TopologyFile(file, 1, deployables);
        topology.checkServices(discoveryGroups);
        return topology;
    }

    private TopologyFile.Deployable deployable(String name, String location, Map<?, ?> settings) {
        keys(settings, location, Set.of("modules", "service-id", "url", "port"));
        Map<?, ?> entries = mapping(settings.get("modules"), location + " modules");
        var modules = new LinkedHashMap<String, TopologyFile.Module>();
        for (var entry : entries.entrySet()) {
            String id = text(entry.getKey(), location + " module id");
            modules.put(id, module(entry.getValue(), location + ", module '" + id + "'"));
        }
        Integer port = null;
        if (settings.containsKey("port")) {
            Object value = settings.get("port");
            String fix = "Set port to an integer from 1 to 65535 or omit it.";
            if (!(value instanceof Integer || value instanceof Long || value instanceof BigInteger)) {
                throw invalid(location, "port must be an integer", fix);
            }
            if (!(value instanceof Integer number) || number < 1 || number > 65535) {
                throw invalid(location, "port must be between 1 and 65535", fix);
            }
            port = number;
        }
        String serviceId = settings.containsKey("service-id") ? optionalText(settings, "service-id", location) : name;
        return new TopologyFile.Deployable(modules, serviceId, optionalText(settings, "url", location), port);
    }

    private TopologyFile.Module module(Object value, String location) {
        if (value instanceof String shorthand) {
            return new TopologyFile.Module(mode(shorthand, location), null, null, null);
        }
        Map<?, ?> settings = mapping(value, location);
        keys(settings, location, Set.of("mode", "expose", "service", "remote"));
        Mode mode = mode(settings.get("mode"), location);
        Boolean expose = null;
        if (settings.containsKey("expose")) {
            if (!(settings.get("expose") instanceof Boolean flag)) {
                throw invalid(location, "expose must be boolean", "Set expose: true or expose: false.");
            }
            expose = flag;
        }
        exclusive(settings, "service", "remote", location);
        String service = optionalText(settings, "service", location);
        TopologyFile.Remote remote = null;
        if (settings.containsKey("remote")) {
            String remoteLocation = location + " remote";
            Map<?, ?> remoteSettings = mapping(settings.get("remote"), remoteLocation);
            keys(remoteSettings, remoteLocation, Set.of("url", "service-id"));
            exclusive(remoteSettings, "url", "service-id", remoteLocation);
            if (remoteSettings.isEmpty()) {
                throw invalid(remoteLocation, "missing service location", "Set remote.url or remote.service-id.");
            }
            remote = new TopologyFile.Remote(optionalText(remoteSettings, "url", remoteLocation),
                    optionalText(remoteSettings, "service-id", remoteLocation));
        }
        return new TopologyFile.Module(mode, expose, service, remote);
    }

    private Mode mode(Object value, String location) {
        String action = "Set mode to internal, external, loopback or none.";
        if (value instanceof String configured) {
            return Mode.parse(configured)
                    .orElseThrow(() -> invalid(location, "invalid mode '" + configured + "'", action));
        }
        throw invalid(location, "missing or non-string mode", action);
    }

    private Map<?, ?> mapping(Object value, String location) {
        if (value instanceof Map<?, ?> map) return map;
        throw invalid(location, "expected a mapping", "Supply a YAML mapping for " + location + ".");
    }

    private void keys(Map<?, ?> settings, String location, Set<String> allowed) {
        for (Object key : settings.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw invalid(location, "unknown key '" + key + "'",
                        "Remove the key; allowed keys here are " + String.join(", ", allowed.stream().sorted().toList())
                                + ". Put other host settings in host configuration.");
            }
        }
    }

    private String optionalText(Map<?, ?> settings, String key, String location) {
        return settings.containsKey(key) ? text(settings.get(key), location + " " + key) : null;
    }

    private String text(Object value, String location) {
        if (value instanceof String text && !text.isBlank()) return text;
        throw invalid(location, "expected a non-blank string", "Supply a non-blank string for " + location + ".");
    }

    private void exclusive(Map<?, ?> settings, String first, String second, String location) {
        if (settings.containsKey(first) && settings.containsKey(second)) {
            throw invalid(location, "conflicting '" + first + "' and '" + second + "'",
                    "Keep only one of '" + first + "' or '" + second + "'.");
        }
    }

    private TopolithException invalid(String location, String problem, String action) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0085,
                "Topology file '" + file + "', " + location + ": " + problem + ".", action));
    }

    /** Keep the input path when construction rejects a key before schema validation (R-TOPO-03). */
    private static final class LocatedConstructor extends SafeConstructor {
        private final Map<Node, String> locations = new IdentityHashMap<>();
        private String failureLocation = "root";

        private LocatedConstructor(LoaderOptions options) {
            super(options);
        }

        @Override
        protected Object constructObject(Node node) {
            if (locations.isEmpty()) index(node, "root");
            return super.constructObject(node);
        }

        @Override
        protected void constructMapping2ndStep(MappingNode node, Map<Object, Object> mapping) {
            try {
                super.constructMapping2ndStep(node, mapping);
            } catch (YAMLException invalid) {
                if (failureLocation.equals("root")) failureLocation = locations.getOrDefault(node, "root");
                throw invalid;
            }
        }

        private void index(Node node, String location) {
            if (locations.putIfAbsent(node, location) != null) return;
            if (node instanceof MappingNode mapping) {
                // Check raw keys before SafeConstructor processes YAML merge mappings.
                var keys = new HashSet<String>();
                for (var entry : mapping.getValue()) {
                    Node keyNode = entry.getKeyNode();
                    if (Tag.MERGE.equals(keyNode.getTag())) {
                        failureLocation = location;
                        throw new YAMLException("YAML merge key '<<' is unsupported");
                    }
                    String key;
                    if (keyNode instanceof ScalarNode scalar) {
                        key = scalar.getValue();
                        if (!keys.add(key)) {
                            failureLocation = location;
                            throw new YAMLException("duplicate mapping key '" + key + "'");
                        }
                    } else {
                        key = "[key]";
                        index(keyNode, location + "." + key);
                    }
                    index(entry.getValueNode(), location + "." + key);
                }
            } else if (node instanceof SequenceNode sequence) {
                for (Node child : sequence.getValue()) index(child, location);
            }
        }
    }
}
