package io.github.rey5137.topolith.tooling.internal.topology;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

/** File-only topology input (R-TOPO-01). */
@Incubating
public record TopologyFile(Path file, int version, Map<String, Deployable> deployables) {
    public TopologyFile {
        deployables = Collections.unmodifiableMap(new LinkedHashMap<>(deployables));
    }

    public static TopologyFile read(Path file) {
        return new TopologyParser(file).read();
    }

    public Deployable deployable(String name) {
        Deployable selected = deployables.get(name);
        if (selected == null) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0085,
                    "Topology file '" + file + "': selected deployable '" + name + "' is absent.",
                    "Select a deployable listed in the file or add its modules map."));
        }
        return selected;
    }

    /** Resolved module settings for resource generation (R-TOPO-01, D-244). */
    public Map<String, String> resolvedProperties(String name) {
        var properties = new LinkedHashMap<String, String>();
        resolvedModules(name).forEach((id, settings) -> settings.forEach((key, value) ->
                properties.put("topolith.modules." + id + "." + key, value)));
        return Collections.unmodifiableMap(properties);
    }

    Map<String, Map<String, String>> resolvedModules(String name) {
        var modules = new LinkedHashMap<String, Map<String, String>>();
        for (var entry : deployable(name).modules().entrySet()) {
            var settings = new LinkedHashMap<String, String>();
            modules.put(entry.getKey(), settings);
            Module module = entry.getValue();
            settings.put("mode", module.mode().id());
            if (module.mode() == Mode.NONE) continue;
            if (module.expose() != null) settings.put("expose.enabled", module.expose().toString());
            Remote remote = module.remote();
            if (module.service() != null) {
                Deployable target = deployables.get(module.service());
                remote = target.url() != null ? new Remote(target.url(), null) : new Remote(null, target.serviceId());
            }
            if (remote != null) {
                if (remote.url() != null) settings.put("remote.url", remote.url());
                if (remote.serviceId() != null) settings.put("remote.service-id", remote.serviceId());
            }
        }
        return modules;
    }

    void checkServices(Map<String, List<String>> discoveryGroups) {
        for (var caller : deployables.entrySet()) {
            for (var entry : caller.getValue().modules().entrySet()) {
                String service = entry.getValue().service();
                if (service == null) continue;
                String module = entry.getKey();
                String reference = "Topology file '" + file + "', deployable '" + caller.getKey() + "', module '"
                        + module + "': service target '" + service + "'";
                Deployable target = deployables.get(service);
                if (target == null) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0088,
                            reference + " is absent.",
                            "Point service to a listed deployable serving module '" + module
                                    + "', or add the module to target '" + service
                                    + "' with mode: internal and expose: true."));
                }
                boolean discovery = target.url() == null;
                List<String> candidates = discovery ? discoveryGroups.get(target.serviceId()) : List.of(service);
                List<String> missing = candidates.stream()
                        .filter(name -> !serves(deployables.get(name).modules().get(module)))
                        .toList();
                if (!missing.isEmpty()) {
                    String location = discovery ? reference + " resolves to service-id '" + target.serviceId() + "'"
                            : reference;
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0088,
                            location + ". Deployables without this module internal and exposed: " + missing + ".",
                            "Set mode: internal and expose: true for module '" + module + "' on those deployables,"
                                    + " or point service to a location that serves it."));
                }
            }
        }
    }

    static boolean serves(Module module) {
        return module != null && module.mode() == Mode.INTERNAL && Boolean.TRUE.equals(module.expose());
    }

    @Incubating
    public record Deployable(Map<String, Module> modules, String serviceId, String url, Integer port) {
        public Deployable {
            modules = Collections.unmodifiableMap(new LinkedHashMap<>(modules));
        }
    }

    @Incubating
    public record Module(Mode mode, Boolean expose, String service, Remote remote) { }

    @Incubating
    public record Remote(String url, String serviceId) { }
}
