package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.GatewayFilterNames;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.IgnoreTopLevelConverterNotFoundBindHandler;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.cloud.gateway.server.mvc.common.Configurable;
import org.springframework.cloud.gateway.server.mvc.config.FilterProperties;
import org.springframework.cloud.gateway.server.mvc.config.NormalizedOperationMethod;
import org.springframework.cloud.gateway.server.mvc.filter.FilterBeanFactoryDiscoverer;
import org.springframework.cloud.gateway.server.mvc.filter.FilterDiscoverer;
import org.springframework.cloud.gateway.server.mvc.invoke.InvocationContext;
import org.springframework.cloud.gateway.server.mvc.invoke.OperationArgumentResolver;
import org.springframework.cloud.gateway.server.mvc.invoke.convert.ConversionServiceParameterValueMapper;
import org.springframework.cloud.gateway.server.mvc.invoke.reflect.OperationMethod;
import org.springframework.cloud.gateway.server.mvc.invoke.reflect.ReflectiveOperationInvoker;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Resolves SCG MVC shortcuts using its public operation discovery and invocation classes (R-AUD-04), and rejects on an
 * internal route a built-in filter that cannot work in-process (TL0058, R-AUD-05).
 */
final class ShortcutFilters implements GatewayFilterNames {
    private final Map<GatewayRoute, List<String>> names = new LinkedHashMap<>();

    @Override
    public List<String> names(GatewayRoute route) {
        return List.copyOf(names.getOrDefault(route, List.of()));
    }

    /**
     * The built-in filters an internal route rejects with TL0058 (D-159): each sets the URL SCG sends the request to,
     * which an in-process target does not have. Every other built-in family behaves the same in-process.
     */
    private static final String BUILT_IN_PACKAGE = "org.springframework.cloud.gateway.server.mvc.";
    static final Set<String> NOT_IN_PROCESS = Set.of("uri", "requestHeaderToRequestUri");

    private final MultiValueMap<String, OperationMethod> operations = new LinkedMultiValueMap<>();
    private final FilterBeanFactoryDiscoverer discoverer;
    private boolean discovered;

    ShortcutFilters(FilterBeanFactoryDiscoverer discoverer) {
        this.discoverer = discoverer;
    }

    private void discover() {
        if (discovered) {
            return;
        }
        discoverer.discover();
        operations.addAll(discoverer.getOperations());
        FilterDiscoverer builtIn = new FilterDiscoverer();
        builtIn.discover();
        operations.addAll(builtIn.getOperations());
        discovered = true;
    }

    List<HandlerFilterFunction<ServerResponse, ServerResponse>> resolve(GatewayRoute route) {
        names.put(route, new ArrayList<>());
        List<HandlerFilterFunction<ServerResponse, ServerResponse>> result = new ArrayList<>();
        String key = "topolith.audiences." + route.audience() + ".gateway";
        add(result, route, key + ".filters", route.audienceFilters(), false, true);
        add(result, route, key + ".modules." + route.module() + ".filters", route.moduleFilters(), true, true);
        return result;
    }

    /**
     * Checks the filters of a route that is not served (a none module), so a typo fails in every topology (A5), without
     * invoking any operation: invoking builds the filter, and an adopter's or SCG's factory may register state (a
     * circuit breaker, a rate limiter) a route that is never served must not leave. Lookup, the shortcut arguments and
     * their conversion are checked; a factory's own rejection is not. The audience's filters are checked once, with
     * {@code audience}.
     */
    void validate(GatewayRoute route, boolean audience) {
        String key = "topolith.audiences." + route.audience() + ".gateway";
        if (audience) {
            add(null, route, key + ".filters", route.audienceFilters(), false, false);
        }
        add(null, route, key + ".modules." + route.module() + ".filters", route.moduleFilters(), true, false);
    }

    private void add(List<HandlerFilterFunction<ServerResponse, ServerResponse>> result, GatewayRoute route,
            String key, List<String> entries, boolean module, boolean invoke) {
        for (String entry : entries) {
            try {
                var filter = resolve(entry, route, key, invoke);
                if (invoke) {
                    if (filter == null) {
                        throw new IllegalArgumentException("filter returned null");
                    }
                    result.add(filter);
                }
            } catch (TopolithException e) {
                throw e;
            } catch (RuntimeException e) {
                Throwable cause = e;
                while (cause.getCause() != null && cause.getCause() != cause) {
                    cause = cause.getCause();
                }
                String where = "audience '" + route.audience() + "'"
                        + (module ? ", module '" + route.module() + "'" : "");
                throw new TopolithException(new Diagnostic(TopolithCode.TL0057,
                        "cannot resolve gateway filter for " + where + ": " + key + " entry '" + entry + "': "
                                + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ".",
                        "Register the filter or correct its shortcut and arguments. Use filters[0]=... or a YAML list "
                                + "for entries containing commas. Compile multi-argument adopter filters "
                                + "with -parameters."));
            }
        }
    }

    /**
     * Classifies by the declaring class's package, not its code source: a native image has no code source (null) or one
     * location for every class.
     */
    static boolean isBuiltIn(NormalizedOperationMethod candidate) {
        return candidate.getMethod().getDeclaringClass().getName().startsWith(BUILT_IN_PACKAGE);
    }

    static NormalizedOperationMethod select(List<NormalizedOperationMethod> matches) {
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("no operation matches the shortcut arguments");
        }
        if (matches.size() > 1 && matches.stream().anyMatch(candidate -> !isBuiltIn(candidate))) {
            throw new IllegalArgumentException("ambiguous operations: " + matches.stream()
                    .map(candidate -> candidate.getMethod().getDeclaringClass().getName())
                    .distinct().sorted().toList());
        }
        return matches.get(0);
    }

    private HandlerFilterFunction<ServerResponse, ServerResponse> resolve(String entry, GatewayRoute route,
            String key, boolean invoke) {
        discover();
        FilterProperties properties = new FilterProperties(entry);
        Map<String, Object> args = new LinkedHashMap<>(properties.getArgs());
        String name = StringUtils.uncapitalize(properties.getName());
        List<NormalizedOperationMethod> matches = operations.getOrDefault(name, List.of()).stream()
                .collect(Collectors.toMap(OperationMethod::getMethod, candidate -> candidate,
                        (first, duplicate) -> first, LinkedHashMap::new)).values().stream()
                .map(candidate -> new NormalizedOperationMethod(candidate, args))
                .sorted(Comparator.comparing(NormalizedOperationMethod::isConfigurable))
                .filter(candidate -> candidate.isConfigurable()
                        ? candidate.getParameters().getParameterCount() == 1
                        : candidate.getParameters().getParameterCount()
                        == candidate.getNormalizedArgs().size()
                        && IntStream.range(0, candidate.getParameters().getParameterCount())
                                .allMatch(i -> candidate.getNormalizedArgs()
                                        .containsKey(candidate.getParameters().get(i).getName())))
                .toList();
        NormalizedOperationMethod operation = select(matches);
        if (isBuiltIn(operation) && NOT_IN_PROCESS.contains(operation.getMethod().getName())) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0058, key + " entry '" + entry + "' of "
                    + "audience '" + route.audience() + "' cannot work on a Topolith gateway route to module '"
                    + route.module() + "': it chooses the URL the request is sent to, and Topolith's target decides "
                    + "the hop in every placement.", "Remove the filter from this route."));
        }
        Map<String, Object> invocationArgs = new LinkedHashMap<>(operation.getNormalizedArgs());

        if (operation.isConfigurable()) {
            var parameter = operation.getParameters().get(0);
            Configurable annotation = operation.getMethod().getAnnotation(Configurable.class);
            Class<?> type = annotation != null && annotation.value() != Void.class
                    ? annotation.value() : parameter.getType();
            var binder = new Binder(Collections.singletonList(new MapConfigurationPropertySource(invocationArgs)),
                    null, ApplicationConversionService.getSharedInstance());
            Object config = binder.bindOrCreate("", Bindable.of(type),
                    new IgnoreTopLevelConverterNotFoundBindHandler());
            invocationArgs.clear();
            invocationArgs.put(parameter.getName(), config);
        }
        var mapper = new ConversionServiceParameterValueMapper();
        if (!invoke) {
            operation.getParameters().forEach(parameter -> {
                Object value = invocationArgs.get(parameter.getName());
                if (value != null) {
                    mapper.mapParameterValue(parameter, value);
                }
            });
            return null;
        }
        var invoker = new ReflectiveOperationInvoker(operation, mapper);
        HandlerFilterFunction<ServerResponse, ServerResponse> result = invoker.invoke(
                new InvocationContext(invocationArgs,
                new OperationArgumentResolver() {
                    @Override
                    public boolean canResolve(Class<?> type) {
                        return true;
                    }

                    @Override
                    public <T> T resolve(Class<T> type) {
                        return null;
                    }
                }));
        if (result != null) {
            names.get(route).add(operation.getMethod().getName());
        }
        return result;
    }
}
