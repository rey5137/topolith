package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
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
        return new RecordedTopology(modes, resolution.exposed(), audiences, serviceIds, resolution.audiences(),
                gateways(resolution), resolution.httpInterfaces(), ModuleConfiguration.capture(topology, environment));
    }

    /**
     * Each gateway-enabled audience to its served modules' client prefixes (D-188). An audience whose routes all go to
     * {@code none} modules keeps an empty entry: its gateway still decides imports, but no {@code none} id is recorded.
     */
    private static Map<String, Map<String, String>> gateways(TopologyResolver.Resolution resolution) {
        Map<String, Map<String, String>> gateways = new TreeMap<>();
        resolution.gatewayRoutes().forEach(route -> {
            Map<String, String> prefixes = gateways.computeIfAbsent(route.audience(), key -> new TreeMap<>());
            if (route.served()) {
                prefixes.put(route.module(), route.clientPrefix());
            }
        });
        return gateways;
    }

    /**
     * Compares what generated imports and bean definitions fixed at build time with the runtime resolution (D-188):
     * audience source paths, gateway-enabled audiences with their served client prefixes, and client modules'
     * {@code remote.http-interface} mappings.
     */
    static void checkWiring(RecordedTopology recorded, TopologyResolver.Resolution resolution) {
        List<Diagnostic> problems = new ArrayList<>();
        wiring(problems, "audience", "path", recorded.audiencePaths(), resolution.audiences());
        Map<String, Map<String, String>> gateways = gateways(resolution);
        Set<String> names = new TreeSet<>(recorded.gateways().keySet());
        names.addAll(gateways.keySet());
        names.forEach(name -> {
            boolean before = recorded.gateways().containsKey(name);
            if (before != gateways.containsKey(name)) {
                problems.add(diagnostic("audience '" + name + "'", "gateway.enabled", before, !before));
            } else {
                wiring(problems, "audience '" + name + "' module", "gateway client prefix",
                        recorded.gateways().get(name), gateways.get(name));
            }
        });
        Set<String> clients = new TreeSet<>(recorded.httpInterfaces().keySet());
        clients.addAll(resolution.httpInterfaces().keySet());
        clients.forEach(id -> compare(problems, id, "remote.http-interface",
                recorded.httpInterfaces().getOrDefault(id, Map.of()),
                resolution.httpInterfaces().getOrDefault(id, Map.of())));
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    /** One TL0063 per key whose value differs between the recorded and runtime maps. */
    private static void wiring(List<Diagnostic> problems, String subject, String key, Map<String, ?> recorded,
            Map<String, ?> runtime) {
        Set<String> names = new TreeSet<>(recorded.keySet());
        names.addAll(runtime.keySet());
        names.forEach(name -> {
            Object before = recorded.containsKey(name) ? recorded.get(name) : "<absent>";
            Object after = runtime.containsKey(name) ? runtime.get(name) : "<absent>";
            if (!Objects.equals(before, after)) {
                problems.add(diagnostic(subject + " '" + name + "'", key, before, after));
            }
        });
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

    /**
     * Compares the recorded topology with the runtime settings and descriptors (R-AOT-01, R-AOT-02). On JVM AOT
     * {@code found} holds the classpath descriptors and differs from the generated {@code snapshot}; their content is
     * then compared for every module that is not {@code none} (D-188). In a native image both are the snapshot.
     */
    static void check(RecordedTopology recorded, Environment environment, DescriptorDiscovery.Found found,
            DescriptorDiscovery.Found snapshot) {
        Binder binder = Binder.get(environment);
        Map<String, Set<String>> audiences = new TreeMap<>();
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
            Set<String> listed = recorded.audiences().getOrDefault(id, Set.of());
            if (!listed.equals(audiences.getOrDefault(id, Set.of()))) {
                drift(problems, id, "listed audiences", listed, audiences.getOrDefault(id, Set.of()));
            } else if (snapshot != found) {
                compare(problems, id, "descriptor content", contents(snapshot, id), contents(found, id));
            }
            if (mode.equals(Mode.EXTERNAL.id())) {
                compare(problems, id, "service-id", recorded.serviceIds().get(id), serviceId(environment, id));
            }
        });
        checkModuleConfiguration(recorded.moduleConfig(), environment, problems);
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    private static void checkModuleConfiguration(RecordedTopology.ModuleConfig recorded, Environment environment,
            List<Diagnostic> problems) {
        Map<String, List<String>> expected = recorded.selected();
        Map<String, List<String>> runtime = ModuleConfiguration.selected(environment);
        if (!expected.equals(runtime)) {
            Set<String> modules = new TreeSet<>(expected.keySet());
            modules.addAll(runtime.keySet());
            modules.forEach(id -> compare(problems, id, "module configuration resources",
                    expected.getOrDefault(id, List.of()), runtime.getOrDefault(id, List.of())));
            return;
        }
        List<String> runtimeOrder = List.copyOf(runtime.keySet());
        List<String> recordedOrder = recorded.selectedModules();
        int index = Arrays.mismatch(recordedOrder.toArray(), runtimeOrder.toArray());
        if (index >= 0) {
            String module = index < recordedOrder.size() ? recordedOrder.get(index) : runtimeOrder.get(index);
            drift(problems, module, "module configuration resource order",
                    recordedOrder.stream().flatMap(id -> expected.getOrDefault(id, List.of("<absent>")).stream())
                            .toList(),
                    runtime.values().stream().flatMap(List::stream).toList());
        }
    }

    /** The written module and API descriptors with {@code id}, one entry per distinct content. */
    private static Set<String> contents(DescriptorDiscovery.Found found, String id) {
        Set<String> contents = new TreeSet<>();
        try {
            for (ModuleDescriptor module : found.modules()) {
                if (module.id().equals(id)) {
                    StringWriter content = new StringWriter();
                    Descriptors.write(module, content);
                    contents.add("module{" + content.toString().strip().replaceAll("\\R+", "; ") + "}");
                }
            }
            for (ApiDescriptor api : found.apis()) {
                if (api.id().equals(id)) {
                    StringWriter content = new StringWriter();
                    Descriptors.write(api, content);
                    contents.add("api{" + content.toString().strip().replaceAll("\\R+", "; ") + "}");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return contents;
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
        problems.add(diagnostic("module '" + id + "'", key, recorded, runtime));
    }

    private static Diagnostic diagnostic(String subject, String key, Object recorded, Object runtime) {
        return new Diagnostic(TopolithCode.TL0063, "AOT topology drift for " + subject + ": " + key
                + " recorded '" + recorded + "', runtime '" + runtime + "'.",
                "Restore the recorded topology settings, or rebuild the AOT host.");
    }
}
