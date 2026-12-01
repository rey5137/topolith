package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;

/** The build-time topology keys and their runtime counterparts (R-AOT-01). */
final class AotTopologySettings {
    static final String REFRESH = "spring.cloud.refresh.enabled";
    static final String EAGER_CLIENTS = "spring.cloud.loadbalancer.eager-load.clients";
    private static final String EAGER_SOURCE = "topolithAotEagerClients";

    private AotTopologySettings() {
    }

    static RecordedTopology capture(TopologyResolver.Resolution resolution, Environment environment) {
        var topology = resolution.topology();
        Map<String, String> modes = new TreeMap<>();
        Map<String, Set<String>> audiences = new TreeMap<>();
        Map<String, String> serviceIds = new TreeMap<>();
        topology.known().forEach(id -> modes.put(id, topology.mode(id).id()));
        topology.graph().modules().stream().filter(module -> topology.mode(module.id()) != Mode.NONE)
                .forEach(module -> audiences.put(module.id(), module.audiences()));
        topology.idsOf(Mode.EXTERNAL).forEach(id -> {
            String service = serviceId(environment, id);
            if (service != null) {
                serviceIds.put(id, service);
            }
        });
        return new RecordedTopology(modes, resolution.exposed(), audiences, serviceIds);
    }

    static void eagerLoad(Environment environment, RecordedTopology recorded) {
        if (recorded.serviceIds().isEmpty()) {
            return;
        }
        Set<String> clients = new LinkedHashSet<>(Binder.get(environment)
                .bind(EAGER_CLIENTS, Bindable.listOf(String.class)).orElse(List.of()));
        clients.addAll(new TreeSet<>(recorded.serviceIds().values()));
        ((ConfigurableEnvironment) environment).getPropertySources().addFirst(
                new MapPropertySource(EAGER_SOURCE, Map.of(EAGER_CLIENTS, List.copyOf(clients))));
    }

    static void check(RecordedTopology recorded, Environment environment, ClassLoader loader) {
        Binder binder = Binder.get(environment);
        Map<String, Set<String>> audiences = new TreeMap<>();
        DescriptorDiscovery.Found found = DescriptorDiscovery.discover(loader);
        Set<String> known = new TreeSet<>();
        found.modules().forEach(module -> {
            known.add(module.id());
            audiences.put(module.id(), module.audiences());
        });
        found.apis().forEach(api -> known.add(api.id()));
        Set<String> ids = new TreeSet<>(recorded.modes().keySet());
        ids.addAll(known);
        List<Diagnostic> problems = new ArrayList<>();
        ids.forEach(id -> {
            String mode = recorded.modes().getOrDefault(id, "<absent>");
            if (!known.contains(id)) {
                drift(problems, id, "mode", mode, "<absent>");
                return;
            }
            String prefix = TopologyResolver.MODES + "." + id;
            String runtime = binder.bind(prefix + ".mode", String.class)
                    .orElse(id.equals(TopologyResolver.standalone(environment)) ? "internal" : "<unset>");
            runtime = Mode.parse(runtime).map(Mode::id).orElse(runtime);
            if (!Objects.equals(mode, runtime)) {
                drift(problems, id, "mode", mode, runtime);
                return;
            }
            if (mode.equals(Mode.NONE.id())) {
                return;
            }
            try {
                boolean exposed = binder.bind(prefix + ".expose.enabled", Boolean.class)
                        .orElse(mode.equals(Mode.LOOPBACK.id()));
                compare(problems, id, "expose", recorded.exposed().contains(id), exposed);
            } catch (BindException e) {
                // Let TopologyResolver report invalid exposure as TL0003, as it does without AOT.
            }
            compare(problems, id, "listed audiences", recorded.audiences().getOrDefault(id, Set.of()),
                    audiences.getOrDefault(id, Set.of()));
            if (mode.equals(Mode.EXTERNAL.id())) {
                compare(problems, id, "service-id", recorded.serviceIds().get(id), serviceId(environment, id));
            }
        });
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    private static String serviceId(Environment environment, String id) {
        String value = environment.getProperty(TopologyResolver.MODES + "." + id + ".remote.service-id");
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void compare(List<Diagnostic> problems, String id, String key, Object recorded, Object runtime) {
        if (!Objects.equals(recorded, runtime)) {
            drift(problems, id, key, recorded, runtime);
        }
    }

    private static void drift(List<Diagnostic> problems, String id, String key, Object recorded, Object runtime) {
        problems.add(new Diagnostic(TopolithCode.TL0063, "AOT topology drift for module '" + id + "': " + key
                + " recorded '" + recorded + "', runtime '" + runtime + "'.",
                "Restore the recorded topology settings, or rebuild the AOT host."));
    }
}
