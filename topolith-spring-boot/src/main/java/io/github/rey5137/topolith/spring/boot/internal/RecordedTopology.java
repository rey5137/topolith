package io.github.rey5137.topolith.spring.boot.internal;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Incubating;

/** The topology captured by generated AOT initialization code (R-AOT-01, D-170). */
@Incubating
public record RecordedTopology(Map<String, String> modes, Set<String> exposed, Map<String, Set<String>> audiences,
        Map<String, String> serviceIds) {
    public static final String BEAN_NAME = "topolithRecordedTopology";

    public RecordedTopology {
        modes = Map.copyOf(modes);
        exposed = Set.copyOf(exposed);
        Map<String, Set<String>> copied = new TreeMap<>();
        audiences.forEach((id, names) -> copied.put(id, Set.copyOf(names)));
        audiences = Map.copyOf(copied);
        serviceIds = Map.copyOf(serviceIds);
    }
}
