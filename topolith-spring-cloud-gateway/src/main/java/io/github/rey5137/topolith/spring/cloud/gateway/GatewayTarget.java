package io.github.rey5137.topolith.spring.cloud.gateway;

import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The target of a route in one placement (R-AUD-03): it receives the request after the route's filters, replaces the
 * client prefix with the source prefix and answers. Each mode with a target has one; a route whose mode has none is
 * not registered.
 */
interface GatewayTarget {
    HandlerFunction<ServerResponse> handler(GatewayRoute route);
}
