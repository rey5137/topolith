package io.github.rey5137.topolith.spring.boot.internal;

import java.util.List;

import io.github.rey5137.topolith.core.Incubating;

/** Resolved shortcut operation names, in execution order, supplied by the optional gateway module (AC-AUD-25). */
@Incubating
public interface GatewayFilterNames {
    List<String> names(GatewayRoute route);
}
