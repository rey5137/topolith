package io.github.rey5137.topolith.spring.boot.internal;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Incubating;

/**
 * The topology captured by generated AOT initialization code (R-AOT-01, D-170, D-188). A contract with generated code
 * only: the constructor may change in any version, and host code must not reference it.
 *
 * @param audiencePaths  each configured audience's source path
 * @param gateways       each gateway-enabled audience to its served module ids and their client prefixes
 * @param httpInterfaces each external or loopback module's {@code remote.http-interface} mappings
 */
@Incubating
public record RecordedTopology(Map<String, String> modes, Set<String> exposed, Map<String, Set<String>> audiences,
        Map<String, String> serviceIds, Map<String, String> audiencePaths, Map<String, Map<String, String>> gateways,
        Map<String, Map<String, String>> httpInterfaces, ModuleConfig moduleConfig) {
    public static final String BEAN_NAME = "topolithRecordedTopology";

    public RecordedTopology(Map<String, String> modes, Set<String> exposed, Map<String, Set<String>> audiences,
            Map<String, String> serviceIds, Map<String, String> audiencePaths,
            Map<String, Map<String, String>> gateways, Map<String, Map<String, String>> httpInterfaces) {
        this(modes, exposed, audiences, serviceIds, audiencePaths, gateways, httpInterfaces,
                new ModuleConfig(Map.of(), Map.of(), List.of(), Map.of()));
    }

    public RecordedTopology {
        modes = Map.copyOf(modes);
        exposed = Set.copyOf(exposed);
        Map<String, Set<String>> copied = new TreeMap<>();
        audiences.forEach((id, names) -> copied.put(id, Set.copyOf(names)));
        audiences = Map.copyOf(copied);
        serviceIds = Map.copyOf(serviceIds);
        audiencePaths = Map.copyOf(audiencePaths);
        gateways = copy(gateways);
        httpInterfaces = copy(httpInterfaces);
    }

    /** The descriptor owners, inventory and ordered selection for module configuration (R-AOT-01, R-AOT-02). */
    public record ModuleConfig(Map<String, Boolean> presence, Map<String, List<String>> candidates,
            List<String> selectedModules, Map<String, List<String>> selected) {
        public ModuleConfig {
            presence = Map.copyOf(presence);
            candidates = copyLists(candidates);
            selectedModules = List.copyOf(selectedModules);
            selected = copyLists(selected);
        }

        private static Map<String, List<String>> copyLists(Map<String, List<String>> values) {
            Map<String, List<String>> copied = new TreeMap<>();
            values.forEach((key, paths) -> copied.put(key, List.copyOf(paths)));
            return Map.copyOf(copied);
        }
    }

    private static Map<String, Map<String, String>> copy(Map<String, Map<String, String>> nested) {
        Map<String, Map<String, String>> copied = new TreeMap<>();
        nested.forEach((key, values) -> copied.put(key, Map.copyOf(values)));
        return Map.copyOf(copied);
    }
}
