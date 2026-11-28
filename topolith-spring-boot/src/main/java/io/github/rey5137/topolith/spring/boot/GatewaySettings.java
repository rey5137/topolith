package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.util.unit.DataSize;

/**
 * A host's gateway keys, {@code topolith.audiences.<a>.gateway.*}, fixed with the topology at refresh (R-AUD-03): the
 * routes of every enabled audience and their startup checks (TL0052, TL0053, TL0055, D-153), and the TL0056 checks of
 * what a gateway host needs (D-154) with TL0059 for an internal route a narrowed security filter would miss (D-142).
 * Keys of a gateway that is not enabled are not read.
 */
final class GatewaySettings {
    /** Present with Spring Cloud Gateway Server MVC. */
    static final String SCG_SERVER_MVC =
            "org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction";
    /** Present with {@code topolith-spring-cloud-gateway}. */
    static final String GATEWAY_MODULE =
            "io.github.rey5137.topolith.spring.cloud.gateway.TopolithGatewayAutoConfiguration";
    /** Present with Boot's HTTP client support, which builds the targets' clients. */
    static final String HTTP_CLIENT_SETTINGS = "org.springframework.boot.http.client.HttpClientSettings";
    /** SCG Server MVC's switch; with it false SCG backs off and its header filters are missing. */
    static final String SCG_ENABLED = "spring.cloud.gateway.server.webmvc.enabled";
    private static final String PREFIX = "topolith.audiences";
    /** Spring Security's filter registration; Boot 4.2 registers it for every dispatcher type when unset. */
    static final String DISPATCHER_TYPES = "spring.security.filter.dispatcher-types";

    private GatewaySettings() {
    }

    /**
     * The routes of every gateway-enabled audience among the valid {@code audiences} (name to source path), by
     * audience then module. Problems are added for invalid or clashing prefixes and stray module keys.
     */
    static List<GatewayRoute> bind(Binder binder, Topology topology, Collection<ModuleDescriptor> modules,
            Map<String, String> audiences, List<Diagnostic> problems) {
        Map<String, Object> all;
        try {
            all = binder.bind(PREFIX, Bindable.mapOf(String.class, Object.class)).orElse(Map.of());
        } catch (BindException e) {
            return List.of(); // AudienceSettings reported it
        }
        Map<String, Set<String>> declaring = new TreeMap<>();
        modules.stream().filter(module -> topology.known().contains(module.id())).forEach(module ->
                module.audiences().forEach(name ->
                        declaring.computeIfAbsent(name, key -> new TreeSet<>()).add(module.id())));
        List<GatewayRoute> routes = new ArrayList<>();
        boolean enabled = false;
        for (var entry : new TreeMap<>(all).entrySet()) {
            String name = entry.getKey();
            if (!(entry.getValue() instanceof Map<?, ?> settings)
                    || !(settings.get("gateway") instanceof Map<?, ?> gateway) || !enabled(binder, name, problems)) {
                continue;
            }
            enabled = true;
            String source = audiences.get(name);
            if (source == null) {
                continue; // AudienceSettings reported the name or the path
            }
            String gatewayPath = path(gateway.get("path"), source, name + ".gateway.path", problems);
            Set<String> ids = declaring.getOrDefault(name, Set.of());
            Map<String, String> overrides = overrides(name, gateway.get("modules"), topology, ids, problems);
            String key = PREFIX + "." + name + ".gateway";
            List<String> audienceFilters = filters(binder, key + ".filters");
            long maxBodySize = maxBodySize(binder, key + ".max-body-size", problems);
            for (String id : ids) {
                String client = overrides.getOrDefault(id, AudienceSettings.stripSlash(gatewayPath) + "/" + id);
                boolean active = topology.mode(id) != Mode.NONE;
                routes.add(new GatewayRoute(name, id, topology.mode(id), client,
                        AudienceSettings.stripSlash(source) + "/" + id, active ? audienceFilters : List.of(),
                        active ? filters(binder, key + ".modules." + id + ".filters") : List.of(), maxBodySize));
            }
        }
        if (enabled) {
            clashes(routes, topology, audiences, declaring, problems);
        }
        return List.copyOf(routes);
    }

    private static List<String> filters(Binder binder, String key) {
        return binder.bind(key, Bindable.listOf(String.class)).orElse(List.of());
    }

    /** {@code gateway.max-body-size} (D-156): a data size such as {@code 1MB}, at least zero. */
    private static long maxBodySize(Binder binder, String key, List<Diagnostic> problems) {
        try {
            long size = binder.bind(key, DataSize.class).map(DataSize::toBytes)
                    .orElse(GatewayRoute.DEFAULT_MAX_BODY_SIZE);
            if (size >= 0) {
                return size;
            }
        } catch (BindException e) {
            // reported below
        }
        problem(problems, TopolithCode.TL0052, "invalid value for " + key);
        return GatewayRoute.DEFAULT_MAX_BODY_SIZE;
    }

    private static boolean enabled(Binder binder, String name, List<Diagnostic> problems) {
        String key = PREFIX + "." + name + ".gateway.enabled";
        try {
            return binder.bind(key, Boolean.class).orElse(false);
        } catch (BindException e) {
            problem(problems, TopolithCode.TL0052, "invalid value for " + key);
            return false;
        }
    }

    /** A valid client path without its trailing slash, else {@code fallback} after a TL0053 problem. */
    private static String path(Object value, String fallback, String key, List<Diagnostic> problems) {
        if (value == null) {
            return fallback;
        }
        String path = value instanceof String string ? string : "";
        if (!AudienceSettings.validPath(path)) {
            problem(problems, TopolithCode.TL0053, "invalid path '" + value + "' for " + PREFIX + "." + key);
            return fallback;
        }
        return path;
    }

    /** The client prefix overrides by module id; TL0055 for a none, unknown or non-declaring module's keys. */
    private static Map<String, String> overrides(String name, Object value, Topology topology, Set<String> declaring,
            List<Diagnostic> problems) {
        Map<String, String> overrides = new TreeMap<>();
        if (!(value instanceof Map<?, ?> modules)) {
            return overrides;
        }
        new TreeMap<>(modules).forEach((key, settings) -> {
            String id = key.toString();
            String why = !topology.known().contains(id) ? "is not in the topology"
                    : topology.mode(id) == Mode.NONE ? "has mode none"
                    : !declaring.contains(id) ? "does not declare audience '" + name + "'" : null;
            String keys = PREFIX + "." + name + ".gateway.modules." + id;
            if (why != null) {
                problems.add(new Diagnostic(TopolithCode.TL0055, "module '" + id + "' " + why + ", so " + keys
                        + ".* does not apply.", "Remove " + keys + ".*."));
            } else if (settings instanceof Map<?, ?> values && values.get("path") != null) {
                String path = path(values.get("path"), null, name + ".gateway.modules." + id + ".path", problems);
                if (path != null) {
                    overrides.put(id, AudienceSettings.stripSlash(path));
                }
            }
        });
        return overrides;
    }

    /**
     * TL0053 for a served route's client prefix that overlaps another's, a source prefix this host maps (an internal
     * or loopback module's under a listed audience, D-151) or a module's {@code /<id>} contract prefix.
     */
    private static void clashes(List<GatewayRoute> routes, Topology topology, Map<String, String> audiences,
            Map<String, Set<String>> declaring, List<Diagnostic> problems) {
        List<GatewayRoute> served = routes.stream().filter(GatewayRoute::served).toList();
        Map<String, String> sources = new TreeMap<>();
        audiences.forEach((name, path) -> declaring.getOrDefault(name, Set.of()).stream()
                .filter(id -> topology.internal().contains(id))
                .forEach(id -> sources.put(AudienceSettings.stripSlash(path) + "/" + id, name)));
        for (int i = 0; i < served.size(); i++) {
            GatewayRoute route = served.get(i);
            String where = "gateway client prefix '" + route.clientPrefix() + "' of audience '" + route.audience()
                    + "', module '" + route.module() + "'";
            for (GatewayRoute other : served.subList(i + 1, served.size())) {
                if (AudienceSettings.overlaps(route.clientPrefix(), other.clientPrefix())) {
                    problem(problems, TopolithCode.TL0053, where + " overlaps that of audience '" + other.audience()
                            + "', module '" + other.module() + "'");
                }
            }
            sources.forEach((source, name) -> {
                if (AudienceSettings.overlaps(route.clientPrefix(), source)) {
                    problem(problems, TopolithCode.TL0053, where + " overlaps source path '" + source
                            + "' of audience '" + name + "'");
                }
            });
            topology.known().forEach(id -> {
                if (AudienceSettings.overlaps(route.clientPrefix(), "/" + id)) {
                    problem(problems, TopolithCode.TL0053, where + " overlaps the contract prefix of module '" + id
                            + "'");
                }
            });
        }
    }

    /**
     * TL0056 for each thing an enabled gateway lacks (D-154): a servlet web application, SCG Server MVC, this
     * module's gateway counterpart, Boot's HTTP client support, and SCG Server MVC left enabled. A reactive host is
     * not checked here: it fails with TL0028 whatever its class path.
     */
    static List<Diagnostic> dependencies(List<GatewayRoute> routes, Environment environment, ClassLoader loader,
            boolean servlet) {
        Set<String> audiences = new TreeSet<>();
        routes.forEach(route -> audiences.add(route.audience()));
        String enabled = "the gateway is enabled for audience(s) " + audiences;
        List<Diagnostic> problems = new ArrayList<>();
        if (!servlet) {
            problems.add(new Diagnostic(TopolithCode.TL0056, enabled + ", but this is not a servlet web application "
                    + "and a Topolith gateway needs Spring MVC.", "Add spring-boot-starter-webmvc and run the host as "
                    + "a servlet web application, or remove " + PREFIX + ".<audience>.gateway.enabled."));
        }
        missing(loader, SCG_SERVER_MVC, "spring-cloud-starter-gateway-server-webmvc", enabled, problems);
        missing(loader, GATEWAY_MODULE, "topolith-spring-cloud-gateway", enabled, problems);
        missing(loader, HTTP_CLIENT_SETTINGS, "spring-boot-http-client (spring-boot-starter-restclient brings it)",
                enabled, problems);
        forwardExcluded(routes, environment, problems);
        if ("false".equalsIgnoreCase(environment.getProperty(SCG_ENABLED, "true").trim())) {
            problems.add(new Diagnostic(TopolithCode.TL0056, enabled + ", but Spring Cloud Gateway Server MVC is "
                    + "disabled by " + SCG_ENABLED + "=false.", "Remove " + SCG_ENABLED + "=false, or remove "
                    + PREFIX + ".<audience>.gateway.enabled."));
        }
        return problems;
    }

    /**
     * TL0059 (D-142): the internal target forwards, so a host that narrows Spring Security's filter to dispatcher
     * types without {@code FORWARD} would skip the audience chain in-process. Unset, Boot registers it for all types.
     */
    private static void forwardExcluded(List<GatewayRoute> routes, Environment environment,
            List<Diagnostic> problems) {
        List<String> internal = routes.stream().filter(route -> route.mode() == Mode.INTERNAL)
                .map(route -> route.audience() + "/" + route.module()).toList();
        if (internal.isEmpty()) {
            return;
        }
        Set<String> types;
        try {
            types = Binder.get(environment).bind(DISPATCHER_TYPES, Bindable.setOf(String.class)).orElse(null);
        } catch (BindException e) {
            return; // Spring Security's own binding reports it
        }
        if (types != null && types.stream().noneMatch(type -> type.trim().equalsIgnoreCase("forward"))) {
            problems.add(new Diagnostic(TopolithCode.TL0059, DISPATCHER_TYPES + "=" + new TreeSet<>(types)
                    + " excludes FORWARD, but gateway route(s) " + internal + " reach their internal module by a "
                    + "forward, which the audience security chain would then not see.", "Add forward to "
                    + DISPATCHER_TYPES + ", remove the setting, or run the module(s) loopback."));
        }
    }

    private static void missing(ClassLoader loader, String type, String artifact, String enabled,
            List<Diagnostic> problems) {
        if (!ClassUtils.isPresent(type, loader)) {
            problems.add(new Diagnostic(TopolithCode.TL0056, enabled + ", but " + artifact
                    + " is not on the classpath.", "Add " + artifact + " to the host, or remove " + PREFIX
                    + ".<audience>.gateway.enabled."));
        }
    }

    private static void problem(List<Diagnostic> problems, TopolithCode code, String reason) {
        problems.add(new Diagnostic(code, reason + ".", "Correct " + PREFIX + " gateway configuration."));
    }
}
