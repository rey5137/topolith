package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Topology;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

@Endpoint(id = "topolith")
class TopolithEndpoint {
    private final Topology topology;
    private final TopolithRefreshStatus status;
    private final Supplier<Map<String, Object>> audiences;
    private final Map<String, String> origins = new TreeMap<>();

    TopolithEndpoint(Topology topology, TopolithRefreshStatus status,
            Supplier<Map<String, Object>> audiences, ConfigurableEnvironment environment) {
        this.topology = topology;
        this.status = status;
        this.audiences = audiences;
        for (String id : topology.known()) {
            String key = TopologyResolver.MODES + "." + id + ".mode";
            String origin = origin(environment, key);
            if (origin == null && id.equals(TopologyResolver.standalone(environment))) {
                origin = origin(environment, TopologyResolver.STANDALONE);
            }
            if (origin != null) {
                origins.put(id, origin);
            }
        }
    }

    private static String origin(ConfigurableEnvironment environment, String key) {
        ConfigurationPropertyName name = ConfigurationPropertyName.of(key);
        for (var source : ConfigurationPropertySources.get(environment)) {
            var property = source.getConfigurationProperty(name);
            if (property != null) {
                return source.getUnderlyingSource() instanceof PropertySource<?> underlying
                        ? "property source '" + underlying.getName() + "' (" + property.getOrigin() + ")"
                        : String.valueOf(property.getOrigin());
            }
        }
        return null;
    }

    /** The running modes, plus the restart and refresh state a refresh left (D-13, D-14, D-50); read-only. */
    @ReadOperation
    Map<String, Object> modules() {
        Map<String, Object> modules = new TreeMap<>();
        for (String id : topology.known()) {
            Map<String, Object> module = new LinkedHashMap<>();
            module.put("mode", topology.mode(id).id());
            module.put("origin", origins.get(id));
            String requested = status.requestedModes().get(id);
            if (requested != null) {
                module.put("requestedMode", requested);
            }
            List<String> reasons = new ArrayList<>();
            if (requested != null) {
                reasons.add("mode");
            }
            if (status.wiring().contains(id)) {
                reasons.add("wiring");
            }
            if (!reasons.isEmpty()) {
                module.put("restartPending", reasons);
            }
            TopolithRefreshStatus.Failure failure = status.failure(id);
            if (failure != null) {
                module.put("refresh", Map.of("status", "failed", "code", "TL0011", "message", failure.message(),
                        "at", failure.at().toString()));
            }
            modules.put(id, module);
        }
        return Map.of("restartPending", status.restartPending(), "modules", modules, "audiences", audiences.get());
    }
}
