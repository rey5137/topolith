package io.github.rey5137.topolith.spring.boot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.rey5137.topolith.spring.boot.internal.GatewayFilterNames;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;

/** The resolved audience table published by the actuator (AC-AUD-25). */
final class AudienceStatus {
    private AudienceStatus() {
    }

    static Map<String, Object> describe(Map<String, String> paths, List<GatewayRoute> routes,
            GatewayTargets targets, GatewayFilterNames filters) {
        Map<String, Object> result = new TreeMap<>();
        paths.forEach((name, path) -> {
            Map<String, Object> audience = new LinkedHashMap<>();
            audience.put("path", path);
            Map<String, Object> modules = new TreeMap<>();
            for (GatewayRoute route : routes) {
                if (!route.audience().equals(name)) {
                    continue;
                }
                Map<String, Object> module = new LinkedHashMap<>();
                module.put("served", route.served());
                module.put("clientPrefix", route.clientPrefix());
                module.put("sourcePrefix", route.sourcePrefix());
                String target = switch (route.mode()) {
                    case INTERNAL -> "in-process";
                    case LOOPBACK -> "loopback";
                    case NONE -> "not served";
                    case EXTERNAL -> ExternalClientEndpoints.stripUserInfo(targets.http(route).base().get().toString());
                };
                module.put("target", target);
                module.put("filters", filters == null ? List.of() : filters.names(route));
                modules.put(route.module(), module);
            }
            if (!modules.isEmpty()) {
                audience.put("modules", modules);
            }
            result.put(name, audience);
        });
        return result;
    }
}
