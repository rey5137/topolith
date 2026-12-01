package io.github.rey5137.topolith.spring.boot.internal;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Incubating;

/** Descriptor content and declaration facts captured by generated AOT initialization code (R-AOT-02, D-171). */
@Incubating
public record RecordedDescriptors(Map<String, String> modules, Map<String, String> apis,
        Map<String, String> importOwners, Map<String, Set<String>> listed) {
    public static final String BEAN_NAME = "topolithRecordedDescriptors";

    public RecordedDescriptors {
        modules = Map.copyOf(modules);
        apis = Map.copyOf(apis);
        importOwners = Map.copyOf(importOwners);
        Map<String, Set<String>> copied = new TreeMap<>();
        listed.forEach((id, contracts) -> copied.put(id, Set.copyOf(contracts)));
        listed = Map.copyOf(copied);
    }
}
