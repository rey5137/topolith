package io.github.rey5137.topolith.spring.boot.internal;

import java.util.List;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;

/**
 * One gateway route of a host: an audience with {@code topolith.audiences.<a>.gateway.enabled} and a topology module
 * whose descriptor declares it (R-AUD-03). Both prefixes have a leading and no trailing slash. A {@code none} module's
 * route is kept, not served, so the startup log and the actuator can list it. Not public API (D-109, D-147).
 *
 * @param clientPrefix the client-facing prefix, {@code gateway.modules.<id>.path} or {@code <gateway path>/<id>}
 * @param sourcePrefix the resolved source prefix the target sends to, {@code <audience path>/<id>}
 * @param audienceFilters shortcut entries configured for the audience
 * @param moduleFilters shortcut entries configured for the module
 * @param maxBodySize the audience's {@code gateway.max-body-size} in bytes: the largest body a filter buffers (D-156)
 */
@Incubating
public record GatewayRoute(String audience, String module, Mode mode, String clientPrefix, String sourcePrefix,
        List<String> audienceFilters, List<String> moduleFilters, long maxBodySize) {
    /** The default {@code gateway.max-body-size}, 256 KiB, as Spring WebFlux's codecs. */
    public static final long DEFAULT_MAX_BODY_SIZE = 256 * 1024;

    public GatewayRoute {
        audienceFilters = List.copyOf(audienceFilters);
        moduleFilters = List.copyOf(moduleFilters);
    }

    public GatewayRoute(String audience, String module, Mode mode, String clientPrefix, String sourcePrefix) {
        this(audience, module, mode, clientPrefix, sourcePrefix, List.of(), List.of(), DEFAULT_MAX_BODY_SIZE);
    }

    /** Whether the module has a target: every mode but {@code none}. */
    public boolean served() {
        return mode != Mode.NONE;
    }
}
