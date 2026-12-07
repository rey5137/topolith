package io.github.rey5137.topolith.tooling.internal.topology;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;

final class KubernetesOutput {
    private static final Pattern SERVICE_NAME = Pattern.compile("[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern LABEL_VALUE = Pattern.compile("(?:[A-Za-z0-9](?:[A-Za-z0-9_.-]{0,61}[A-Za-z0-9])?)?");

    private KubernetesOutput() { }

    /** The label-value rule D-252 applies to a selected deployable name. */
    static boolean validDeployableName(String name) {
        return LABEL_VALUE.matcher(name).matches();
    }

    static void write(TopologyFile topology, String name, Path directory) throws IOException {
        var deployable = topology.deployable(name);
        checkName(topology, name, name, "deployable name", LABEL_VALUE, "Kubernetes label value");
        String serviceId = deployable.serviceId();
        var group = serviceGroup(topology, serviceId);
        boolean serves = deployable.modules().values().stream().anyMatch(TopologyFile::serves);
        String selector = group.size() > 1 ? serviceId : name;
        if (serves) {
            checkName(topology, name, serviceId, "Service name", SERVICE_NAME, "DNS-1035 label");
        }
        Path service = directory.resolve("kubernetes").resolve(name + "-service.yaml");
        Path values = directory.resolve("helm").resolve(name + "-values.yaml");
        if (!serves) {
            Files.deleteIfExists(service);
            Files.deleteIfExists(values);
            return;
        }

        var options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        var yaml = new Yaml(new QuotedStrings(options), options);
        String manifest = yaml.dump(service(serviceId, selector, port(deployable)));
        String fragment = yaml.dump(values(topology.resolvedModules(name)));
        TopologyGeneration.writeFile(service, manifest, StandardCharsets.UTF_8);
        TopologyGeneration.writeFile(values, fragment, StandardCharsets.UTF_8);
    }

    private static Map<String, Integer> serviceGroup(TopologyFile topology, String serviceId) {
        var members = new TreeMap<String, Integer>();
        topology.deployables().forEach((name, deployable) -> {
            if (deployable.serviceId().equals(serviceId)) members.put(name, port(deployable));
        });
        if (new HashSet<>(members.values()).size() > 1) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0092,
                    "Topology file '" + topology.file() + "': service-id '" + serviceId
                            + "' requires matching Kubernetes ports, but deployables resolve to " + members + ".",
                    "Set the same port for every deployable sharing this service-id."));
        }
        return members;
    }

    private static int port(TopologyFile.Deployable deployable) {
        return deployable.port() == null ? 8080 : deployable.port();
    }

    private static void checkName(TopologyFile topology, String deployable, String value, String field,
            Pattern pattern, String rule) {
        if (!pattern.matcher(value).matches()) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0092,
                    "Topology file '" + topology.file() + "', deployable '" + deployable + "': " + field + " '"
                            + value + "' is not a valid " + rule + ".",
                    "Set the " + field + " to a valid " + rule + "."));
        }
    }

    private static Map<String, Object> service(String id, String selector, int port) {
        var service = new LinkedHashMap<String, Object>();
        service.put("apiVersion", "v1");
        service.put("kind", "Service");
        service.put("metadata", Map.of("name", id));
        var spec = new LinkedHashMap<String, Object>();
        spec.put("selector", Map.of("app.kubernetes.io/name", selector));
        var servicePort = new LinkedHashMap<String, Object>();
        servicePort.put("name", "http");
        servicePort.put("protocol", "TCP");
        servicePort.put("port", port);
        servicePort.put("targetPort", port);
        spec.put("ports", List.of(servicePort));
        service.put("spec", spec);
        return service;
    }

    private static Map<String, Object> values(Map<String, Map<String, String>> resolvedModules) {
        var modules = new TreeMap<String, Object>();
        resolvedModules.forEach((id, settings) -> {
            var module = new TreeMap<String, Object>();
            var sections = new TreeMap<String, Map<String, String>>();
            settings.forEach((key, value) -> {
                int dot = key.indexOf('.');
                if (dot < 0) {
                    module.put(key, value);
                } else {
                    sections.computeIfAbsent(key.substring(0, dot), section -> new TreeMap<>())
                            .put(key.substring(dot + 1), value);
                }
            });
            module.putAll(sections);
            modules.put(id, module);
        });
        return Map.of("topolith", Map.of("modules", modules));
    }

    private static final class QuotedStrings extends Representer {
        QuotedStrings(DumperOptions options) {
            super(options);
            representers.put(String.class, value ->
                    representScalar(Tag.STR, (String) value, DumperOptions.ScalarStyle.DOUBLE_QUOTED));
        }
    }
}
