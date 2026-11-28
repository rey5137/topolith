package io.github.rey5137.topolith.spring.boot.internal;

import java.net.URI;
import java.util.List;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.web.client.RestClient;

/**
 * A gateway host's routes and the HTTP clients of their loopback and external targets (R-AUD-03), built by
 * topolith-spring-boot from each module's endpoint (R-EXT-02), timeouts (R-EXT-03) and loopback faults (R-EXT-10);
 * topolith-spring-cloud-gateway turns them into SCG Server MVC routes (D-147). The clients carry none of the module's
 * contract retry or circuit breaker (R-EXT-14, R-EXT-15). Not public API (D-109).
 */
@Incubating
public interface GatewayTargets {
    /** Every route of every gateway-enabled audience, by audience then module, served or not. */
    List<GatewayRoute> routes();

    /** The HTTP target of a served loopback or external route. */
    HttpTarget http(GatewayRoute route);

    /**
     * Where an HTTP target sends and with which client. {@code base} is read per request: the module's fixed URL,
     * {@code lb://<service-id>} for a service id, or this host's started server for a loopback module (null until it
     * listens). The request path is the base's path, the route's source prefix and the rest of the client path.
     */
    record HttpTarget(Supplier<URI> base, RestClient client) {
    }
}
