package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.core.io.Resource;
import org.springframework.http.server.PathContainer;
import org.springframework.http.HttpMethod;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.web.util.pattern.PatternParseException;

/**
 * TL0053 for a route of the host that lies under, or equals, a served gateway client prefix (D-168): Topolith's
 * {@code RouterFunction} is served ahead of {@code @RequestMapping} handlers, and ahead of or after another
 * {@code RouterFunction} (SCG's property routes included, as its composite bean) by bean order, so such a route would be silently shadowed or silently win (INV-4). Run once
 * every handler mapping exists. A route is compared by its leading literal segments; an audience handler (a gateway
 * target) and a contract or listed route are Topolith's own, as is its gateway {@code RouterFunction}; a plain module
 * controller is a host route.
 */
final class GatewayShadowCheck {
    /** The bean name of the gateway module's {@code RouterFunction}, which is not a host route. */
    static final String TOPOLITH_ROUTES = "topolithGatewayRoutes";

    private GatewayShadowCheck() {
    }

    static void check(ListableBeanFactory beans, TopologyResolver.Resolution resolution,
            ListedContractRoutes routes, List<Diagnostic> problems) {
        List<GatewayRoute> served = resolution.gatewayRoutes().stream().filter(GatewayRoute::served).toList();
        if (served.isEmpty()) {
            return;
        }
        for (RequestMappingHandlerMapping mapping : beans.getBeansOfType(RequestMappingHandlerMapping.class, false,
                false).values()) {
            for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
                HandlerMethod handler = entry.getValue();
                if (topolith(routes.classification(handler), handler, resolution)) {
                    continue;
                }
                var patterns = entry.getKey().getPathPatternsCondition();
                if (patterns != null) {
                    patterns.getPatternValues().forEach(pattern -> clash(served, pattern,
                            "request mapping " + pattern + " of " + handler.getBeanType().getName() + "."
                                    + handler.getMethod().getName(), problems));
                }
            }
        }
        for (var entry : beans.getBeansOfType(RouterFunction.class, false, false).entrySet()) {
            if (!TOPOLITH_ROUTES.equals(entry.getKey())) {
                paths(entry.getValue()).forEach(path -> clash(served, path, "RouterFunction bean '" + entry.getKey()
                        + "' path " + path, problems));
            }
        }
    }

    /**
     * Whether the handler's mappings are Topolith's own and checked by {@link GatewaySettings}: an audience handler
     * (a gateway target) or a contract or listed route. A plain module controller is a host route for this check.
     */
    private static boolean topolith(HandlerClassification classification, HandlerMethod handler,
            TopologyResolver.Resolution resolution) {
        if (classification == null) {
            // unclassified without an internal module: a loopback or exposed module's contract route
            return resolution.topology().ownerOfClass(ClassUtils.getUserClass(handler.getBeanType()).getName())
                    .isPresent();
        }
        return classification.kind() == HandlerClassification.Kind.AUDIENCE
                || classification.kind() == HandlerClassification.Kind.CONTRACT;
    }

    private static void clash(List<GatewayRoute> served, String path, String what, List<Diagnostic> problems) {
        List<String> literal = literal(path);
        for (GatewayRoute route : served) {
            List<String> prefix = literal(route.clientPrefix());
            if (literal.size() >= prefix.size() && literal.subList(0, prefix.size()).equals(prefix)
                    || canMatchUnder(path, route.clientPrefix())) {
                problems.add(new Diagnostic(TopolithCode.TL0053, what + " lies under gateway client prefix '"
                        + route.clientPrefix() + "' of audience '" + route.audience() + "', module '" + route.module()
                        + "', which Topolith's gateway route would serve instead.", "Move the route outside the "
                        + "client prefix, or move the prefix with topolith.audiences." + route.audience()
                        + ".gateway.path or gateway.modules." + route.module() + ".path."));
            }
        }
    }

    /** Whether the host pattern matches the client prefix itself or a path below it, such as {@code /api/**}. */
    private static boolean canMatchUnder(String path, String clientPrefix) {
        try {
            PathPattern pattern = PathPatternParser.defaultInstance.parse(path);
            String prefix = AudienceSettings.stripSlash(clientPrefix);
            return pattern.matches(PathContainer.parsePath(prefix.isEmpty() ? "/" : prefix))
                    || pattern.matches(PathContainer.parsePath(prefix + "/x"));
        } catch (PatternParseException e) {
            return false; // a pattern Spring cannot parse is not served either
        }
    }

    /** The leading segments of a path before the first pattern segment. */
    static List<String> literal(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            if (segment.contains("*") || segment.contains("{") || segment.contains("?")) {
                break;
            }
            segments.add(segment);
        }
        return segments;
    }

    /** The paths a router function's route predicates name, joined with their enclosing nested paths. */
    private static List<String> paths(RouterFunction<?> function) {
        List<String> found = new ArrayList<>();
        List<List<String>> nested = new ArrayList<>();
        function.accept(new RouterFunctions.Visitor() {
            @Override
            public void startNested(RequestPredicate predicate) {
                nested.add(collect(predicate));
            }

            @Override
            public void endNested(RequestPredicate predicate) {
                nested.removeLast();
            }

            @Override
            public void route(RequestPredicate predicate, HandlerFunction<?> handlerFunction) {
                List<String> own = collect(predicate);
                List<String> joined = own.isEmpty() ? List.of("") : own;
                for (List<String> level : nested.reversed()) {
                    List<String> next = new ArrayList<>();
                    for (String prefix : level.isEmpty() ? List.of("") : level) {
                        joined.forEach(tail -> next.add(prefix + tail));
                    }
                    joined = next;
                }
                found.addAll(joined.stream().filter(path -> !path.isEmpty()).toList());
            }

            @Override
            public void resources(Function<ServerRequest, Optional<Resource>> lookupFunction) {
            }

            @Override
            public void attributes(Map<String, Object> attributes) {
            }

            @Override
            public void unknown(RouterFunction<?> routerFunction) {
            }
        });
        return found;
    }

    private static List<String> collect(RequestPredicate predicate) {
        List<String> paths = new ArrayList<>();
        predicate.accept(new RequestPredicates.Visitor() {
            private int negated;

            @Override
            public void path(String pattern) {
                if (negated == 0) {
                    paths.add(pattern);
                }
            }

            @Override
            public void startNegate() {
                negated++;
            }

            @Override
            public void endNegate() {
                negated--;
            }

            @Override
            public void method(Set<HttpMethod> methods) {
            }

            @Override
            public void pathExtension(String extension) {
            }

            @Override
            public void header(String name, String value) {
            }

            @Override
            public void param(String name, String value) {
            }

            @Override
            public void version(String version) {
            }

            @Override
            public void startAnd() {
            }

            @Override
            public void and() {
            }

            @Override
            public void endAnd() {
            }

            @Override
            public void startOr() {
            }

            @Override
            public void or() {
            }

            @Override
            public void endOr() {
            }

            @Override
            public void unknown(RequestPredicate unknown) {
            }
        });
        return paths;
    }
}
