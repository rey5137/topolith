package io.github.rey5137.topolith.spring.boot.internal;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Incubating;

/** Entity declarations captured at AOT build time (R-AOT-02, D-186). */
@Incubating
public record RecordedEntityClasses(Map<String, List<String>> modules) {
    public static final String BEAN_NAME = "topolithRecordedEntityClasses";

    public RecordedEntityClasses {
        Map<String, List<String>> copy = new TreeMap<>();
        modules.forEach((id, names) -> copy.put(id, List.copyOf(names)));
        modules = Map.copyOf(copy);
    }
}
