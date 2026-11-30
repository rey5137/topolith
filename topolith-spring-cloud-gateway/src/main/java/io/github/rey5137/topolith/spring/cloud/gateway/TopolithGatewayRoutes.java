package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Every gateway route of the host, one SCG Server MVC {@link RouterFunction} per served (audience, module) at
 * {@code <client prefix>/**} (R-AUD-03). A route's handler is its placement's target inside the route's filters,
 * audience's then module's, inside the audience's {@link BodyLimit}, inside {@link TargetFailures}. A {@code none}
 * module has no route and is logged; its audience filters are still resolved, and discarded.
 */
final class TopolithGatewayRoutes implements RouterFunction<ServerResponse> {
    private static final Logger LOG = LoggerFactory.getLogger(TopolithGatewayRoutes.class);

    private final List<RouterFunction<ServerResponse>> routes = new ArrayList<>();

    /**
     * @param targets the target of each served mode
     * @param filters a route's filters, first to run first
     * @param validate checks the filters of a route that is not served without building them; true when the route's
     *        audience filters are to be checked too, which is once per audience
     */
    TopolithGatewayRoutes(List<GatewayRoute> all, Map<Mode, GatewayTarget> targets,
            Function<GatewayRoute, List<HandlerFilterFunction<ServerResponse, ServerResponse>>> filters,
            BiConsumer<GatewayRoute, Boolean> validate) {
        Set<String> checked = new HashSet<>();
        for (GatewayRoute route : all) {
            if (!route.served()) {
                LOG.info("Gateway audience '{}' does not serve module '{}' at {}: the module's mode is none.",
                        route.audience(), route.module(), route.clientPrefix());
                // the filters are still checked, so a typo fails in every topology, but not built: that may have effects
                validate.accept(route, checked.add(route.audience()));
                continue;
            }
            List<HandlerFilterFunction<ServerResponse, ServerResponse>> chain = filters.apply(route);
            HandlerFunction<ServerResponse> handler =
                    BodyLimit.target().apply(targets.get(route.mode()).handler(route));
            for (int i = chain.size() - 1; i >= 0; i--) {
                handler = chain.get(i).apply(handler);
            }
            handler = BodyLimit.filters(route.maxBodySize()).apply(handler);
            routes.add(GatewayRouterFunctions.route("topolith." + route.audience() + "." + route.module())
                    .route(RequestPredicates.path(route.clientPrefix() + "/**"), TargetFailures.INSTANCE.apply(handler))
                    .build());
        }
    }

    @Override
    public Optional<HandlerFunction<ServerResponse>> route(ServerRequest request) {
        for (RouterFunction<ServerResponse> route : routes) {
            Optional<HandlerFunction<ServerResponse>> handler = route.route(request);
            if (handler.isPresent()) {
                return handler;
            }
        }
        return Optional.empty();
    }

    @Override
    public void accept(RouterFunctions.Visitor visitor) {
        routes.forEach(route -> route.accept(visitor));
    }
}
