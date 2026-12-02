package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

/** Descriptor-only event routes: none never contributes a crossing (INV-2). */
record EventTopology(Topology topology, Map<String, String> publishers, Map<String, Set<String>> listens) {
    record Crossing(String eventType, String publisher, String listener) { }

    static EventTopology discover(ConfigurableListableBeanFactory beans, Topology topology) {
        var found = beans.containsBean(RecordedDescriptors.BEAN_NAME)
                ? DescriptorDiscovery.recorded(beans.getBean(RecordedDescriptors.class), beans.getBeanClassLoader())
                : DescriptorDiscovery.discover(beans.getBeanClassLoader());
        Map<String, String> publishers = new TreeMap<>();
        Map<String, Set<String>> listens = new TreeMap<>();
        found.apis().forEach(api -> {
            api.publishes().forEach(type -> publishers.put(type, api.id()));
            listens.put(api.id(), api.listens());
        });
        found.modules().forEach(module -> {
            module.publishes().forEach(type -> publishers.put(type, module.id()));
            listens.put(module.id(), module.listens());
        });
        return new EventTopology(topology, Map.copyOf(publishers), Map.copyOf(listens));
    }

    List<Crossing> crossings() {
        List<Crossing> result = new ArrayList<>();
        new TreeMap<>(listens).forEach((listener, types) -> types.stream().sorted().forEach(type -> {
            String publisher = publishers.get(type);
            if (publisher == null || publisher.equals(listener)) { return; }
            Mode from = topology.mode(publisher);
            Mode to = topology.mode(listener);
            if (from == Mode.NONE || to == Mode.NONE || from == Mode.INTERNAL && to == Mode.INTERNAL) { return; }
            if (topology.internal().contains(publisher) || topology.internal().contains(listener)) {
                result.add(new Crossing(type, publisher, listener));
            }
        }));
        return List.copyOf(result);
    }
}
